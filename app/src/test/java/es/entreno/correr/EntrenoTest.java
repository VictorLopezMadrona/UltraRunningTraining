package es.entreno.correr;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class EntrenoTest {
    private static String resumen(List<Etapa> l) {
        StringBuilder b = new StringBuilder();
        for (Etapa e : l) b.append(e.tipo).append(e.segundos).append(' ');
        return b.toString().trim();
    }

    private static void falla(String csv, String trozo) {
        try {
            Plan.leer(csv);
            fail("Debería fallar: " + csv);
        } catch (Plan.Error e) {
            assertTrue(e.getMessage(), e.getMessage().contains(trozo));
        }
    }

    @Test public void leeComasPuntosYComaYTabuladores() throws Exception {
        assertEquals("C60 A120 C60 A120", resumen(Plan.leer("fecha,repeticiones,correr,andar\n2027-01-05,2,1:00,2:00").get("2027-01-05")));
        assertEquals("C60 A90", resumen(Plan.leer("\uFEFFFecha;Rep;Correr;Andar\r\n05/01/2027;1;1;1,5\r\n;;;\r\n").get("2027-01-05")));
        assertEquals("C3900", resumen(Plan.leer("2027-1-5\t1\t1:05:00\t0").get("2027-01-05")));
    }

    @Test public void uneFilasDeLaMismaFecha() throws Exception {
        Map<String, List<Etapa>> p = Plan.leer("2027-03-16,1,20:00,1:00\n2027-01-05,1,1:00,\n2027-03-16,1,10:00,0:00");
        assertEquals("C1200 A60 C600", resumen(p.get("2027-03-16")));
        assertEquals("2027-01-05", p.keySet().iterator().next());
    }

    @Test public void explicaLosErrores() {
        falla("", "ninguna sesión");
        falla("2027-02-30,1,1:00,1:00", "no existe");
        falla("fecha,a,b,c\nmartes,1,1:00,1:00", "Fila 2");
        falla("2027-01-05,x,1:00,1:00", "repeticiones");
        falla("2027-01-05,1,1:75,1:00", "1:75");
        falla("2027-01-05,1,0,0", "a la vez");
        falla("2027-01-05,1", "faltan columnas");
    }

    @Test public void elPlanPublicadoEsValido() throws Exception {
        Path ruta = Paths.get("../plan/plan.csv");
        if (!Files.exists(ruta)) ruta = Paths.get("plan/plan.csv");
        Map<String, List<Etapa>> p = Plan.leer(new String(Files.readAllBytes(ruta), StandardCharsets.UTF_8));
        assertFalse(p.isEmpty());
    }

    @Test public void motorAvanzaPausaYSalta() throws Exception {
        Motor m = new Motor(Plan.leer("2027-01-05,2,1:00,2:00").get("2027-01-05"), 1000);
        assertEquals(0, m.indice(1000));
        assertEquals(1, m.indice(61_000));
        assertEquals(120_000, m.restante(61_000));
        m.pausar(71_000);
        assertEquals(110_000, m.restante(999_000));
        m.seguir(999_000);
        assertEquals(109_000, m.restante(1_000_000));
        m.saltar(1_000_000);
        assertEquals(2, m.indice(1_000_000));
        assertEquals(60_000, m.restante(1_000_000));
        m.pausar(1_000_000);
        m.saltar(1_500_000);
        assertEquals(3, m.indice(2_000_000));
        m.seguir(2_000_000);
        assertFalse(m.terminado(2_119_999));
        assertTrue(m.terminado(2_120_000));
        assertEquals(4, m.indice(9_000_000));
    }

    /** Corre en línea recta hacia el norte, una posición por segundo. */
    private static long recta(Recorrido r, double[] lat, long t, int seg, double v) {
        for (int i = 0; i < seg; i++) {
            t += 1000;
            lat[0] += v / 111_194.93;
            r.posicion(lat[0], 5, 6, v, t);
        }
        return t;
    }

    @Test public void recorridoMideDistanciaTiempoYRitmo() {
        Recorrido r = new Recorrido(Etapa.ANDAR, 0);
        double[] lat = {43};
        r.posicion(lat[0], 5, 6, 0, 0);
        long t = recta(r, lat, 0, 100, 1.5);
        assertEquals(667, r.ritmo(t), 15);
        r.tramo(Etapa.CORRER, t);
        t = recta(r, lat, t, 200, 2.5);
        assertEquals(400, r.ritmo(t), 10);
        r.pausar(t);
        assertEquals(650, r.metros(), 8);
        assertEquals(500, r.metrosCorriendo(), 8);
        assertEquals(300, r.segundos());
        assertEquals(200, r.segundosCorriendo());
        // Lo que se ande en la pausa no cuenta, ni une el trazado.
        t = recta(r, lat, t, 60, 1.5);
        assertEquals(0, r.ritmo(t));
        r.seguir(t);
        double antes = r.metros();
        int n = r.puntos().size();
        t = recta(r, lat, t, 40, 2.5);
        r.tramo(Etapa.CALMA, t);
        assertEquals(antes + 97, r.metros(), 8);
        assertEquals(340, r.segundos());
        assertTrue(r.puntos().get(n).corte);
        // El tiempo de los puntos no cuenta la pausa.
        assertEquals(339_000, r.muestras().get(r.muestras().size() - 1)[0], 2000);
        assertEquals(r.metros(), r.muestras().get(r.muestras().size() - 1)[1] / 10.0, 5);
        assertEquals(339, r.segundosConGps(), 3);
        assertFalse(r.puntos().get(n + 1).corte);
        List<Recorrido.Parcial> p = r.parciales();
        assertEquals(2, p.size()); // la calma acaba de empezar
        assertEquals(100_000, p.get(0).ms);
        assertEquals(150, p.get(0).metros, 8);
        assertEquals(Etapa.CORRER, p.get(1).tipo);
        assertEquals(240_000, p.get(1).ms); // sin contar la pausa
        r.tramo(Etapa.CALMA, t + 5000); // dos seguidos del mismo tipo van por separado
        r.contar(t + 8000);
        assertEquals(4, r.parciales().size());
        assertTrue(r.haySenal(t));
        assertFalse(r.haySenal(t + 20_000));
    }

    @Test public void recorridoIgnoraElRuidoDelGps() {
        Recorrido r = new Recorrido(Etapa.CORRER, 0);
        r.posicion(43, 5, 80, 2, 0); // demasiado imprecisa
        assertTrue(r.puntos().isEmpty());
        r.posicion(43, 5, 5, Double.NaN, 1000);
        r.posicion(43.00002, 5, 5, Double.NaN, 2000);  // 2 m: ruido
        r.posicion(43.01, 5, 5, Double.NaN, 31_000);   // salto de más de 1 km
        assertEquals(0, r.metros(), 0);
        r.posicion(43.0005, 5, 5, Double.NaN, 40_000);
        assertEquals(55.6, r.metros(), 0.5);
    }

    /** Una salida andando, con dos paradas y una carrera final, con el ruido típico del GPS en ciudad. */
    @Test public void velocidadEstableConGpsRuidoso() {
        java.util.Random azar = new java.util.Random(7);
        Recorrido r = new Recorrido(Etapa.ANDAR, 0);
        double real = 0, ex = 0, ey = 0;
        double[] metros = new double[721];
        for (int s = 1; s <= 720; s++) {
            double v = s > 690 ? 3 : (s > 150 && s <= 165) || (s > 400 && s <= 412) ? 0 : 1.35;
            real += v;
            ex = .97 * ex + 1.8 * azar.nextGaussian(); // el error de posición va derivando, unos 7 m
            ey = .97 * ey + 1.8 * azar.nextGaussian();
            r.posicion(43 + (real + ey) / 111_194.93, 5 + ex / 81_322, 12,
                    Math.abs(v + .25 * azar.nextGaussian()), s * 1000L);
            metros[s] = r.metros();
        }
        assertEquals(real, r.metros(), real * .05);
        for (int s = 30; s <= 690; s += 5) {
            if ((s > 150 && s < 190) || (s > 400 && s < 437)) continue; // ventanas con una parada
            assertEquals("segundo " + s, 1.35, (metros[s] - metros[s - 20]) / 20, .25);
        }
        assertEquals(0, metros[164] - metros[154], 1.5);
        assertEquals(3, (metros[719] - metros[699]) / 20, .3);
    }

    @Test public void unHuecoSinSenalSeUneEnLineaRecta() {
        Recorrido r = new Recorrido(Etapa.ANDAR, 0);
        double[] lat = {43};
        r.posicion(lat[0], 5, 6, 1.5, 0);
        long t = recta(r, lat, 0, 20, 1.5);
        lat[0] += 60 / 111_194.93; // 40 segundos en un túnel
        recta(r, lat, t + 40_000, 20, 1.5);
        assertEquals(30 + 60 + 30, r.metros(), 3);
    }

    @Test public void frases() throws Exception {
        List<Etapa> l = Plan.leer("2027-01-05,2,1:00,1:30").get("2027-01-05");
        assertEquals("Corre, un minuto. Serie 1 de 2.", Textos.anuncio(l, 0));
        assertEquals("Anda, un minuto y 30 segundos.", Textos.anuncio(l, 1));
        assertEquals("Corre, un minuto. Última serie.", Textos.anuncio(l, 2));
        assertEquals("3,4 kilómetros.", Textos.distancia(3390));
        assertEquals("850 metros.", Textos.distancia(852));
        assertEquals("una hora y 5 minutos", Textos.duracion(3900));
    }
}
