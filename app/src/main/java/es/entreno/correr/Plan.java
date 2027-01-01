package es.entreno.correr;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lee la tabla del plan: fecha, repeticiones, correr, andar.
 * Las filas con la misma fecha se hacen seguidas, en el orden de la tabla.
 */
final class Plan {
    static final class Error extends Exception {
        Error(String mensaje) { super(mensaje); }
    }

    private static final Pattern ISO = Pattern.compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})");
    private static final Pattern ES = Pattern.compile("(\\d{1,2})/(\\d{1,2})/(\\d{4})");
    private static final int MAX_ETAPAS = 500;
    private static final int MAX_TRAMO = 12 * 3600;

    private Plan() { }

    /** Sesiones ordenadas por fecha (AAAA-MM-DD). */
    static Map<String, List<Etapa>> leer(String csv) throws Error {
        Map<String, List<Etapa>> plan = new TreeMap<>();
        String[] lineas = csv.replace("\uFEFF", "").split("\\r\\n|\\n|\\r");
        boolean primera = true;
        for (int i = 0; i < lineas.length; i++) {
            String linea = lineas[i].trim();
            if (linea.isEmpty() || linea.startsWith("#") || linea.matches("[,;\\t\\s]+")) continue;
            String sep = linea.indexOf(';') >= 0 ? ";" : linea.indexOf('\t') >= 0 ? "\t" : ",";
            String[] c = linea.split(Pattern.quote(sep), -1);
            for (int j = 0; j < c.length; j++) c[j] = c[j].trim().replaceAll("^\"|\"$", "").trim();
            if (primera) {
                primera = false;
                if (c[0].toLowerCase(Locale.ROOT).startsWith("fecha")) continue;
            }
            String donde = "Fila " + (i + 1) + ": ";
            if (c.length < 4) throw new Error(donde + "faltan columnas. Son fecha, repeticiones, correr y andar.");

            String fecha = fecha(c[0], donde);
            int veces;
            try {
                veces = Integer.parseInt(c[1]);
            } catch (NumberFormatException e) {
                throw new Error(donde + "las repeticiones deben ser un número entero, no «" + c[1] + "».");
            }
            if (veces < 1 || veces > 100) throw new Error(donde + "las repeticiones deben estar entre 1 y 100.");
            int correr = tiempo(c[2], donde), andar = tiempo(c[3], donde);
            if (correr + andar == 0) throw new Error(donde + "correr y andar no pueden ser 0 a la vez.");

            List<Etapa> etapas = plan.computeIfAbsent(fecha, k -> new ArrayList<>());
            for (int v = 0; v < veces; v++) {
                if (correr > 0) etapas.add(new Etapa(Etapa.CORRER, correr));
                if (andar > 0) etapas.add(new Etapa(Etapa.ANDAR, andar));
            }
            if (etapas.size() > MAX_ETAPAS) throw new Error(donde + "la sesión tiene demasiados tramos.");
        }
        if (plan.isEmpty()) throw new Error("La tabla no tiene ninguna sesión.");
        return plan;
    }

    private static String fecha(String s, String donde) throws Error {
        try {
            Matcher m = ISO.matcher(s);
            if (m.matches()) return LocalDate.of(n(m, 1), n(m, 2), n(m, 3)).toString();
            m = ES.matcher(s);
            if (m.matches()) return LocalDate.of(n(m, 3), n(m, 2), n(m, 1)).toString();
        } catch (DateTimeException e) {
            throw new Error(donde + "la fecha «" + s + "» no existe.");
        }
        throw new Error(donde + "no entiendo la fecha «" + s + "». Usa 2027-01-05 o 05/01/2027.");
    }

    private static int n(Matcher m, int grupo) {
        return Integer.parseInt(m.group(grupo));
    }

    /** «1:30» son minutos y segundos, «1:05:00» horas, y un número suelto son minutos. */
    private static int tiempo(String s, String donde) throws Error {
        if (s.isEmpty()) return 0;
        long seg = -1;
        if (s.matches("\\d{1,3}:[0-5]?\\d")) {
            String[] p = s.split(":");
            seg = Long.parseLong(p[0]) * 60 + Long.parseLong(p[1]);
        } else if (s.matches("\\d{1,2}:[0-5]?\\d:[0-5]?\\d")) {
            String[] p = s.split(":");
            seg = Long.parseLong(p[0]) * 3600 + Long.parseLong(p[1]) * 60 + Long.parseLong(p[2]);
        } else if (s.matches("\\d{1,3}([.,]\\d+)?")) {
            seg = Math.round(Double.parseDouble(s.replace(',', '.')) * 60);
        }
        if (seg < 0) throw new Error(donde + "no entiendo el tiempo «" + s + "». Usa minutos:segundos, como 1:30.");
        if (seg > MAX_TRAMO) throw new Error(donde + "el tramo «" + s + "» es demasiado largo.");
        return (int) seg;
    }
}
