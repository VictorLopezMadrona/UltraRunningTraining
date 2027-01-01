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
 * en la segunda, la distancia a lo largo del tiempo en la tercera y las lecturas del GPS, sin
 * coordenadas, en la cuarta. Están en la carpeta que Android no copia a la nube: no salen del móvil.
 */
final class Salidas {
    private final File carpeta;

    Salidas(Context c) { carpeta = new File(c.getNoBackupFilesDir(), "salidas"); }

    private File archivo(String id) {
        if (!id.matches("\\d{1,15}")) throw new IllegalArgumentException("id");
        return new File(carpeta, id + ".json");
    }

    void guardar(String id, String fecha, boolean completa, Recorrido r, String lecturas) throws IOException, JSONException {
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
        // Instante (s) y distancia (m) a lo largo de la sesión, para las gráficas.
        JSONArray serie = new JSONArray();
        for (long[] x : r.muestras()) serie.put(new JSONArray().put(x[0] / 100 / 10.0).put(x[1] / 10.0));
        resumen.put("doppler", r.doppler());
        JSONArray puntos = new JSONArray();
        for (Recorrido.Punto p : r.puntos()) {
            puntos.put(new JSONArray().put(Math.round(p.lat * 1e6) / 1e6).put(Math.round(p.lon * 1e6) / 1e6)
                    .put(String.valueOf(p.tipo)).put(p.corte ? 1 : 0));
        }
        if (!carpeta.isDirectory() && !carpeta.mkdirs()) throw new IOException("carpeta");
        // Se escribe aparte y se cambia al final, para no dejar nunca un archivo a medias.
        File nuevo = new File(carpeta, id + ".tmp");
        try (FileOutputStream f = new FileOutputStream(nuevo)) {
            f.write((resumen + "\n" + puntos + "\n" + serie + "\n" + lecturas + "\n").getBytes(StandardCharsets.UTF_8));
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
            JSONObject o = new JSONObject(linea).put("comentario", leerComentario(id));
            if (conPuntos) {
                o.put("puntos", new JSONArray(r.readLine()));
                // Las salidas de antes de la versión 1.11 no tienen esta línea.
                String serie = r.readLine();
                if (serie != null) o.put("serie", new JSONArray(serie));
            }
            return o;
        }
    }

    /** Lecturas del GPS sin coordenadas, para revisar los cálculos. Vacío si no las hay. */
    String lecturas(String id) throws IOException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(archivo(id)), StandardCharsets.UTF_8))) {
            for (int i = 0; i < 3; i++) r.readLine();
            String l = r.readLine();
            return l == null ? "" : l;
        }
    }

    /** El comentario va en su propio archivo, para no reescribir la salida entera al editarlo. */
    private File comentario(String id) {
        archivo(id); // comprueba el id
        return new File(carpeta, id + ".txt");
    }

    private String leerComentario(String id) {
        File f = comentario(id);
        if (!f.exists()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            return Datos.texto(in);
        } catch (IOException e) {
            return "";
        }
    }

    void comentar(String id, String texto) throws IOException {
        File f = comentario(id);
        if (texto.trim().isEmpty()) {
            if (f.exists() && !f.delete()) throw new IOException("borrar");
            return;
        }
        if (!archivo(id).exists()) throw new IOException("salida");
        File nuevo = new File(carpeta, id + ".txt.tmp");
        try (FileOutputStream o = new FileOutputStream(nuevo)) {
            o.write(texto.getBytes(StandardCharsets.UTF_8));
            o.getFD().sync();
        }
        if (!nuevo.renameTo(f)) throw new IOException("guardar");
    }

    void borrar(String id) {
        archivo(id).delete();
        comentario(id).delete();
    }
}
