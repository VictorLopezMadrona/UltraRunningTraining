package es.entreno.correr;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

/** Lleva el tiempo y da los avisos aunque la pantalla esté apagada. */
public class EntrenoService extends Service {
    static final String EMPEZAR = "empezar", PAUSA = "pausa", SALTAR = "saltar", PARAR = "parar";
    private static final String CANAL = "entreno";
    private static final int ID = 1;

    private static volatile EntrenoService activo;
    private static volatile JSONObject cierre; // lo que la pantalla debe mostrar de la sesión recién acabada
    private static final int METROS_MIN = 50;   // con menos no se guarda una salida sin completar

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tic = this::tic;
    private final Runnable soltarAudio = this::soltarAudio;
    private volatile Motor motor;
    private volatile String fecha = "";
    private int ultima = -1;
    private long ultimoPitido = -1;
    private boolean voz, vozLista, finalizando;
    private PowerManager.WakeLock despierto;
    private ToneGenerator tonos;
    private TextToSpeech tts;
    private AudioManager audio;
    private AudioFocusRequest foco;
    private volatile Recorrido recorrido;
    private volatile String gps = "no"; // no, apagado o si
    private String salida;
    private long guardado;
    private final StringBuilder lecturas = new StringBuilder();
    private Location anterior;
    private final LocationListener posiciones = new LocationListener() {
        @Override public void onLocationChanged(Location l) { posicion(l); }
        // Obligatorios en Android 10 y anteriores.
        @Override public void onStatusChanged(String p, int s, Bundle b) { }
        @Override public void onProviderEnabled(String p) { gps = "si"; }
        @Override public void onProviderDisabled(String p) { ubicacionApagada(); }
    };

    /** Estado para la pantalla. Se llama desde el hilo del WebView. */
    static JSONObject estado() throws JSONException {
        JSONObject o = new JSONObject();
        JSONObject fin = cierre;
        if (fin != null) o.put("cierre", fin);
        EntrenoService s = activo;
        Motor m = s == null ? null : s.motor;
        long t = SystemClock.elapsedRealtime();
        if (m == null || fin != null || m.terminado(t)) return o.put("activo", false);
        return o.put("activo", true).put("fecha", s.fecha).put("indice", m.indice(t))
                .put("restante", m.restante(t)).put("avance", m.avance(t))
                .put("pausado", m.pausado()).put("etapas", Datos.json(m.etapas)).put("gps", s.gps(t));
    }

    static void vista() { cierre = null; }

    private JSONObject gps(long t) throws JSONException {
        Recorrido r = recorrido;
        JSONObject o = new JSONObject();
        if (r == null || gps.equals("no")) return o.put("estado", "no");
        return o.put("estado", gps.equals("apagado") ? "apagado" : r.haySenal(t) ? "ok" : "buscando")
                .put("m", r.metros()).put("ritmo", r.ritmo(t));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationChannel c = new NotificationChannel(CANAL, "Entrenamiento en curso", NotificationManager.IMPORTANCE_LOW);
        c.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        getSystemService(NotificationManager.class).createNotificationChannel(c);
        despierto = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "entreno:reloj");
        despierto.setReferenceCounted(false);
        audio = getSystemService(AudioManager.class);
        AudioAttributes guia = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        foco = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(guia).build();
        try {
            tonos = new ToneGenerator(AudioManager.STREAM_MUSIC, 100);
        } catch (RuntimeException e) {
            tonos = null; // sin pitidos quedan la voz y la vibración
        }
        tts = new TextToSpeech(this, r -> {
            if (r != TextToSpeech.SUCCESS || tts == null) return;
            vozLista = tts.setLanguage(new Locale("es", "ES")) >= TextToSpeech.LANG_AVAILABLE;
            tts.setAudioAttributes(guia);
        });
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        String accion = i == null ? null : i.getAction();
        long t = SystemClock.elapsedRealtime();
        if (EMPEZAR.equals(accion)) {
            if (finalizando) {
                h.removeCallbacksAndMessages(null);
                finalizando = false;
                ultima = -1;
                motor = null;
            }
            if (motor == null) empezar(i.getStringExtra("fecha"), i.getBooleanExtra("sinGps", false), t);
            else primerPlano(t);
        } else if (motor == null) {
            stopSelf();
        } else if (finalizando) {
            return START_NOT_STICKY;
        } else if (PAUSA.equals(accion)) {
            if (motor.pausado()) {
                motor.seguir(t);
                recorrido.seguir(t);
                despierto.acquire(12 * 3600_000L);
            } else {
                motor.pausar(t);
                recorrido.pausar(t);
                despierto.release();
            }
            notificar(t);
            tic();
        } else if (SALTAR.equals(accion)) {
            motor.saltar(t);
            tic();
        } else if (PARAR.equals(accion)) {
            cerrar(false, t);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void empezar(String f, boolean sinGps, long t) {
        Datos d = new Datos(this);
        fecha = f == null ? "" : f;
        List<Etapa> etapas = fecha.isEmpty() ? Datos.prueba() : d.sesion(fecha);
        if (etapas == null) etapas = Datos.prueba();
        voz = d.voz();
        cierre = null;
        motor = new Motor(etapas, t);
        recorrido = new Recorrido(etapas.get(0).tipo, t);
        salida = String.valueOf(System.currentTimeMillis());
        guardado = t;
        lecturas.setLength(0);
        anterior = null;
        gps = d.gps() && !sinGps && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED ? "si" : "no";
        activo = this;
        primerPlano(t);
        escucharGps();
        despierto.acquire(12 * 3600_000L);
        // Un margen para que arranque la voz del primer aviso.
        h.postDelayed(tic, 600);
    }

    /** Con el tipo «location», Android deja seguir leyendo el GPS con la pantalla apagada. */
    private void primerPlano(long t) {
        Notification n = aviso(t);
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(ID, n);
            return;
        }
        int reloj = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0;
        if (!gps.equals("no")) {
            try {
                startForeground(ID, n, reloj | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                return;
            } catch (RuntimeException e) {
                gps = "no"; // lo importante es el temporizador
            }
        }
        startForeground(ID, n, reloj);
    }

    private void escucharGps() {
        LocationManager l = getSystemService(LocationManager.class);
        l.removeUpdates(posiciones);
        if (gps.equals("no")) return;
        try {
            gps = l.isProviderEnabled(LocationManager.GPS_PROVIDER) ? "si" : "apagado";
            l.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, posiciones, Looper.getMainLooper());
        } catch (SecurityException | IllegalArgumentException e) {
            gps = "no"; // sin permiso, o el móvil no tiene GPS
        }
    }

