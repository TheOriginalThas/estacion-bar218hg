import es.bar218hg.estacion.Archive;
import es.bar218hg.estacion.ChartLogic;
import es.bar218hg.estacion.History;
import es.bar218hg.estacion.HistoryDownloadLogic;
import es.bar218hg.estacion.HistoryGuard;
import es.bar218hg.estacion.HistoryRequestLogic;
import es.bar218hg.estacion.HistoryUi;
import es.bar218hg.estacion.Protocol;
import java.io.File;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Reproduccion de una captura de ejemplo:
 * Interior, Exterior, Dormitorio y presion cortados a la vez,
 * hueco aproximado 06:00-17:00 y solo 23 datos nuevos. La forma
 * encaja con recibir solo la ultima trama de cada serie (T/H 5 h,
 * presion 8 h) y darla por buena al vencer el timeout.
 */
public class TestHistoryDownload {
    static void check(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    static byte[] thFrame(int dataType, int startHour, int sequence,
                          float temp, int hum) {
        byte[] b = new byte[18];
        b[0] = (byte) dataType;
        b[1] = (byte) startHour;
        int t = Math.round(temp * 10);
        for (int k = 0; k < 5; k++) {
            b[2 + k * 3] = (byte) (t & 0xFF);
            b[3 + k * 3] = (byte) ((t >> 8) & 0xFF);
            b[4 + k * 3] = (byte) hum;
        }
        b[17] = (byte) sequence;
        return b;
    }

    static byte[] pressureFrame(int startHour, int sequence, float p) {
        byte[] b = new byte[19];
        b[0] = 1;
        b[1] = (byte) startHour;
        int v = Math.round(p * 10);
        for (int k = 0; k < 8; k++) {
            b[2 + k * 2] = (byte) (v & 0xFF);
            b[3 + k * 2] = (byte) ((v >> 8) & 0xFF);
        }
        b[18] = (byte) sequence;
        return b;
    }

    // Rafaga real: sequence_number fijo (indice actual del anillo)
    // y start_hour decreciente. La v3.4 lo trato al reves y solo
    // acepto 1 de 34 tramas.
    static void feedAllTh(History.Assembler a, int dataType, float temp) {
        for (int j = 0; j < 34; j++) {
            int start = ((100 - 5 * j) % 168 + 168) % 168;
            a.onFrame(thFrame(dataType, start, 100, temp, 50));
        }
    }

    static void feedAllPressure(History.Assembler a) {
        for (int j = 0; j < 21; j++) {
            int start = ((100 - 8 * j) % 168 + 168) % 168;
            a.onFrame(pressureFrame(start, 100, 951.0f));
        }
    }

    static int segments(long[] t, float[] v, double start, double end) {
        ChartLogic.Columns r = ChartLogic.columnize(
                t, v, 0, t.length, start, end, 600);
        int seg = 0;
        for (int j = 0; j < r.filledCount; j++) {
            if (!ChartLogic.joinsPrevious(r, j)) seg++;
        }
        return seg;
    }

    public static void main(String[] args) throws Exception {
        ZoneId mad = ZoneId.of("Europe/Paris");
        long downloadMs = ZonedDateTime.of(2026, 12, 14, 20, 57, 0, 0,
                mad).toInstant().toEpochMilli();
        long[] allT = Archive.historyEpochMinutes(downloadMs, mad, 168);
        long at06 = ZonedDateTime.of(2026, 12, 14, 6, 0, 0, 0, mad)
                .toEpochSecond() / 60;
        long at17 = at06 + 11 * 60;
        long at20 = at06 + 14 * 60;
        check(allT[167] == at20, "ancla: posicion 167 = 14/12 20:00");

        // Solo la ultima trama T/H: recibidas 16:00-20:00, con la
        // de las 16:00 centinela => validas 17:00-20:00, como la
        // captura (14 muestras en el dia con la manana hasta 06:00).
        History.Assembler partial = new History.Assembler(0, true);
        byte[] latest = thFrame(0, 100, 100, 21.0f, 42);
        latest[14] = (byte) 0xFF; latest[15] = 0x7F; latest[16] = 127;
        check("th".equals(partial.onFrame(latest)), "ultima trama T/H entra");
        check(partial.receivedThCount() == 5 && partial.countThHours() == 4,
                "parcial T/H: 5 horas recibidas, 4 validas (17-20)");
        check(partial.firstReceivedTh() == 163
                        && allT[partial.firstReceivedTh()] == at17 - 60,
                "parcial T/H: rango recibido desde las 16:00");
        check(!partial.thComplete() && !partial.complete(null)
                        && partial.missingThFrames() == 33,
                "parcial T/H: NO completo, faltan 33 tramas");
        check(HistoryDownloadLogic.shouldRetry(false, 1, true)
                        && HistoryDownloadLogic.shouldRetry(false, 2, true)
                        && !HistoryDownloadLogic.shouldRetry(false, 3, true)
                        && !HistoryDownloadLogic.shouldRetry(true, 1, true)
                        && !HistoryDownloadLogic.shouldRetry(false, 1, false),
                "reintento: hasta 3 intentos si falta y hay conexion");
        check(!HistoryDownloadLogic.mayAutoDisconnect(true, false)
                        && !HistoryDownloadLogic.mayAutoDisconnect(false, true)
                        && HistoryDownloadLogic.mayAutoDisconnect(false, false),
                "incompleto o fallido: no desconectar por ahorro");

        // Solo la ultima trama de presion: 13:00-20:00 (8 h). Por
        // eso presion reanuda antes que T/H en la captura.
        partial.onFrame(pressureFrame(100, 100, 951.0f));
        check(partial.receivedPressureCount() == 8
                        && allT[partial.firstReceivedPressure()] == at17 - 4 * 60
                        && !partial.pressureComplete(null),
                "parcial presion: 8 horas recibidas desde las 13:00, incompleta");

        // Reintento conservando el acumulador: duplicada la ultima
        // y llegando las que faltaban, se completa sin perder nada.
        check("duplicate".equals(partial.onFrame(latest)),
                "reintento: la trama repetida es duplicada");
        feedAllTh(partial, 0, 20.0f);
        feedAllPressure(partial);
        check(partial.thComplete() && partial.pressureComplete(null)
                        && partial.complete(null)
                        && partial.receivedThCount() == 168
                        && partial.receivedPressureCount() == 168,
                "reintento: acumulador conservado y descarga completa");
        check(partial.temp[167] == 21.0f,
                "reintento: el primer valor recibido sigue ganando");

        // Semana/dia exactos de la captura en el grafico: manana
        // hasta 06:00 + tramo 17:00-20:00 = 14 muestras, 2 segmentos.
        long dayStart = ZonedDateTime.of(2026, 12, 13, 20, 30, 0, 0, mad)
                .toEpochSecond() / 60;
        long[] t = new long[14];
        float[] v = new float[14];
        int idx = 0;
        for (int h = 0; h < 10; h++) { t[idx] = dayStart + 30 + h * 60L; v[idx++] = 21; }
        for (int h = 0; h < 4; h++) { t[idx] = at17 + h * 60L; v[idx++] = 20; }
        check(t[9] == at06 && t[10] == at17 && t[13] == at20,
                "captura: 21:00-06:00 y 17:00-20:00, 14 muestras");
        check(segments(t, v, dayStart, dayStart + 1440) == 2,
                "captura: hueco real 06-17 se ve como hueco, 2 segmentos");

        // Archivo: manana guardada + parcial de la noche deja el
        // hueco; la descarga completa del reintento lo rellena,
        // respetando un conflicto y completando un centinela.
        File dir = new File(args[0]);
        dir.mkdirs();
        Archive ar = new Archive(dir);
        long[] morningT = new long[10];
        int[] morningA = new int[10];
        int[] morningB = new int[10];
        for (int i = 0; i < 10; i++) {
            morningT[i] = t[i]; morningA[i] = 210; morningB[i] = 42;
        }
        ar.merge(0, morningT, morningA, morningB, true, false);
        // Conflicto previo a las 10:00 y centinela a las 11:00.
        ar.merge(0, new long[]{at06 + 240}, new int[]{199},
                new int[]{40}, true, false);
        ar.merge(0, new long[]{at06 + 300},
                new int[]{Archive.NO_TEMP}, new int[]{Archive.NO_HUM},
                true, false);
        // Fusion completa simulada (posiciones 07:00-20:00 a 20,0).
        long[] fillT = new long[14];
        int[] fillA = new int[14];
        int[] fillB = new int[14];
        for (int i = 0; i < 14; i++) {
            fillT[i] = at06 + 60 + i * 60L; fillA[i] = 200; fillB[i] = 50;
        }
        Archive.MergeResult r = ar.mergeWithReport(0, fillT, fillA, fillB,
                true, false);
        check(r.conflicts == 1 && r.completed == 1 && r.addedWithData == 12,
                "relleno: 12 huecos, 1 conflicto respetado, 1 centinela completado");
        Archive.Series s = ar.load(0);
        boolean gapFilled = true;
        for (long hour = at06; hour <= at20; hour += 60) {
            boolean found = false;
            for (int i = 0; i < s.n; i++) {
                if (s.tMin[i] == hour && s.a[i] != Archive.NO_TEMP) found = true;
            }
            if (!found) gapFilled = false;
        }
        check(gapFilled, "tras el reintento no queda hueco 06-20");

        // Corte por reloj perdido: solo descarta lo anterior a la
        // hora siguiente; no explica un hueco 06-17 si el corte fue
        // el 13/12 por la tarde.
        long cutoff = HistoryGuard.historyCutoffMinute(
                ZonedDateTime.of(2026, 12, 13, 16, 20, 0, 0, mad)
                        .toInstant().toEpochMilli());
        check(HistoryGuard.historyPositionAllowed(at06, cutoff)
                        && HistoryGuard.historyPositionAllowed(at17, cutoff),
                "corte del 13/12 no bloquea el 14/12 06-17");

        // Dormitorio sin datos hasta la reparacion: centinelas
        // recibidos cuentan como recibidos, no como validos, y la
        // descarga puede estar completa aunque no haya temperatura.
        History.Assembler buh = new History.Assembler(
                Protocol.historyDataTypeTh(3), false);
        for (int j = 0; j < 34; j++) {
            int start = ((100 - 5 * j) % 168 + 168) % 168;
            byte[] f = thFrame(Protocol.historyDataTypeTh(3),
                    start, 100, 20.0f, 50);
            if (j > 0) {
                for (int k = 0; k < 5; k++) {
                    f[2 + k * 3] = (byte) 0xFF;
                    f[3 + k * 3] = 0x7F;
                    f[4 + k * 3] = 127;
                }
            }
            buh.onFrame(f);
        }
        check(buh.thComplete() && buh.receivedThCount() == 168
                        && buh.countThHours() == 5,
                "Dormitorio reparada: completa con centinelas antiguos");

        // Textos: incompleta nunca se disfraza de completa.
        check(HistoryUi.lastDownloadText("14/12 20:57", "Interior", 23,
                        "Interior").contains("INCOMPLETA"),
                "ultima descarga incompleta se dice incompleta");
        check(HistoryUi.incompleteText("Interior").contains("diagnóstico")
                        && HistoryUi.retryText("Interior", 2, 3, "x")
                                .contains("Reintentando"),
                "avisos de reintento/incompleta en espanol claro");

        // Peticion como la original y identidad real de trama.
        byte[] cmd = HistoryRequestLogic.command(16);
        check(cmd.length == 3 && (cmd[0] & 0xFF) == 0x81
                && cmd[1] == 16 && (cmd[2] & 0xFF) == 0xFF
                && HistoryRequestLogic.WAIT_AFTER_CCCD_MS == 2000
                && HistoryRequestLogic.PLAN.length == 6,
                "peticion original: aislar, CCCD, 2 s, [81 tipo FF]");
        check(HistoryRequestLogic.sameFrame(100, 100, 100, 100)
                && !HistoryRequestLogic.sameFrame(95, 100, 100, 100),
                "identidad trama: start_hour, no sequence repetida");

        // v4.3: recibido no es guardado.
        check(HistoryDownloadLogic.completeAndSaved(true, true)
                && !HistoryDownloadLogic.completeAndSaved(true, false)
                && !HistoryDownloadLogic.completeAndSaved(false, true),
                "v4.3: completa solo si llego y se guardo");
        check(HistoryDownloadLogic.queueComplete(false, false, false, true)
                && !HistoryDownloadLogic.queueComplete(false, false, true, true)
                && !HistoryDownloadLogic.queueComplete(false, true, false, true)
                && !HistoryDownloadLogic.queueComplete(true, false, false, true)
                && !HistoryDownloadLogic.queueComplete(false, false, false, false),
                "v4.3: cola completa solo sin fallos ni sin guardar");

        System.out.println("TestHistoryDownload OK");
    }
}
