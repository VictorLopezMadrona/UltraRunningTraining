package es.entreno.correr;

import java.util.List;

/**
 * Reloj de la sesión. Calcula la etapa a partir del tiempo transcurrido, así que
 * no acumula retraso aunque el sistema avise tarde. «ahora» son milisegundos monótonos.
 */
final class Motor {
    final List<Etapa> etapas;
    private final long total;
    private long acumulado;   // ms avanzados hasta la última pausa o salto
    private long desde;       // instante en el que se reanudó
    private boolean pausado;

    Motor(List<Etapa> etapas, long ahora) {
        this.etapas = etapas;
        this.desde = ahora;
        this.total = inicio(etapas.size());
    }

    private long inicio(int indice) {
        long t = 0;
        for (int i = 0; i < indice; i++) t += etapas.get(i).segundos * 1000L;
        return t;
    }

    synchronized long avance(long ahora) {
        return Math.min(total, acumulado + (pausado ? 0 : ahora - desde));
    }

    synchronized boolean terminado(long ahora) { return avance(ahora) >= total; }

    synchronized boolean pausado() { return pausado; }

    /** Etapa actual, o etapas.size() si ha terminado. */
    synchronized int indice(long ahora) {
        long a = avance(ahora), t = 0;
        for (int i = 0; i < etapas.size(); i++) {
            t += etapas.get(i).segundos * 1000L;
            if (a < t) return i;
        }
        return etapas.size();
    }

    /** Milisegundos que quedan de la etapa actual. */
    synchronized long restante(long ahora) {
        int i = indice(ahora);
        return i == etapas.size() ? 0 : inicio(i + 1) - avance(ahora);
    }

    synchronized void pausar(long ahora) {
        if (pausado) return;
        acumulado = avance(ahora);
        pausado = true;
    }

    synchronized void seguir(long ahora) {
        if (!pausado) return;
        desde = ahora;
        pausado = false;
    }

    synchronized void saltar(long ahora) {
        int i = indice(ahora);
        if (i == etapas.size()) return;
        acumulado = inicio(i + 1);
        desde = ahora;
    }
}
