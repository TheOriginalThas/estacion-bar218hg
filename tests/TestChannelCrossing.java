import es.bar218hg.estacion.Archive;
import es.bar218hg.estacion.History;
import es.bar218hg.estacion.HistoryGuard;
import es.bar218hg.estacion.Protocol;
import es.bar218hg.estacion.StationState;
import java.io.File;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Tests sinteticos v3.4: cruce interior/exterior tras cambio de
 * pilas (captura de el usuario 13/12 19:12, exterior a 22 C por la tarde).
 * Causa: el byte 0 de la trama de historico (data_type) se ignoraba,
 * asi que tramas tardias del canal anterior entraban en el
 * acumulador del siguiente y se guardaban en su serie. Ademas los
 * duplicados contaban como tramas nuevas y podian dar la descarga
 * por completa dejando tramas en vuelo.
 */
public class TestChannelCrossing {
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

    static byte[] pressureFrame(int dataType, int startHour,
                               int sequence, float p) {
        byte[] b = new byte[19];
        b[0] = (byte) dataType;
        b[1] = (byte) startHour;
        int v = Math.round(p * 10);
        for (int k = 0; k < 8; k++) {
            b[2 + k * 2] = (byte) (v & 0xFF);
            b[3 + k * 2] = (byte) ((v >> 8) & 0xFF);
        }
        b[18] = (byte) sequence;
        return b;
    }

