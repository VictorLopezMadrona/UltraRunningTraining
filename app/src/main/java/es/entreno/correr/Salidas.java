package es.entreno.correr;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Salidas hechas con GPS, un archivo por salida: el resumen en la primera línea y el recorrido
 * en la segunda. Están en la carpeta que Android no copia a la nube: no salen del móvil.
 */
final class Salidas {
    private final File carpeta;

    Salidas(Context c) { carpeta = new File(c.getNoBackupFilesDir(), "salidas"); }

    private File archivo(String id) {
        if (!id.matches("\\d{1,15}")) throw new IllegalArgumentException("id");
        return new File(carpeta, id + ".json");
    }

    void guardar(String id, String fecha, boolean completa, Recorrido r) throws IOException, JSONException {
        JSONObject resumen = new JSONObject().put("id", id).put("fecha", fecha).put("completa", completa)
                .put("seg", r.segundos()).put("segC", r.segundosCorriendo()).put("segGps", r.segundosConGps())
                .put("m", Math.round(r.metros())).put("mC", Math.round(r.metrosCorriendo()));
        JSONArray tramos = new JSONArray();
        long hasta = 0; // se redondea el acumulado, para que los tramos cuadren con el total
        for (Recorrido.Parcial p : r.parciales()) {
            long antes = Math.round(hasta / 1000.0);
            hasta += p.ms;
            tramos.put(new JSONObject().put("t", String.valueOf(p.tipo)).put("s", Math.round(hasta / 1000.0) - antes)
                    .put("m", Math.round(p.metros)));
        }
        resumen.put("tramos", tramos);
        JSONArray puntos = new JSONArray();
        for (Recorrido.Punto p : r.puntos()) {
            puntos.put(new JSONArray().put(Math.round(p.lat * 1e6) / 1e6).put(Math.round(p.lon * 1e6) / 1e6)
                    .put(String.valueOf(p.tipo)).put(p.corte ? 1 : 0)
                    .put(Math.round(p.ms / 100.0) / 10.0).put(Math.round(p.metros * 10) / 10.0));
        }
        if (!carpeta.isDirectory() && !carpeta.mkdirs()) throw new IOException("carpeta");
        // Se escribe aparte y se cambia al final, para no dejar nunca un archivo a medias.
        File nuevo = new File(carpeta, id + ".tmp");
        try (FileOutputStream f = new FileOutputStream(nuevo)) {
            f.write((resumen + "\n" + puntos + "\n").getBytes(StandardCharsets.UTF_8));
            f.getFD().sync();
        }
        if (!nuevo.renameTo(archivo(id))) throw new IOException("guardar");
    }

    /** Resúmenes, de la más reciente a la más antigua. */
    JSONArray lista() {
        JSONArray a = new JSONArray();
        String[] n = carpeta.list((d, x) -> x.endsWith(".json"));
        if (n == null) return a;
        Arrays.sort(n);
        for (int i = n.length - 1; i >= 0; i--) {
            try {
                a.put(leer(n[i].replace(".json", ""), false));
            } catch (IOException | JSONException | RuntimeException e) {
                // Un archivo dañado no debe ocultar los demás.
            }
        }
        return a;
    }

    JSONObject leer(String id, boolean conPuntos) throws IOException, JSONException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(archivo(id)), StandardCharsets.UTF_8))) {
            String linea = r.readLine();
            if (linea == null) throw new IOException("vacío");
            JSONObject o = new JSONObject(linea);
            if (conPuntos) o.put("puntos", new JSONArray(r.readLine()));
            return o;
        }
    }

    void borrar(String id) { archivo(id).delete(); }
}
