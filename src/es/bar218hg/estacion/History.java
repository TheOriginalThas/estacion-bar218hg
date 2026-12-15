package es.bar218hg.estacion;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;

/** Reensamblado del historico de 168 h segun la formula literal de la app
 *  original, y guardado en el almacenamiento privado de la app. */
public class History {

    public static final int HOURS = 168;

    /** Una descarga: series de 168 posiciones, indice 0 = hace 167 h, 167 = hora actual. */
    public static class Data {
        public int channel;              // 0 interior, 1..10 remoto; -1 = solo presion
        public long downloadedAt;
        public float[] temp;             // puede ser null si solo presion
        public float[] hum;
        public float[] pressure;         // puede ser null
        public int framesTh, framesPressure;
    }

    /**
     * Acumula tramas de respuesta a COMMAND (18 B T/H, 19 B presion)
     * SOLO del canal pedido (v3.4). El byte 0 de cada trama es el
     * data_type (interior 0, CH1..CH10 = 16..25, presion 1) y hasta
     * la v3.3 se ignoraba, como en la app original: una trama tardia
     * del canal anterior que llegara durante la descarga del
     * siguiente se guardaba en la serie equivocada (exterior con
     * valores de interior y viceversa). Ahora la trama cuyo
     * data_type no es el pedido se descarta y se cuenta y en cada
     * posicion gana el primer valor recibido.
     *
     * v3.12, regresion v3.4 corregida: sequence_number NO identifica
     * la trama. En la app original es el indice actual del anillo y
     * se repite en toda la rafaga; si cambia, la original reinicia
     * su buffer. Lo que cambia entre tramas es start_hour. La v3.4
     * marco como duplicadas todas las tramas con la misma
     * sequence_number, asi que solo entraba 1 de 34 por canal (la
     * ultima, 5 h) y 1 de 21 de presion (8 h): exactamente el
     * hueco comun y los 23 datos nuevos de el usuario. La identidad de
     * una trama es su start_hour dentro de la misma sequence.
     */
    public static class Assembler {
        public final float[] temp = filled();
        public final float[] hum = filled();
        public final float[] pressure = filled();
        public int framesTh = 0;
        public int framesPressure = 0;
        public int framesIgnored = 0;    // data_type de otro canal
        public int framesDuplicate = 0;  // start_hour ya recibido
        public int framesInvalid = 0;    // secuencia 0 o trama imposible
        public int framesEpochMismatch = 0; // sequence distinta en la rafaga
        public int thSequence = -1;      // sequence_number de la rafaga T/H
        public int pressureSequence = -1;
        // v3.11: cobertura real por posicion. Una posicion recibida
        // con centinela cuenta como recibida (la estacion contesto),
        // aunque no traiga temperatura/humedad/presion validas. Asi
        // una descarga parcial por distancia no se confunde con una
        // completa ni con un hueco real de la memoria.
        public final boolean[] receivedTh = new boolean[HOURS];
        public final boolean[] receivedPressure = new boolean[HOURS];
        public final int expectedThDataType;
        public final boolean acceptPressure;
        private final boolean[] seenThStart = new boolean[256];
        private final boolean[] seenPressureStart = new boolean[256];

        public Assembler(int expectedThDataType, boolean acceptPressure) {
            this.expectedThDataType = expectedThDataType;
            this.acceptPressure = acceptPressure;
        }

        public int uniqueThFrames() {
            int n = 0;
            for (boolean b : seenThStart) if (b) n++;
            return n;
        }

        public int uniquePressureFrames() {
            int n = 0;
            for (boolean b : seenPressureStart) if (b) n++;
            return n;
        }

        public boolean thComplete() {
            // Completo solo si han llegado las tramas esperadas Y
            // cubren las 168 posiciones. Contar tramas sin mirar la
            // cobertura daria por buena una descarga con huecos si
            // las secuencias se solaparan.
            return uniqueThFrames() >= expectedThFrames()
                    && receivedThCount() >= HOURS;
        }

        public boolean pressureComplete(String firmware) {
            return (uniquePressureFrames()
                        >= expectedPressureFrames(firmware)
                    || receivedPressureCount() >= HOURS)
                    && receivedPressureCount() >= HOURS;
        }

        /** Completo de verdad: T/H y, si se pidio, tambien presion. */
        public boolean complete(String firmware) {
            return thComplete()
                    && (!acceptPressure || pressureComplete(firmware));
        }

