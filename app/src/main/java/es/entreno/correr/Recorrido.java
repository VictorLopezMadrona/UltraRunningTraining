package es.entreno.correr;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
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

        Punto(double lat, double lon, char tipo, boolean corte) {
            this.lat = lat;
            this.lon = lon;
            this.tipo = tipo;
            this.corte = corte;
        }
    }

    /** Lo hecho de verdad en un tramo del plan: si se salta, dura menos. */
    static final class Parcial {
        final char tipo;
        long ms;
        double metros;

        Parcial(char tipo) { this.tipo = tipo; }
    }

    private static final double PRECISION_MAX = 30;  // m; las posiciones peores no se dibujan
    private static final double PRECISION_VELOCIDAD = 60; // m; la velocidad aguanta peor posición
    private static final double PASO_MIN = 5;        // m; menos que esto puede ser ruido
    private static final double VELOCIDAD_MAX = 8;   // m/s; más rápido es un salto del GPS
    private static final double QUIETO = 0.4;        // m/s
    private static final long HUECO = 5_000;         // ms entre dos lecturas para unirlas
    private static final long VENTANA = 20_000;      // ms para el ritmo actual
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
    private final List<long[]> muestras = new ArrayList<>(); // {ms de sesión sin pausas, decímetros}
    private final ArrayDeque<Double> ultimas = new ArrayDeque<>();
    private long[] ultimaMuestra; // {instante, ms de sesión}
    private double anterior, latUltima, lonUltima;
    private boolean doppler, conPosicion;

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
        ultimaMuestra = null;
        ultimas.clear();
        anterior = 0;
        conPosicion = false;
        ventana.clear();
    }

    synchronized void seguir(long ahora) {
        contar(ahora);
        pausado = false;
    }

    /**
     * velocidad es la que mide el propio GPS (efecto Doppler), o NaN si no la da. Es mucho más estable
     * que comparar posiciones, que bailan varios metros: la distancia sale de sumarla segundo a segundo.
     * Las posiciones quedan para el mapa, los huecos sin señal y los móviles que no miden velocidad.
     */
    synchronized void posicion(double lat, double lon, double precision, double velocidad, long t) {
        if (!(precision <= PRECISION_VELOCIDAD)) return;
        boolean mide = velocidad >= 0 && velocidad <= VELOCIDAD_MAX;
        boolean situa = precision <= PRECISION_MAX;
        if (!mide && !situa) return;
        ultimaSenal = t;
        if (pausado || (ultimaMuestra != null && t <= ultimaMuestra[0])) return;
        if (mide) doppler = true;

        if (doppler) {
            if (mide) sumarVelocidad(lat, lon, situa, velocidad, t);
            if (situa) dibujar(lat, lon, precision, velocidad, t);
        } else if (situa) {
            double d = dibujar(lat, lon, precision, velocidad, t);
            if (d >= 0) avanzar(d, t);
        }
    }

    private void sumarVelocidad(double lat, double lon, boolean situa, double velocidad, long t) {
        ultimas.addLast(velocidad);
        if (ultimas.size() > 3) ultimas.removeFirst();
        double v = mediana();
        if (v < QUIETO) v = 0;
        double d = 0;
        if (ultimaMuestra != null) {
            double s = (t - ultimaMuestra[0]) / 1000.0;
            if (t - ultimaMuestra[0] <= HUECO) {
                d = (anterior + v) / 2 * s;
            } else {
                // Sin señal un rato: lo más fiable es la línea recta entre las dos posiciones.
                ultimas.clear();
                ultimas.add(velocidad);
                v = velocidad < QUIETO ? 0 : velocidad;
                d = situa && conPosicion ? Math.min(distancia(latUltima, lonUltima, lat, lon), VELOCIDAD_MAX * s) : (anterior + v) / 2 * s;
            }
        }
        anterior = v;
        if (situa) {
            latUltima = lat;
            lonUltima = lon;
            conPosicion = true;
        }
        avanzar(d, t);
    }

    /** La mediana de las tres últimas quita los picos sueltos. */
    private double mediana() {
        double[] o = new double[ultimas.size()];
        int i = 0;
        for (double x : ultimas) o[i++] = x;
        Arrays.sort(o);
        return o.length == 2 ? (o[0] + o[1]) / 2 : o[o.length / 2];
    }

    /** Añade el punto al trazado si se ha movido de verdad. Devuelve los metros, o -1 si no lo añade. */
    private double dibujar(double lat, double lon, double precision, double velocidad, long t) {
        double d = 0;
        if (ancla != null) {
            if (velocidad < QUIETO || t <= instanteAncla) return -1;
            d = distancia(ancla.lat, ancla.lon, lat, lon);
            if (d < Math.max(PASO_MIN, precision / 2)) return -1;
            // Un salto se descarta; si la posición nueva era la buena, se acepta al pasar unos segundos.
            if (d / ((t - instanteAncla) / 1000.0) > VELOCIDAD_MAX) return -1;
        }
        ancla = new Punto(lat, lon, tipo, corte);
        corte = false;
        instanteAncla = t;
        puntos.add(ancla);
        return d;
    }

    private void avanzar(double d, long t) {
        metros += d;
        actual.metros += d;
        if (tipo == Etapa.CORRER) metrosCorriendo += d;
        long a = Math.max(0, ms + t - desde);
        if (!muestras.isEmpty()) a = Math.max(a, muestras.get(muestras.size() - 1)[0]);
        ultimaMuestra = new long[]{t, a};
        // Una muestra cada dos segundos basta para las gráficas.
        if (muestras.isEmpty() || a - muestras.get(muestras.size() - 1)[0] >= 1900) {
            muestras.add(new long[]{a, Math.round(metros * 10)});
        }
        ventana.addLast(new double[]{t, metros});
        while (ventana.size() > 2 && t - ventana.peekFirst()[0] > VENTANA) ventana.removeFirst();
    }

    synchronized boolean haySenal(long ahora) {
        return ultimaSenal != Long.MIN_VALUE && ahora - ultimaSenal < RECIENTE;
    }

    /** Segundos por kilómetro en los últimos metros, o 0 si no se sabe. */
    synchronized int ritmo(long ahora) {
        if (pausado || ventana.size() < 2 || ultimaMuestra == null || ahora - ultimaMuestra[0] > RECIENTE) return 0;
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
        return muestras.isEmpty() ? 0 : (int) Math.round((muestras.get(muestras.size() - 1)[0] - muestras.get(0)[0]) / 1000.0);
    }

    synchronized boolean doppler() { return doppler; }

    synchronized List<long[]> muestras() { return new ArrayList<>(muestras); }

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
