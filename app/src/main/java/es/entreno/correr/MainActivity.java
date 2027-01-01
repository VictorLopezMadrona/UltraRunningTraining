package es.entreno.correr;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.LocationManager;
import android.net.Uri;
import android.net.http.HttpResponseCache;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;

/** La pantalla es una página local; el temporizador vive en EntrenoService. */
public class MainActivity extends Activity {
    private static final int ABRIR = 1, PERMISO = 2;

    private final ExecutorService fondo = Executors.newSingleThreadExecutor();
    private WebView web;
    private Datos datos;
    private String pendiente;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        datos = new Datos(this);
        try {
            // Los cuadros del mapa ya descargados no se vuelven a pedir.
            HttpResponseCache.install(new File(getCacheDir(), "mapa"), 20_000_000);
        } catch (IOException e) {
            // Sin caché también funciona.
        }
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#FEF5DB"));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setBlockNetworkLoads(true); // solo carga la página incluida en la app
        web.addJavascriptInterface(new Puente(), "Android");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onDestroy() {
        fondo.shutdown();
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("atras()", r -> {
            if (!"true".equals(r)) moveTaskToBack(true);
        });
    }

    private void js(String funcion, String mensaje) {
        runOnUiThread(() -> {
            if (!isDestroyed()) {
                web.evaluateJavascript(funcion + "(" + (mensaje == null ? "null" : JSONObject.quote(mensaje)) + ")", null);
            }
        });
    }

    private boolean falta(String permiso) {
        return checkSelfPermission(permiso) != PackageManager.PERMISSION_GRANTED;
    }

    /** No empieza sin GPS en silencio: si no va a registrar el recorrido, lo pregunta. */
    private void comprobarGps(String fecha) {
        String fallo = falloGps();
        if (fallo.isEmpty()) {
            lanzar(fecha, false);
            return;
        }
        try {
            js("faltaGps", new JSONObject().put("fecha", fecha).put("fallo", fallo).toString());
        } catch (JSONException e) {
            lanzar(fecha, true);
        }
    }

    /** «permiso», «apagada», o vacío si se puede registrar o no se quiere. */
    private String falloGps() {
        LocationManager l = getSystemService(LocationManager.class);
        if (!datos.gps() || !l.getAllProviders().contains(LocationManager.GPS_PROVIDER)) return "";
        if (falta(Manifest.permission.ACCESS_FINE_LOCATION)) return "permiso";
        return l.isProviderEnabled(LocationManager.GPS_PROVIDER) ? "" : "apagada";
    }

    private void lanzar(String fecha, boolean sinGps) {
        startForegroundService(new Intent(this, EntrenoService.class)
                .setAction(EntrenoService.EMPEZAR).putExtra("fecha", fecha).putExtra("sinGps", sinGps));
    }

    @Override
    public void onRequestPermissionsResult(int codigo, String[] permisos, int[] r) {
        // Aunque no dé permiso, el temporizador funciona: solo falta el aviso en pantalla o el recorrido.
        String fecha = pendiente;
        pendiente = null;
        if (codigo == PERMISO && fecha != null) comprobarGps(fecha);
    }

