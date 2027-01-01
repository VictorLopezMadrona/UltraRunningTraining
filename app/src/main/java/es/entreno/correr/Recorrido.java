package es.entreno.correr;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Distancia, tiempo y ritmo a partir de las posiciones del GPS. Los instantes son
 * milisegundos monótonos. Separa lo que se hace corriendo de lo demás.
 */
final class Recorrido {
    static final class Punto {
        final double lat, lon;
        final char tipo;
        final boolean corte; // no se une con el anterior: hubo una pausa
        final long ms;       // tiempo de sesión, sin las pausas
        final double metros; // distancia desde el principio

        Punto(double lat, double lon, char tipo, boolean corte, long ms, double metros) {
            this.lat = lat;
            this.lon = lon;
            this.tipo = tipo;
            this.corte = corte;
            this.ms = ms;
            this.metros = metros;
        }
    }

    /** Lo hecho de verdad en un tramo del plan: si se salta, dura menos. */
    static final class Parcial {
        final char tipo;
        long ms;
        double metros;

        Parcial(char tipo) { this.tipo = tipo; }
    }

    private static final double PRECISION_MAX = 30;  // m; las posiciones peores se ignoran
    private static final double PASO_MIN = 5;        // m; menos que esto puede ser ruido
    private static final double VELOCIDAD_MAX = 8;   // m/s; más rápido es un salto del GPS
    private static final double QUIETO = 0.4;        // m/s
    private static final long VENTANA = 25_000;      // ms para el ritmo actual
    private static final long RECIENTE = 12_000;     // ms sin señal para dejar de mostrarlo

    private final List<Punto> puntos = new ArrayList<>();
    private final List<Parcial> parciales = new ArrayList<>();
    private Parcial actual;
    private final ArrayDeque<double[]> ventana = new ArrayDeque<>(); // {instante, metros}
    private char tipo;
    private boolean pausado, corte;
    private long desde, ultimaSenal = Long.MIN_VALUE, instanteAncla;
    private long ms, msCorriendo;
    private double metros, metrosCorriendo;
    private Punto ancla;

    Recorrido(char tipo, long ahora) {
        this.tipo = tipo;
        this.desde = ahora;
        empezarParcial();
    }

    private void empezarParcial() {
        actual = new Parcial(tipo);
        parciales.add(actual);
    }

    /** Pone el tiempo al día sin cambiar de tramo. */
    synchronized void contar(long ahora) {
        if (!pausado) {
            long d = Math.max(0, ahora - desde);
            ms += d;
            actual.ms += d;
            if (tipo == Etapa.CORRER) msCorriendo += d;
        }
        desde = ahora;
    }

    /** Empieza el siguiente tramo del plan, aunque sea del mismo tipo. */
    synchronized void tramo(char nuevo, long ahora) {
        contar(ahora);
        boolean igual = nuevo == tipo;
        tipo = nuevo;
        empezarParcial();
        if (igual) return;
        // El ritmo actual no mezcla correr y andar.
        while (ventana.size() > 1) ventana.removeFirst();
    }

    synchronized void pausar(long ahora) {
        contar(ahora);
        pausado = true;
        ancla = null;
        corte = true;
        ventana.clear();
    }

    synchronized void seguir(long ahora) {
        contar(ahora);
        pausado = false;
    }

    /** velocidad es la que da el propio GPS, o NaN si no la da. */
    synchronized void posicion(double lat, double lon, double precision, double velocidad, long t) {
        if (!(precision <= PRECISION_MAX)) return;
        ultimaSenal = t;
        if (pausado) return;
        if (ancla == null) {
            fijar(new Punto(lat, lon, tipo, corte, activo(t), metros), t);
            corte = false;
            return;
        }
        if (velocidad < QUIETO || t <= instanteAncla) return;
        double d = distancia(ancla.lat, ancla.lon, lat, lon);
        if (d < Math.max(PASO_MIN, precision / 2)) return;
        // Un salto se descarta; si la posición nueva era la buena, se acepta al pasar unos segundos.
        if (d / ((t - instanteAncla) / 1000.0) > VELOCIDAD_MAX) return;
        metros += d;
        actual.metros += d;
        if (tipo == Etapa.CORRER) metrosCorriendo += d;
        fijar(new Punto(lat, lon, tipo, false, activo(t), metros), t);
    }

    /** Tiempo de sesión en el instante t. Nunca retrocede respecto al último punto. */
    private long activo(long t) {
        long a = Math.max(0, ms + t - desde);
        return puntos.isEmpty() ? a : Math.max(a, puntos.get(puntos.size() - 1).ms);
    }

    private void fijar(Punto p, long t) {
        ancla = p;
        instanteAncla = t;
        puntos.add(p);
        ventana.addLast(new double[]{t, metros});
        while (ventana.size() > 2 && t - ventana.peekFirst()[0] > VENTANA) ventana.removeFirst();
    }

    synchronized boolean haySenal(long ahora) {
        return ultimaSenal != Long.MIN_VALUE && ahora - ultimaSenal < RECIENTE;
    }

    /** Segundos por kilómetro en los últimos metros, o 0 si no se sabe. */
    synchronized int ritmo(long ahora) {
        if (pausado || ventana.size() < 2 || ahora - instanteAncla > RECIENTE) return 0;
        double[] a = ventana.peekFirst(), b = ventana.peekLast();
        double d = b[1] - a[1];
        return d < 15 ? 0 : (int) Math.round((b[0] - a[0]) / d);
    }

    synchronized double metros() { return metros; }
    synchronized double metrosCorriendo() { return metrosCorriendo; }
    synchronized int segundos() { return (int) Math.round(ms / 1000.0); }
    synchronized int segundosCorriendo() { return (int) Math.round(msCorriendo / 1000.0); }
    /** Segundos entre la primera posición y la última: para las medias, sin contar la espera de señal. */
    synchronized int segundosConGps() {
        return puntos.isEmpty() ? 0 : (int) Math.round((puntos.get(puntos.size() - 1).ms - puntos.get(0).ms) / 1000.0);
    }

    synchronized List<Punto> puntos() { return new ArrayList<>(puntos); }

    /** Solo los tramos en los que se ha estado al menos un segundo. */
    synchronized List<Parcial> parciales() {
        List<Parcial> l = new ArrayList<>();
        for (Parcial p : parciales) if (p.ms >= 1000) l.add(p);
        return l;
    }

    static double distancia(double lat1, double lon1, double lat2, double lon2) {
        double a = Math.toRadians(lat2 - lat1), b = Math.toRadians(lon2 - lon1);
        double h = Math.pow(Math.sin(a / 2), 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(b / 2), 2);
        return 2 * 6_371_000 * Math.asin(Math.min(1, Math.sqrt(h)));
    }
}