    /** Si se apaga a mitad de sesión, avisa también con voz: la pantalla suele ir en el bolsillo. */
    private void ubicacionApagada() {
        if (!gps.equals("si")) return;
        gps = "apagado";
        if (motor == null || finalizando) return;
        anunciar(Etapa.ANDAR, "La ubicación está apagada. No se está guardando el recorrido.");
    }

    private void posicion(Location l) {
        Recorrido r = recorrido;
        if (r == null || finalizando || !l.hasAccuracy()) return;
        gps = "si";
        // Una velocidad con mucho margen de error es peor que ninguna.
        boolean mide = l.hasSpeed() && !(l.hasSpeedAccuracy() && l.getSpeedAccuracyMetersPerSecond() > 2);
        r.posicion(l.getLatitude(), l.getLongitude(), l.getAccuracy(),
                mide ? l.getSpeed() : Double.NaN, l.getElapsedRealtimeNanos() / 1_000_000);
        // segundo, precisión, velocidad, su margen y metros desde la lectura anterior; sin coordenadas
        lecturas.append(String.format(Locale.ROOT, "%.1f,%.0f,%.2f,%.2f,%.1f;", l.getElapsedRealtimeNanos() / 1e9,
                l.getAccuracy(), l.hasSpeed() ? l.getSpeed() : -1,
                l.hasSpeedAccuracy() ? l.getSpeedAccuracyMetersPerSecond() : -1,
                anterior == null ? 0 : anterior.distanceTo(l)));
        anterior = l;
        // Copia cada minuto, por si el sistema cierra la app a mitad.
        long t = SystemClock.elapsedRealtime();
        if (t - guardado >= 60_000) {
            guardado = t;
            r.contar(t);
            guardar(false);
        }
    }

    private boolean guardar(boolean completa) {
        // Una sesión completa se guarda aunque no haya GPS: cuenta para el historial y se puede comentar.
        if (fecha.isEmpty() || (!completa && recorrido.metros() < METROS_MIN)) return false;
        try {
            new Salidas(this).guardar(salida, fecha, completa, recorrido, lecturas.toString());
            return true;
        } catch (IOException | JSONException | RuntimeException e) {
            return false;
        }
    }

    /** Guarda la salida y deja el resumen listo para la pantalla. */
    private void cerrar(boolean completa, long t) {
        getSystemService(LocationManager.class).removeUpdates(posiciones);
        recorrido.pausar(t);
        boolean guardada = guardar(completa);
        if (!completa && !guardada) return; // parada sin nada que enseñar: vuelve al plan
        try {
            JSONObject o = new JSONObject().put("fecha", fecha).put("completa", completa)
                    .put("gps", gps(t).getString("estado"));
            cierre = guardada ? o.put("salida", salida) : o;
        } catch (JSONException e) {
            cierre = null;
        }
    }

