import es.bar218hg.estacion.Archive;
import java.io.File;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Tests sintéticos v3.2: el archivo guarda solo un valor por hora,
 * el de la memoria de la estación. Las medidas instantáneas en vivo
 * se muestran en pantalla pero no se archivan: no existe vía de
 * guardado en vivo y una sesión en vivo (flush incluido) no añade
 * muestras. Lo ya guardado de versiones anteriores se conserva.
 */
public class TestHourlyOnly {
    static void check(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        dir.mkdirs();
        File[] kids = dir.listFiles();
        if (kids != null) for (File f : kids) deleteTree(f);
        Archive ar = new Archive(dir);
        long t0 = Instant.parse("2026-12-13T10:00:00Z").getEpochSecond() / 60;

        // No hay vía de guardado en vivo en el archivo.
        boolean hayAddLive = true;
        try {
            Archive.class.getMethod("addLive", int.class, long.class,
                    int.class, int.class);
        } catch (NoSuchMethodException e) {
            hayAddLive = false;
        }
        check(!hayAddLive, "sin guardado en vivo: Archive no ofrece addLive");

        // Una sesión en vivo no añade muestras: flush es no-op y el
        // archivo sigue vacío tras "mirar" datos instantáneos.
        ar.flush();
        check(ar.totalSamples() == 0 && ar.load(0).n == 0,
                "sesion en vivo: ninguna muestra archivada");

        // Descarga histórica de 7 días: como máximo una muestra por
        // hora y serie (168 posiciones horarias).
        ZoneId mad = ZoneId.of("Europe/Madrid");
        long dl = ZonedDateTime.of(2026, 12, 13, 17, 5, 0, 0, mad)
                .toInstant().toEpochMilli();
        long[] t = Archive.historyEpochMinutes(dl, mad, 168);
        int[] a = new int[168];
        int[] b = new int[168];
        for (int i = 0; i < 168; i++) { a[i] = 180 + i % 40; b[i] = 50; }
        Archive.MergeResult r = ar.mergeWithReport(0, t, a, b, true, false);
        Archive.Series s = ar.load(0);
        check(r.added == 168 && s.n == 168,
                "descarga 7 dias: 168 muestras, una por hora");
        boolean hourly = true;
        for (int i = 1; i < s.n; i++) {
            if (s.tMin[i] - s.tMin[i - 1] != 60) hourly = false;
            if (!s.hist[i]) hourly = false;
        }
        check(hourly, "todas horarias y marcadas historico, sin minutos sueltos");

        // Redescargar lo mismo no añade ni duplica.
        r = ar.mergeWithReport(0, t, a, b, true, false);
        check(r.added == 0 && ar.load(0).n == 168,
                "redescarga identica: nada nuevo");

        // Conflicto: valor histórico distinto en una hora ya guardada
        // se descarta y manda el archivo; hueco nuevo se rellena.
        int guardado = ar.load(0).a[100];
        r = ar.mergeWithReport(0, new long[]{t[100], t[167] + 60},
                new int[]{999, 210}, new int[]{99, 45}, true, false);
        check(r.conflicts == 1 && r.added == 1,
                "conflicto descartado y hueco rellenado");
        check(ar.load(0).a[100] == guardado,
                "conflicto: se respeta el valor que estaba");
        check(ar.load(0).n == 169
                        && ar.load(0).tMin[168] - ar.load(0).tMin[167] == 60,
                "hueco siguiente rellenado a la hora exacta");

        // Lo heredado por minuto de versiones anteriores no se borra
        // al actualizar, y el histórico nuevo convive sin pisarlo.
        Archive ar2 = new Archive(new File(args[0] + "-heredado"));
        new File(args[0] + "-heredado").mkdirs();
        ar2.merge(1, new long[]{t0, t0 + 1, t0 + 2},
                new int[]{200, 201, 202}, new int[]{40, 41, 42},
                false, false); // archivo heredado en_vivo
        r = ar2.mergeWithReport(1, new long[]{t0 + 60},
                new int[]{205}, new int[]{45}, true, false);
        check(r.added == 1 && ar2.load(1).n == 4
                        && ar2.load(1).a[1] == 201,
                "heredado por minuto conservado; entra solo el horario");

        System.out.println("TestHourlyOnly: todos los tests en verde");
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
