package es.entreno.correr;

/** Un tramo de la sesión: calentar, correr, andar o volver a la calma. */
final class Etapa {
    static final char CALENTAR = 'K', CORRER = 'C', ANDAR = 'A', CALMA = 'F';

    final char tipo;
    final int segundos;

    Etapa(char tipo, int segundos) {
        this.tipo = tipo;
        this.segundos = segundos;
    }
}
