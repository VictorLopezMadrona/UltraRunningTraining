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

    @Test public void frases() throws Exception {
        List<Etapa> l = Plan.leer("2027-01-05,2,1:00,1:30").get("2027-01-05");
        assertEquals("Corre, un minuto. Serie 1 de 2.", Textos.anuncio(l, 0));
        assertEquals("Anda, un minuto y 30 segundos.", Textos.anuncio(l, 1));
        assertEquals("Corre, un minuto. Última serie.", Textos.anuncio(l, 2));
        assertEquals("una hora y 5 minutos", Textos.duracion(3900));
    }
}
