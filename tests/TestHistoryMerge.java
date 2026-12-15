import es.bar218hg.estacion.Archive;
import es.bar218hg.estacion.HistoryGuard;
import java.io.File;
import java.time.Instant;
import java.util.Calendar;
import java.util.TimeZone;

/**
 * Tests sintéticos v3.1: regla de el usuario para el histórico tras un
 * cambio de pilas. Sin pausa de 8 días: el histórico se importa
 * siempre, pero al guardar cada valor se comprueba si ya hay otro
 * diferente en ese minuto; si lo hay, se respeta el que está.
 */
public class TestHistoryMerge {
    static void check(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    /** {a, b} de la muestra en ese minuto, o null si no existe. */
    static int[] at(Archive ar, int series, long tMin) {
        Archive.Series s = ar.load(series);
        for (int i = 0; i < s.n; i++) {
            if (s.tMin[i] == tMin) return new int[]{s.a[i], s.b[i]};
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        dir.mkdirs();
        File[] kids = dir.listFiles();
        if (kids != null) for (File f : kids) deleteTree(f);
        Archive ar = new Archive(dir);
        long t0 = Instant.parse("2026-12-13T10:00:00Z").getEpochSecond() / 60;

        // Archivo previo: valor ya guardado en t0 (p. ej. historico
        // de una descarga anterior o heredado), centinela en t0+60,
        // hueco en t0+120 y t0-60.
        ar.merge(0, new long[]{t0}, new int[]{210}, new int[]{45},
                true, false);
        ar.merge(0, new long[]{t0 + 60},
                new int[]{Archive.NO_TEMP}, new int[]{Archive.NO_HUM},
                true, false);

        // Descarga de histórico (p. ej. mal fechada tras pilas nuevas):
        //  t0-60 hueco          -> se rellena
        //  t0    valor distinto -> se respeta el guardado, conflicto
        //  t0+60 centinela      -> se completa con el histórico
        //  t0+120 hueco         -> se rellena
        Archive.MergeResult r = ar.mergeWithReport(0,
                new long[]{t0 - 60, t0, t0 + 60, t0 + 120},
                new int[]{200, 999, 205, 206},
                new int[]{40, 99, 50, 51}, true, false);
        check(r.added == 2, "huecos rellenados con histórico: 2 nuevas");
        check(r.conflicts == 1,
                "valor guardado diferente: 1 conflicto descartado");
        check(r.completed == 1, "centinela guardado completado: 1");
        check(at(ar, 0, t0 - 60)[0] == 200, "hueco t0-60 con histórico");
        check(at(ar, 0, t0)[0] == 210 && at(ar, 0, t0)[1] == 45,
                "conflicto: se respeta el valor que estaba");
        check(at(ar, 0, t0 + 60)[0] == 205 && at(ar, 0, t0 + 60)[1] == 50,
                "centinela completado con el valor histórico");
        check(at(ar, 0, t0 + 120)[0] == 206, "hueco t0+120 con histórico");

        // Mismo valor: no es conflicto ni duplica.
        r = ar.mergeWithReport(0, new long[]{t0},
                new int[]{210}, new int[]{45}, true, false);
        check(r.added == 0 && r.conflicts == 0,
                "mismo valor: ni nueva ni conflicto");

        // Centinela histórico frente a valor guardado: se respeta el
        // guardado y no cuenta como conflicto (es "sin dato").
        r = ar.mergeWithReport(0, new long[]{t0},
                new int[]{Archive.NO_TEMP}, new int[]{Archive.NO_HUM},
                true, false);
        check(r.conflicts == 0 && at(ar, 0, t0)[0] == 210,
                "centinela histórico no pisa el valor guardado");

        // Solo un campo distinto también es conflicto y manda el archivo.
        r = ar.mergeWithReport(0, new long[]{t0},
                new int[]{210}, new int[]{46}, true, false);
        check(r.conflicts == 1 && at(ar, 0, t0)[1] == 45,
                "humedad distinta: conflicto, se respeta la guardada");

        // Presión: el centinela de corregida (65535) del histórico no
        // pisa los bits guardados ni cuenta como conflicto; una
        // presión distinta sí es conflicto.
        ar.merge(Archive.SERIES_PRESSURE, new long[]{t0},
                new int[]{9500}, new int[]{10206}, true, false);
        r = ar.mergeWithReport(Archive.SERIES_PRESSURE, new long[]{t0},
                new int[]{9500}, new int[]{65535}, true, false);
        check(r.conflicts == 0
                        && at(ar, Archive.SERIES_PRESSURE, t0)[1] == 10206,
                "presión: corregida guardada intacta ante centinela");
        r = ar.mergeWithReport(Archive.SERIES_PRESSURE, new long[]{t0},
                new int[]{9000}, new int[]{65535}, true, false);
        check(r.conflicts == 1
                        && at(ar, Archive.SERIES_PRESSURE, t0)[0] == 9500,
                "presión distinta: conflicto, se respeta la guardada");

        // Sin pausa de 8 días: aunque la hora de la estación difiera
        // más de 2 horas (cambio de pilas), el histórico se importa
        // igual y rellena huecos; solo choca donde ya hay otro valor.
        TimeZone mad = TimeZone.getTimeZone("Europe/Paris");
        Calendar cal = Calendar.getInstance(mad);
        cal.clear();
        cal.set(2026, Calendar.DECEMBER, 13, 16, 54, 0);
        long now = cal.getTimeInMillis();
        byte[] frame = new byte[20];
        frame[1] = 26; frame[2] = 12; frame[3] = 13;
        frame[4] = 8; frame[5] = 0; frame[6] = 0; // estación 8 h atrás
        check(HistoryGuard.clockLost(frame, now, mad),
                "desfase >2 h detectado (solo diagnóstico)");
        r = ar.mergeWithReport(0, new long[]{t0 + 180, t0},
                new int[]{190, 150}, new int[]{60, 60}, true, false);
        check(r.added == 1 && at(ar, 0, t0 + 180)[0] == 190,
                "tras desfase >2 h el histórico se importa y rellena");
        check(r.conflicts == 1 && at(ar, 0, t0)[0] == 210,
                "tras desfase >2 h el archivo sigue mandando");

        System.out.println("TestHistoryMerge: todos los tests en verde");
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