    private void tic() {
        h.removeCallbacks(tic);
        if (motor == null || finalizando) return;
        long t = SystemClock.elapsedRealtime();
        if (motor.terminado(t)) {
            acabar();
            return;
        }
        int i = motor.indice(t);
        if (i != ultima) {
            ultima = i;
            ultimoPitido = -1;
            if (i > 0) recorrido.tramo(motor.etapas.get(i).tipo, t); // el primero ya está empezado
            anunciar(motor.etapas.get(i).tipo, Textos.anuncio(motor.etapas, i));
            notificar(t);
        }
        if (motor.pausado()) return;
        long queda = motor.restante(t);
        long seg = (queda + 999) / 1000;
        if (seg <= 3 && seg != ultimoPitido && motor.etapas.get(i).segundos > 5) {
            ultimoPitido = seg;
            pedirAudio();
            pitar(ToneGenerator.TONE_PROP_BEEP, 150);
        }
        h.postDelayed(tic, Math.max(20, queda - (seg - 1) * 1000 + 5));
    }

    private void acabar() {
        finalizando = true;
        if (!fecha.isEmpty()) new Datos(this).marcar(fecha, true);
        long t = SystemClock.elapsedRealtime();
        cerrar(true, t);
        notificar(t);
        anunciar(Etapa.CALMA, fecha.isEmpty() ? "Prueba terminada." : "Entrenamiento terminado."
                + (recorrido.metros() < METROS_MIN ? "" : " " + Textos.distancia(recorrido.metros())) + " ¡Buen trabajo!");
        h.postDelayed(this::stopSelf, 7000); // deja acabar la frase
    }

    private void anunciar(char tipo, String frase) {
        boolean correr = tipo == Etapa.CORRER;
        pedirAudio();
        pitar(correr ? ToneGenerator.TONE_DTMF_D : ToneGenerator.TONE_DTMF_1, 600);
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null && v.hasVibrator()) {
            VibrationEffect e = correr
                    ? VibrationEffect.createWaveform(new long[]{0, 200, 120, 200, 120, 200}, -1)
                    : VibrationEffect.createOneShot(800, VibrationEffect.DEFAULT_AMPLITUDE);
            v.vibrate(e, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
        }
        if (voz) {
            h.postDelayed(() -> {
                if (vozLista && tts != null) tts.speak(frase, TextToSpeech.QUEUE_FLUSH, null, "aviso");
            }, 700);
        }
    }

    private void pitar(int tono, int ms) {
        if (tonos != null) tonos.startTone(tono, ms);
    }

    /** Baja la música mientras dura el aviso. */
    private void pedirAudio() {
        h.removeCallbacks(soltarAudio);
        audio.requestAudioFocus(foco);
        h.postDelayed(soltarAudio, 5000);
    }

    private void soltarAudio() { audio.abandonAudioFocusRequest(foco); }

    private void notificar(long t) {
        getSystemService(NotificationManager.class).notify(ID, aviso(t));
    }

    private Notification aviso(long t) {
        int i = Math.min(motor.indice(t), motor.etapas.size() - 1);
        boolean pausado = motor.pausado();
        String luego = i + 1 < motor.etapas.size()
                ? "Después: " + Textos.nombre(motor.etapas.get(i + 1).tipo).toLowerCase(Locale.ROOT)
                  + ", " + Textos.duracion(motor.etapas.get(i + 1).segundos)
                : "Último tramo";
        PendingIntent abrir = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CANAL)
                .setSmallIcon(R.drawable.ic_aviso)
                .setContentTitle(Textos.nombre(motor.etapas.get(i).tipo) + (pausado ? " (en pausa)" : ""))
                .setContentText(luego)
                .setContentIntent(abrir)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .addAction(accion(pausado ? "Seguir" : "Pausa", PAUSA, 1))
                .addAction(accion("Saltar tramo", SALTAR, 2));
        if (finalizando) {
            b.setContentTitle("Entrenamiento terminado").setContentText("").setShowWhen(false).setActions();
        } else if (!pausado) {
            b.setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
                    .setWhen(System.currentTimeMillis() + motor.restante(t));
        } else {
            b.setShowWhen(false);
        }
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    private Notification.Action accion(String texto, String accion, int codigo) {
        PendingIntent p = PendingIntent.getService(this, codigo,
                new Intent(this, EntrenoService.class).setAction(accion), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(null, texto, p).build();
    }

    @Override
    public void onDestroy() {
        h.removeCallbacksAndMessages(null);
        if (activo == this) activo = null;
        getSystemService(LocationManager.class).removeUpdates(posiciones);
        motor = null;
        if (despierto.isHeld()) despierto.release();
        soltarAudio();
        if (tonos != null) tonos.release();
        if (tts != null) tts.shutdown();
        tts = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) { return null; }
}