        public int receivedThCount() {
            int n = 0;
            for (boolean b : receivedTh) if (b) n++;
            return n;
        }

        public int receivedPressureCount() {
            int n = 0;
            for (boolean b : receivedPressure) if (b) n++;
            return n;
        }

        public int missingThFrames() {
            return Math.max(0, expectedThFrames() - uniqueThFrames());
        }

        public int missingPressureFrames(String firmware) {
            if (receivedPressureCount() >= HOURS) return 0;
            return Math.max(0, expectedPressureFrames(firmware)
                    - uniquePressureFrames());
        }

        /** Primera/ultima posicion recibida, o -1 si ninguna. */
        public int firstReceivedTh() { return firstTrue(receivedTh); }
        public int lastReceivedTh() { return lastTrue(receivedTh); }
        public int firstReceivedPressure() {
            return firstTrue(receivedPressure);
        }
        public int lastReceivedPressure() {
            return lastTrue(receivedPressure);
        }

        private static int firstTrue(boolean[] a) {
            for (int i = 0; i < a.length; i++) if (a[i]) return i;
            return -1;
        }

        private static int lastTrue(boolean[] a) {
            for (int i = a.length - 1; i >= 0; i--) if (a[i]) return i;
            return -1;
        }

        /** start_hour recibidos, para diagnostico exportable. */
        public String thSequencesText() {
            return "seq=" + thSequence + " start="
                    + sequencesText(seenThStart);
        }
        public String pressureSequencesText() {
            return "seq=" + pressureSequence + " start="
                    + sequencesText(seenPressureStart);
        }