    @Override
    protected void onActivityResult(int codigo, int r, Intent i) {
        super.onActivityResult(codigo, r, i);
        if (codigo != ABRIR || r != RESULT_OK || i == null || i.getData() == null) return;
        Uri uri = i.getData();
        fondo.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException();
                datos.guardar(Datos.texto(in), "");
                js("planCambiado", null);
            } catch (Plan.Error e) {
                js("planCambiado", e.getMessage());
            } catch (IOException | RuntimeException e) {
                js("planCambiado", "No se ha podido leer el archivo.");
            }
        });
    }

    private final class Puente {
        @JavascriptInterface
        public String datos() throws JSONException { return datos.json().toString(); }

        @JavascriptInterface
        public String estado() throws JSONException { return EntrenoService.estado().toString(); }

        @JavascriptInterface
        public void vista() { EntrenoService.vista(); }

        @JavascriptInterface
        public void empezar(String fecha) {
            runOnUiThread(() -> {
                List<String> faltan = new ArrayList<>();
                if (Build.VERSION.SDK_INT >= 33 && falta(Manifest.permission.POST_NOTIFICATIONS)) {
                    faltan.add(Manifest.permission.POST_NOTIFICATIONS);
                }
                if (datos.gps() && falta(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    faltan.add(Manifest.permission.ACCESS_FINE_LOCATION);
                    faltan.add(Manifest.permission.ACCESS_COARSE_LOCATION); // Android exige pedirlos juntos
                }
                if (!faltan.isEmpty()) {
                    pendiente = fecha;
                    requestPermissions(faltan.toArray(new String[0]), PERMISO);
                } else {
                    comprobarGps(fecha);
                }
            });
        }

        @JavascriptInterface
        public void empezarSinGps(String fecha) { runOnUiThread(() -> lanzar(fecha, true)); }

        @JavascriptInterface
        public String falloGps() { return MainActivity.this.falloGps(); }

        /** Abre la pantalla de Android donde se arregla el fallo. */
        @JavascriptInterface
        public void arreglarGps(String fallo) {
            runOnUiThread(() -> {
                try {
                    startActivity("permiso".equals(fallo)
                            ? new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null))
                            : new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                } catch (android.content.ActivityNotFoundException e) {
                    startActivity(new Intent(Settings.ACTION_SETTINGS));
                }
            });
        }

        @JavascriptInterface
        public void orden(String accion) {
            runOnUiThread(() -> startService(new Intent(MainActivity.this, EntrenoService.class).setAction(accion)));
        }

        @JavascriptInterface
        public void marcar(String fecha, boolean hecha) { datos.marcar(fecha, hecha); }

        @JavascriptInterface
        public void ajustes(int calentar, int calma, boolean voz, boolean gps) {
            datos.ajustes(calentar, calma, voz, gps);
        }

        @JavascriptInterface
        public String salidas() { return new Salidas(MainActivity.this).lista().toString(); }

        /** La salida con su recorrido, o una cadena vacía si no se puede leer. */
        @JavascriptInterface
        public String salida(String id) {
            try {
                return new Salidas(MainActivity.this).leer(id, true).toString();
            } catch (IOException | JSONException | RuntimeException e) {
                return "";
            }
        }

        @JavascriptInterface
        public boolean hayLecturas(String id) {
            try {
                return !new Salidas(MainActivity.this).lecturas(id).isEmpty();
            } catch (IOException | RuntimeException e) {
                return false;
            }
        }

        @JavascriptInterface
        public void compartirLecturas(String id) {
            runOnUiThread(() -> {
                try {
                    String texto = "segundo,precision_m,velocidad_ms,margen_ms,metros\n"
                            + new Salidas(MainActivity.this).lecturas(id).replace(';', '\n');
                    startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, texto), null));
                } catch (IOException | RuntimeException e) {
                    js("noCompartido", null);
                }
            });
        }

        /** Devuelve si se ha guardado. */
        @JavascriptInterface
        public boolean comentar(String id, String texto) {
            try {
                new Salidas(MainActivity.this).comentar(id, texto);
                return true;
            } catch (IOException | RuntimeException e) {
                return false;
            }
        }

        @JavascriptInterface
        public void borrarSalida(String id) { new Salidas(MainActivity.this).borrar(id); }

        @JavascriptInterface
        public void mosaico(int z, int x, int y) {
            fondo.execute(() -> {
                String clave = z + "/" + x + "/" + y;
                try {
                    js("mosaico", clave + " " + Datos.mosaico(z, x, y));
                } catch (IOException | RuntimeException e) {
                    js("mosaico", clave);
                }
            });
        }

        /** Devuelve el error, o una cadena vacía si se ha guardado. */
        @JavascriptInterface
        public String guardarTabla(String csv) {
            try {
                datos.guardar(csv, "");
                return "";
            } catch (Plan.Error e) {
                return e.getMessage();
            }
        }

        @JavascriptInterface
        public void usarEnlace(String enlace) {
            fondo.execute(() -> {
                try {
                    datos.guardar(Datos.descargar(enlace), enlace);
                    js("planCambiado", null);
                } catch (Plan.Error e) {
                    js("planCambiado", e.getMessage());
                } catch (java.net.MalformedURLException e) {
                    js("planCambiado", "Ese enlace no es válido.");
                } catch (IOException | RuntimeException e) {
                    js("planCambiado", "No se ha podido descargar el plan. Revisa la conexión y el enlace.");
                }
            });
        }

        /** Al abrir la app: si falla, se queda el plan guardado. */
        @JavascriptInterface
        public void sincronizar() {
            String enlace = datos.enlace();
            if (enlace.isEmpty()) return;
            fondo.execute(() -> {
                try {
                    String nuevo = Datos.descargar(enlace);
                    if (nuevo.equals(datos.csv()) || !enlace.equals(datos.enlace())) return;
                    datos.guardar(nuevo, enlace);
                    js("planSincronizado", null);
                } catch (Plan.Error e) {
                    js("planSincronizado", "El plan del enlace tiene un error y se mantiene el anterior. " + e.getMessage());
                } catch (IOException | RuntimeException e) {
                    // Sin conexión: nada que hacer.
                }
            });
        }

        @JavascriptInterface
        public void abrirArchivo() {
            runOnUiThread(() -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), ABRIR));
        }

        @JavascriptInterface
        public void barra(String color, boolean textoOscuro) {
            runOnUiThread(() -> {
                int c = Color.parseColor(color);
                getWindow().setStatusBarColor(c);
                getWindow().setNavigationBarColor(c);
                getWindow().getDecorView().setSystemUiVisibility(textoOscuro
                        ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
            });
        }
    }
}
