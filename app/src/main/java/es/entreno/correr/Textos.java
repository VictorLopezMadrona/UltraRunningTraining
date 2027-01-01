package es.entreno.correr;

import java.util.List;

/** Lo que dice la voz. */
final class Textos {
    private Textos() { }

    static String nombre(char tipo) {
        switch (tipo) {
            case Etapa.CORRER: return "Corre";
            case Etapa.ANDAR: return "Anda";
            case Etapa.CALENTAR: return "Calienta andando";
            default: return "Vuelta a la calma";
        }
    }

    static String duracion(int s) {
        int h = s / 3600, m = s % 3600 / 60, r = s % 60;
        StringBuilder b = new StringBuilder();
        if (h > 0) b.append(h == 1 ? "una hora" : h + " horas");
        if (m > 0) b.append(b.length() > 0 ? (r > 0 ? ", " : " y ") : "").append(m == 1 ? "un minuto" : m + " minutos");
        if (r > 0) b.append(b.length() > 0 ? " y " : "").append(r == 1 ? "un segundo" : r + " segundos");
        return b.toString();
    }

    static String distancia(double metros) {
        if (metros < 1000) return Math.round(metros / 10) * 10 + " metros.";
        return String.format(new java.util.Locale("es", "ES"), "%.1f", metros / 1000) + " kilómetros.";
    }

    static String anuncio(List<Etapa> etapas, int indice) {
        Etapa e = etapas.get(indice);
        String texto = nombre(e.tipo) + ", " + duracion(e.segundos) + ".";
        if (e.tipo != Etapa.CORRER) return texto;
        int hechas = 0, total = 0;
        for (int i = 0; i < etapas.size(); i++) {
            if (etapas.get(i).tipo != Etapa.CORRER) continue;
            total++;
            if (i <= indice) hechas++;
        }
        if (total == 1) return texto;
        return texto + (hechas == total ? " Última serie." : " Serie " + hechas + " de " + total + ".");
    }
}
