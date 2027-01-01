package es.entreno.correr;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Plan, ajustes y sesiones hechas, guardados en el móvil. */
final class Datos {
    static final String ENLACE_INICIAL =
            "https://raw.githubusercontent.com/VictorLopezMadrona/UltraRunningTraining/main/plan/plan.csv";
    private static final int MAX_BYTES = 1_000_000;

    private final Context ctx;
    private final SharedPreferences p;

    Datos(Context c) {
        ctx = c.getApplicationContext();
        p = ctx.getSharedPreferences("entreno", Context.MODE_PRIVATE);
    }

    String csv() {
        String s = p.getString("csv", null);
        if (s != null) return s;
        try (InputStream in = ctx.getAssets().open("plan.csv")) {
            return texto(in);
        } catch (IOException e) {
            return "";
        }
    }

    /** Vacío si el plan es propio (archivo o editado a mano). */
    String enlace() { return p.getString("enlace", ENLACE_INICIAL); }

    int calentar() { return p.getInt("calentar", 5); }
    int calma() { return p.getInt("calma", 5); }
    boolean voz() { return p.getBoolean("voz", true); }

    boolean gps() { return p.getBoolean("gps", true); }

    void ajustes(int calentar, int calma, boolean voz, boolean gps) {
        p.edit().putInt("calentar", limite(calentar)).putInt("calma", limite(calma)).putBoolean("voz", voz)
                .putBoolean("gps", gps).apply();
    }

    private static int limite(int min) { return Math.max(0, Math.min(60, min)); }

    /** Comprueba la tabla antes de sustituir la que había. */
    void guardar(String csv, String enlace) throws Plan.Error {
        Plan.leer(csv);
        p.edit().putString("csv", csv).putString("enlace", enlace).apply();
    }

    synchronized void marcar(String fecha, boolean hecha) {
        Set<String> s = new HashSet<>(p.getStringSet("hechas", new HashSet<>()));
        if (hecha) s.add(fecha); else s.remove(fecha);
        p.edit().putStringSet("hechas", s).apply();
    }

    /** Sesión completa, con calentamiento y vuelta a la calma. */
    List<Etapa> completa(List<Etapa> central) {
        List<Etapa> l = new ArrayList<>();
        if (calentar() > 0) l.add(new Etapa(Etapa.CALENTAR, calentar() * 60));
        l.addAll(central);
        if (calma() > 0) l.add(new Etapa(Etapa.CALMA, calma() * 60));
        return l;
    }

    List<Etapa> sesion(String fecha) {
        try {
            List<Etapa> l = Plan.leer(csv()).get(fecha);
            return l == null ? null : completa(l);
        } catch (Plan.Error e) {
            return null;
        }
    }

    static List<Etapa> prueba() {
        List<Etapa> l = new ArrayList<>();
        l.add(new Etapa(Etapa.CALENTAR, 10));
        for (int i = 0; i < 2; i++) {
            l.add(new Etapa(Etapa.CORRER, 15));
            l.add(new Etapa(Etapa.ANDAR, 10));
        }
        return l;
    }

    static JSONArray json(List<Etapa> etapas) throws JSONException {
        JSONArray a = new JSONArray();
        for (Etapa e : etapas) a.put(new JSONObject().put("t", String.valueOf(e.tipo)).put("s", e.segundos));
        return a;
    }

    JSONObject json() throws JSONException {
        JSONObject o = new JSONObject()
                .put("csv", csv()).put("enlace", enlace()).put("enlaceInicial", ENLACE_INICIAL)
                .put("calentar", calentar()).put("calma", calma()).put("voz", voz()).put("gps", gps());
        JSONArray sesiones = new JSONArray();
        Set<String> hechas = p.getStringSet("hechas", new HashSet<>());
        try {
            for (Map.Entry<String, List<Etapa>> e : Plan.leer(csv()).entrySet()) {
                sesiones.put(new JSONObject().put("fecha", e.getKey())
                        .put("hecha", hechas.contains(e.getKey()))
                        .put("etapas", json(completa(e.getValue()))));
            }
        } catch (Plan.Error e) {
            o.put("error", e.getMessage());
        }
        return o.put("sesiones", sesiones);
    }

    /** Un cuadro del mapa de OpenStreetMap, como data URI. */
    static String mosaico(int z, int x, int y) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(
                "https://tile.openstreetmap.org/" + z + "/" + x + "/" + y + ".png").openConnection();
        try {
            c.setConnectTimeout(10_000);
            c.setReadTimeout(10_000);
            c.setRequestProperty("User-Agent", "UltraRunningTraining (Android)");
            if (c.getResponseCode() != 200) throw new IOException("mapa");
            try (InputStream in = c.getInputStream()) {
                return "data:image/png;base64," + Base64.encodeToString(bytes(in), Base64.NO_WRAP);
            }
        } finally {
            c.disconnect();
        }
    }

    static String descargar(String enlace) throws IOException {
        URL url = new URL(enlace);
        if (!"https".equals(url.getProtocol())) throw new IOException("El enlace debe empezar por https://");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        try {
            c.setConnectTimeout(10_000);
            c.setReadTimeout(10_000);
            c.setUseCaches(false);
            if (c.getResponseCode() != 200) throw new IOException("El enlace responde con el error " + c.getResponseCode() + ".");
            try (InputStream in = c.getInputStream()) {
                return texto(in);
            }
        } finally {
            c.disconnect();
        }
    }

    static String texto(InputStream in) throws IOException {
        return new String(bytes(in), StandardCharsets.UTF_8);
    }

    private static byte[] bytes(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] t = new byte[8192];
        for (int n; (n = in.read(t)) > 0; ) {
            b.write(t, 0, n);
            if (b.size() > MAX_BYTES) throw new IOException("El archivo es demasiado grande.");
        }
        return b.toByteArray();
    }
}
