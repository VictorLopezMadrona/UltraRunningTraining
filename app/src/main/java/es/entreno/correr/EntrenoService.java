package es.entreno.correr;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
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
    private static volatile String terminada; // fecha de la sesión recién acabada, "" si era la prueba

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

    /** Estado para la pantalla. Se llama desde el hilo del WebView. */
    static JSONObject estado() throws JSONException {
        JSONObject o = new JSONObject();
        String fin = terminada;
        if (fin != null) o.put("terminada", fin);
        EntrenoService s = activo;
        Motor m = s == null ? null : s.motor;
        long t = SystemClock.elapsedRealtime();
        if (m == null || fin != null || m.terminado(t)) return o.put("activo", false);
        return o.put("activo", true).put("fecha", s.fecha).put("indice", m.indice(t))
                .put("restante", m.restante(t)).put("avance", m.avance(t))
                .put("pausado", m.pausado()).put("etapas", Datos.json(m.etapas));
    }

    static void vista() { terminada = null; }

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
            if (motor == null) empezar(i.getStringExtra("fecha"), t);
            else startForeground(ID, aviso(t));
        } else if (motor == null) {
            stopSelf();
        } else if (finalizando) {
            return START_NOT_STICKY;
        } else if (PAUSA.equals(accion)) {
            if (motor.pausado()) {
                motor.seguir(t);
                despierto.acquire(12 * 3600_000L);
            } else {
                motor.pausar(t);
                despierto.release();
            }
            notificar(t);
            tic();
        } else if (SALTAR.equals(accion)) {
            motor.saltar(t);
            tic();
        } else if (PARAR.equals(accion)) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void empezar(String f, long t) {
        Datos d = new Datos(this);
        fecha = f == null ? "" : f;
        List<Etapa> etapas = fecha.isEmpty() ? Datos.prueba() : d.sesion(fecha);
        if (etapas == null) etapas = Datos.prueba();
        voz = d.voz();
        terminada = null;
        motor = new Motor(etapas, t);
        activo = this;
        startForeground(ID, aviso(t));
        despierto.acquire(12 * 3600_000L);
        // Un margen para que arranque la voz del primer aviso.
        h.postDelayed(tic, 600);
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
        terminada = fecha;
        notificar(SystemClock.elapsedRealtime());
        anunciar(Etapa.CALMA, fecha.isEmpty() ? "Prueba terminada." : "Entrenamiento terminado. ¡Buen trabajo!");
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