    public static void main(String[] args) throws Exception {
        // Escenario de la captura: descargando Exterior (canal 1,
        // data_type 16) llegan tramas tardias de Interior
        // (data_type 0, 22 C). No deben entrar.
        History.Assembler ext = new History.Assembler(
                Protocol.historyDataTypeTh(1), false);
        String kind = ext.onFrame(thFrame(0, 0, 1, 22.0f, 40));
        check("ignored".equals(kind) && ext.framesIgnored == 1
                && ext.countThHours() == 0,
                "trama tardia de interior no entra en exterior");
        kind = ext.onFrame(thFrame(16, 0, 1, 9.0f, 70));
        check("th".equals(kind) && ext.countThHours() == 5,
                "trama de exterior aceptada");
        // Y otra tardia de interior despues, sobre las mismas
        // posiciones: tampoco repinta.
        ext.onFrame(thFrame(0, 0, 1, 22.0f, 40));
        boolean allNine = true;
        for (int i = 0; i < History.HOURS; i++) {
            if (!Float.isNaN(ext.temp[i]) && ext.temp[i] != 9.0f) {
                allNine = false;
            }
        }
        check(allNine, "exterior se queda en 9 C, sin 22 de interior");

        // Simetrico: descargando Interior, tramas de Exterior fuera.
        History.Assembler in = new History.Assembler(
                Protocol.historyDataTypeTh(0), true);
        check("ignored".equals(in.onFrame(thFrame(16, 0, 1, 9.0f, 70)))
                && in.countThHours() == 0,
                "trama de exterior no entra en interior");
        check("th".equals(in.onFrame(thFrame(0, 0, 1, 22.0f, 40))),
                "trama de interior aceptada");

        // Presion: solo data_type 1 y solo en la descarga de interior.
        check("ignored".equals(ext.onFrame(
                pressureFrame(1, 0, 1, 950.0f))),
                "presion tardia no entra en canal 1");
        check("ignored".equals(in.onFrame(
                pressureFrame(0, 0, 1, 950.0f))),
                "presion con data_type erroneo descartada");
        check("pressure".equals(in.onFrame(
                pressureFrame(1, 0, 1, 950.0f))),
                "presion de interior aceptada");

        // Duplicados: no cuentan como tramas nuevas ni dan la
        // descarga por completa; el primer valor gana.
        History.Assembler dup = new History.Assembler(16, false);
        dup.onFrame(thFrame(16, 0, 7, 9.0f, 70));
        for (int i = 0; i < 40; i++) {
            dup.onFrame(thFrame(16, 0, 7, 22.0f, 40));
        }
        check(dup.uniqueThFrames() == 1 && dup.framesDuplicate == 40
                && !dup.thComplete(),
                "duplicados no completan la descarga");
        boolean stillNine = true;
        for (int i = 0; i < History.HOURS; i++) {
            if (!Float.isNaN(dup.temp[i]) && dup.temp[i] != 9.0f) {
                stillNine = false;
            }
        }
        check(stillNine, "primer valor gana frente a duplicados");

        // Regresion v3.4-v3.11: sequence_number se repite en toda
        // la rafaga y start_hour cambia. Con la identidad antigua
        // (sequence) solo entraba 1 de 34; con start_hour entran 34.
        History.Assembler burst = new History.Assembler(16, true);
        for (int j = 0; j < 34; j++) {
            int start = ((100 - 5 * j) % 168 + 168) % 168;
            check("th".equals(burst.onFrame(
                    thFrame(16, start, 100, 9.0f, 70))),
                    "rafaga real T/H trama " + (j + 1) + "/34");
        }
        check(burst.uniqueThFrames() == 34 && burst.thComplete()
                && burst.receivedThCount() == 168,
                "misma sequence, start distinto: 34/34 y 168 horas");
        check("duplicate".equals(burst.onFrame(
                thFrame(16, 100, 100, 22.0f, 40))),
                "duplicada de verdad: mismo start_hour");
        check("invalid".equals(burst.onFrame(
                thFrame(16, 95, 101, 22.0f, 40)))
                && burst.framesEpochMismatch == 1,
                "sequence distinta a mitad de rafaga no se mezcla");
        for (int j = 0; j < 21; j++) {
            int start = ((100 - 8 * j) % 168 + 168) % 168;
            burst.onFrame(pressureFrame(1, start, 100, 951.0f));
        }
        check(burst.uniquePressureFrames() == 21
                && burst.pressureComplete(null)
                && burst.receivedPressureCount() == 168,
                "presion real: misma sequence, 21 start, 168 horas");

        // Corte quirurgico tras cambio de pilas: detectable a las
        // 16:20, importable desde las 17:00; antes no, sin pausa.
        ZoneId mad = ZoneId.of("Europe/Paris");
        long detectMs = ZonedDateTime.of(2026, 12, 13, 16, 20, 0, 0,
                mad).toInstant().toEpochMilli();
        long cutoff = HistoryGuard.historyCutoffMinute(detectMs);
        long at1600 = ZonedDateTime.of(2026, 12, 13, 16, 0, 0, 0, mad)
                .toEpochSecond() / 60;
        long at1700 = at1600 + 60;
        check(!HistoryGuard.historyPositionAllowed(at1600, cutoff)
                && HistoryGuard.historyPositionAllowed(at1700, cutoff)
                && HistoryGuard.historyPositionAllowed(at1600, 0),
                "corte: antes del ajuste no, despues si, sin pausa");

        // El corte aplicado a una descarga no toca lo ya guardado y
        // deja entrar lo posterior (simulacion del filtrado).
        File dir = new File(args[0]);
        dir.mkdirs();
        Archive ar = new Archive(dir);
        long[] t = {at1600, at1700};
        int[] a = {90, 95};
        int[] b = {70, 70};
        ar.merge(1, new long[]{at1600}, new int[]{85},
                new int[]{71}, true, false);
        java.util.List<Long> keep = new java.util.ArrayList<Long>();
        for (long tt : t) {
            if (HistoryGuard.historyPositionAllowed(tt, cutoff)) {
                keep.add(tt);
            }
        }
        long[] kt = new long[keep.size()];
        int[] ka = new int[keep.size()];
        int[] kb = new int[keep.size()];
        for (int i = 0; i < keep.size(); i++) {
            kt[i] = keep.get(i); ka[i] = 95; kb[i] = 70;
        }
        ar.merge(1, kt, ka, kb, true, false);
        Archive.Series s = ar.load(1);
        check(s.n == 2 && s.a[0] == 85 && s.a[1] == 95,
                "archivo previo intacto y hora posterior importada");

        // Tramas en vivo: slot 0 interior, slot 1 canal 1, sin cruce.
        StationState st = new StationState();
        byte[] live = new byte[20];
        live[0] = (byte) 0x81;
        int tIn = 220, tOut = 90;
        live[1] = (byte) (tIn & 0xFF);
        live[2] = (byte) ((tIn >> 8) & 0xFF);
        live[3] = (byte) (tOut & 0xFF);
        live[4] = (byte) ((tOut >> 8) & 0xFF);
        for (int i = 2; i < 4; i++) {
            live[1 + i * 2] = (byte) 0xFF;
            live[2 + i * 2] = (byte) 0x7F;
        }
        live[9] = 40;
        live[10] = 70;
        live[11] = 127;
        live[12] = 127;
        st.onFrame(Protocol.TH_INDOOR_CH1_3, live);
        check(st.slots[0].temp == 22.0f && st.slots[1].temp == 9.0f,
                "en vivo: interior slot 0, exterior slot 1");

        System.out.println("TestChannelCrossing OK");
    }
}