        private static String sequencesText(boolean[] seen) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < seen.length; i++) {
                if (!seen[i]) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(i);
            }
            return sb.length() == 0 ? "-" : sb.toString();
        }

        private static float[] filled() {
            float[] a = new float[HOURS];
            for (int i = 0; i < HOURS; i++) a[i] = Float.NaN;
            return a;
        }

        /** Horas con temperatura o humedad ya recibidas (v3.3). */
        public int countThHours() {
            int n = 0;
            for (int i = 0; i < HOURS; i++) {
                if (!Float.isNaN(temp[i]) || !Float.isNaN(hum[i])) n++;
            }
            return n;
        }

        /** Horas con presión ya recibidas (v3.3). */
        public int countPressureHours() {
            int n = 0;
            for (int i = 0; i < HOURS; i++) {
                if (!Float.isNaN(pressure[i])) n++;
            }
            return n;
        }

        /**
         * Devuelve "th", "pressure", "duplicate", "ignored" o null si
         * la trama no es de historico. "ignored" = trama de historico
         * de OTRO canal (data_type distinto del pedido): no entra.
         */
        public String onFrame(byte[] b) {
            if (b == null || b.length == 0) return null;
            int dataType = b[0] & 0xFF;
            if (b.length == 18) {
                if (dataType != expectedThDataType) {
                    framesIgnored++;
                    return "ignored";
                }
                int r = onTh(b);
                return r == 1 ? "th" : r == 2 ? "duplicate" : "invalid";
            }
            if (b.length == 19) {
                if (!acceptPressure || dataType != 1) {
                    framesIgnored++;
                    return "ignored";
                }
                int r = onPressure(b);
                return r == 1 ? "pressure"
                        : r == 2 ? "duplicate" : "invalid";
            }
            return null;
        }

        private int index(int sequence, int startHour, int k) {
            int idx = ((sequence - startHour + HOURS) % HOURS) + k;
            if (idx < 0 || idx >= HOURS) return -1;
            return (HOURS - 1) - idx;
        }

        /** 1 = nueva, 2 = duplicada, 0 = invalida. */
        private int onTh(byte[] b) {
            int startHour = b[1] & 0xFF;
            int sequence = b[17] & 0xFF;
            if (sequence == 0) { framesInvalid++; return 0; }
            if (thSequence < 0) thSequence = sequence;
            else if (sequence != thSequence) {
                // Cambio de hora a mitad de rafaga: la original
                // reinicia el buffer. No mezclar dos anclajes.
                framesEpochMismatch++;
                return 0;
            }
            if (seenThStart[startHour]) {
                framesDuplicate++;
                return 2;
            }
            seenThStart[startHour] = true;
            framesTh++;
            for (int k = 0; k < 5; k++) {
                int pos = index(sequence, startHour, k);
                if (pos < 0) continue;
                receivedTh[pos] = true;
                float t = Protocol.decodeTemp(b, 2 + k * 3);
                float h = Protocol.decodeHum(b, 4 + k * 3);
                // Primer valor recibido gana: una trama tardia no
                // repinta posiciones ya rellenas.
                if (Float.isNaN(temp[pos])) temp[pos] = t;
                if (Float.isNaN(hum[pos])) hum[pos] = h;
            }
            return 1;
        }

        /** 1 = nueva, 2 = duplicada, 0 = invalida. */
        private int onPressure(byte[] b) {
            int startHour = b[1] & 0xFF;
            int sequence = b[18] & 0xFF;
            if (sequence == 0) { framesInvalid++; return 0; }
            if (pressureSequence < 0) pressureSequence = sequence;
            else if (sequence != pressureSequence) {
                framesEpochMismatch++;
                return 0;
            }
            if (seenPressureStart[startHour]) {
                framesDuplicate++;
                return 2;
            }
            seenPressureStart[startHour] = true;
            framesPressure++;
            for (int k = 0; k < 8; k++) {
                int pos = index(sequence, startHour, k);
                if (pos < 0) continue;
                receivedPressure[pos] = true;
                float p = Protocol.decodePressureLe(b, 2 + k * 2);
                if (Float.isNaN(pressure[pos])) pressure[pos] = p;
            }
            return 1;
        }
    }

    /** Tramas esperadas para 168 h. Presion: regla del firmware de la original. */
    public static int expectedThFrames() {
        return (HOURS + 4) / 5;
    }

    public static int expectedPressureFrames(String firmware) {
        int v = -1;
        try {
            if (firmware != null && firmware.length() >= 4) {
                v = Integer.parseInt(firmware.substring(2, 4));
            }
        } catch (Exception ignored) {
        }
        if (v >= 0 && v < 16) return (HOURS + 4) / 5;
        return (HOURS + 7) / 8;
    }

    // ---- Persistencia privada: un CSV por canal ----

    private static File fileFor(Context ctx, int channel) {
        return new File(ctx.getFilesDir(), "historico_canal" + channel + ".csv");
    }

    public static void save(Context ctx, Data d) {
        try {
            FileOutputStream fos = new FileOutputStream(fileFor(ctx, d.channel));
            OutputStreamWriter w = new OutputStreamWriter(fos, "UTF-8");
            w.write("# canal=" + d.channel + " descargado=" + d.downloadedAt
                    + " tramasTH=" + d.framesTh + " tramasPresion=" + d.framesPressure + "\n");
            w.write("pos,temp,hum,presion\n");
            for (int i = 0; i < HOURS; i++) {
                w.write(i + "," + fmt(d.temp, i) + "," + fmt(d.hum, i) + ","
                        + fmt(d.pressure, i) + "\n");
            }
            w.close();
        } catch (Exception ignored) {
        }
    }

    private static String fmt(float[] a, int i) {
        if (a == null || Float.isNaN(a[i])) return "";
        return Float.toString(a[i]);
    }

    public static Data load(Context ctx, int channel) {
        File f = fileFor(ctx, channel);
        if (!f.exists()) return null;
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), "UTF-8"));
            Data d = new Data();
            d.channel = channel;
            d.temp = Assembler.filled();
            d.hum = Assembler.filled();
            d.pressure = Assembler.filled();
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("#")) {
                    for (String part : line.split(" ")) {
                        if (part.startsWith("descargado=")) {
                            d.downloadedAt = Long.parseLong(part.substring(11));
                        }
                    }
                    continue;
                }
                if (line.startsWith("pos")) continue;
                String[] c = line.split(",", -1);
                if (c.length < 4) continue;
                int i = Integer.parseInt(c[0]);
                if (i < 0 || i >= HOURS) continue;
                d.temp[i] = parse(c[1]);
                d.hum[i] = parse(c[2]);
                d.pressure[i] = parse(c[3]);
            }
            r.close();
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    private static float parse(String s) {
        if (s == null || s.length() == 0) return Float.NaN;
        try {
            return Float.parseFloat(s);
        } catch (Exception e) {
            return Float.NaN;
        }
    }
}
