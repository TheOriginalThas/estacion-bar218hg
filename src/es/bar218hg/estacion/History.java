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
        // v4.7 (A5): informe de parseo estricto del CSV v1. Con
        // problemas/conflictos el original NO se borra al migrar.
        public int parseProblems = 0;
        public int duplicateConflicts = 0;
        public int rowsSeen = 0;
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
     * hueco comun y los 23 datos nuevos del usuario. La identidad de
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
        // v4.6: ancla temporal por parte (T/H y presion) y por
        // epoca recibida: instante de la primera trama valida de
        // esa sequence. Cruzar la hora no desplaza -1 h las
        // muestras ni las da por completas con la ancla de la cola.
        public long thAnchorMs = 0;
        public long pressureAnchorMs = 0;
        // v4.7 (B4): instante de ESCRITURA del comando que pidio
        // esta rafaga. Si la hora cruza entre escribir y la
        // primera trama, anclar a la trama desplazaba +1 h todas
        // las muestras; el ancla es la escritura.
        public long thCommandAnchorMs = 0;
        public long pressureCommandAnchorMs = 0;

        public void setCommandAnchor(int dataType, long atMs) {
            if (atMs <= 0) return;
            if (dataType == 1) pressureCommandAnchorMs = atMs;
            else thCommandAnchorMs = atMs;
        }

        private long thAnchorFor(long nowMs) {
            return thCommandAnchorMs > 0
                    ? thCommandAnchorMs : nowMs;
        }

        private long pressureAnchorFor(long nowMs) {
            return pressureCommandAnchorMs > 0
                    ? pressureCommandAnchorMs : nowMs;
        }
        public int framesRestarted = 0; // epoca nueva tras cruzar hora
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
            return onFrame(b, System.currentTimeMillis());
        }

        public String onFrame(byte[] b, long nowMs) {
            if (b == null || b.length == 0) return null;
            int dataType = b[0] & 0xFF;
            if (b.length == 18) {
                if (dataType != expectedThDataType) {
                    framesIgnored++;
                    return "ignored";
                }
                int r = onTh(b, nowMs);
                return r == 1 ? "th" : r == 2 ? "duplicate" : "invalid";
            }
            if (b.length == 19) {
                if (!acceptPressure || dataType != 1) {
                    framesIgnored++;
                    return "ignored";
                }
                int r = onPressure(b, nowMs);
                return r == 1 ? "pressure"
                        : r == 2 ? "duplicate" : "invalid";
            }
            return null;
        }

        private static boolean crossedHour(long anchorMs, long nowMs) {
            return anchorMs > 0
                    && nowMs / 3600000L > anchorMs / 3600000L;
        }

        private void resetTh(int sequence, long nowMs) {
            java.util.Arrays.fill(temp, Float.NaN);
            java.util.Arrays.fill(hum, Float.NaN);
            java.util.Arrays.fill(receivedTh, false);
            java.util.Arrays.fill(seenThStart, false);
            framesTh = 0;
            thSequence = sequence;
            thAnchorMs = nowMs; // epoca nueva: ventana de ahora
            framesRestarted++;
        }

        private void resetPressure(int sequence, long nowMs) {
            java.util.Arrays.fill(pressure, Float.NaN);
            java.util.Arrays.fill(receivedPressure, false);
            java.util.Arrays.fill(seenPressureStart, false);
            framesPressure = 0;
            pressureSequence = sequence;
            pressureAnchorMs = nowMs; // epoca nueva
            framesRestarted++;
        }

        private int index(int sequence, int startHour, int k) {
            int idx = ((sequence - startHour + HOURS) % HOURS) + k;
            if (idx < 0 || idx >= HOURS) return -1;
            return (HOURS - 1) - idx;
        }

        /** 1 = nueva, 2 = duplicada, 0 = invalida. */
        private int onTh(byte[] b, long nowMs) {
            int startHour = b[1] & 0xFF;
            int sequence = b[17] & 0xFF;
            if (sequence == 0) { framesInvalid++; return 0; }
            if (thSequence < 0) {
                thSequence = sequence;
                thAnchorMs = thAnchorFor(nowMs);
            } else if (sequence != thSequence) {
                if (framesTh == 0) {
                    thSequence = sequence;
                    thAnchorMs = thAnchorFor(nowMs);
                    java.util.Arrays.fill(seenThStart, false);
                } else if (crossedHour(thAnchorMs, nowMs)) {
                    // v4.6: epoca nueva tras cruzar la hora: el
                    // acumulador anterior es de otra ventana; se
                    // reinicia esta parte en vez de envenenar los
                    // reintentos o mezclar horas desplazadas.
                    resetTh(sequence, nowMs);
                } else {
                    framesEpochMismatch++;
                    return 0;
                }
            }
            if (seenThStart[startHour]) {
                framesDuplicate++;
                return 2;
            }
            boolean anyValid = false;
            for (int k = 0; k < 5; k++) {
                if (index(sequence, startHour, k) >= 0) anyValid = true;
            }
            if (!anyValid) { framesInvalid++; return 0; }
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
        private int onPressure(byte[] b, long nowMs) {
            int startHour = b[1] & 0xFF;
            int sequence = b[18] & 0xFF;
            if (sequence == 0) { framesInvalid++; return 0; }
            if (pressureSequence < 0) {
                pressureSequence = sequence;
                pressureAnchorMs = pressureAnchorFor(nowMs);
            } else if (sequence != pressureSequence) {
                if (framesPressure == 0) {
                    pressureSequence = sequence;
                    pressureAnchorMs = pressureAnchorFor(nowMs);
                    java.util.Arrays.fill(seenPressureStart, false);
                } else if (crossedHour(pressureAnchorMs, nowMs)) {
                    resetPressure(sequence, nowMs);
                } else {
                    framesEpochMismatch++;
                    return 0;
                }
            }
            if (seenPressureStart[startHour]) {
                framesDuplicate++;
                return 2;
            }
            boolean anyValidP = false;
            for (int k = 0; k < 8; k++) {
                if (index(sequence, startHour, k) >= 0) anyValidP = true;
            }
            if (!anyValidP) { framesInvalid++; return 0; }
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
            File tmp = new File(ctx.getFilesDir(),
                    "historico_canal" + d.channel + ".csv.tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            OutputStreamWriter w = new OutputStreamWriter(fos, "UTF-8");
            w.write("# canal=" + d.channel + " descargado=" + d.downloadedAt
                    + " tramasTH=" + d.framesTh + " tramasPresion=" + d.framesPressure + "\n");
            w.write("pos,temp,hum,presion\n");
            for (int i = 0; i < HOURS; i++) {
                w.write(i + "," + fmt(d.temp, i) + "," + fmt(d.hum, i) + ","
                        + fmt(d.pressure, i) + "\n");
            }
            w.flush();
            fos.getFD().sync();
            w.close();
            // Si no renombra, el temporal se conserva (v4.6).
            tmp.renameTo(fileFor(ctx, d.channel));
        } catch (Exception ignored) {
        }
    }

    private static String fmt(float[] a, int i) {
        if (a == null || Float.isNaN(a[i])) return "";
        return Float.toString(a[i]);
    }

    public static Data load(Context ctx, int channel) {
        return loadFile(fileFor(ctx, channel), channel);
    }

    /**
     * Lee el CSV v1 contando lo no parseable (v4.7): antes una
     * linea corrupta se saltaba en silencio y la migracion borraba
     * el original perdiendo esa parte para siempre.
     */
    // B4: el CSV v1 legitimo son 168 filas cortas. Todo lo
    // demas (fichero enorme, lineas sin fin, valores imposibles
    // o fecha absurda) cuenta como problema de parseo y el
    // original se conserva sin borrar al migrar.
    private static final long MAX_CSV_BYTES = 256L * 1024;
    private static final int MAX_CSV_LINES = 1000;
    private static final int MAX_CSV_LINE_CHARS = 256;

    public static Data loadFile(File f, int channel) {
        if (f == null || !f.exists()) return null;
        try {
            Data d = new Data();
            d.channel = channel;
            d.temp = Assembler.filled();
            d.hum = Assembler.filled();
            d.pressure = Assembler.filled();
            if (f.length() > MAX_CSV_BYTES) {
                d.parseProblems++;
                return d;
            }
            boolean[] seenPos = new boolean[HOURS];
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String line;
                int lines = 0;
                while ((line = readBoundedLine(r, d)) != null) {
                    if (++lines > MAX_CSV_LINES) {
                        d.parseProblems++;
                        break;
                    }
                    String t = line.trim();
                    if (t.length() == 0) continue;
                    if (t.startsWith("#")) {
                        for (String part : t.split(" ")) {
                            if (part.startsWith("descargado=")) {
                                try {
                                    long when = Long.parseLong(
                                            part.substring(11));
                                    // Fecha plausible: ni 1970 ni
                                    // un futuro que desborde al
                                    // convertir a minutos epoch.
                                    long now = System
                                            .currentTimeMillis();
                                    if (when < 946684800000L
                                            || when > now
                                                    + 7L * 86400000L) {
                                        d.parseProblems++;
                                    } else if (d.downloadedAt != 0
                                            && d.downloadedAt != when) {
                                        d.parseProblems++;
                                    } else {
                                        d.downloadedAt = when;
                                    }
                                } catch (Exception bad) {
                                    d.parseProblems++;
                                }
                            }
                        }
                        continue;
                    }
                    if (t.startsWith("pos")) continue;
                    d.rowsSeen++;
                    String[] c = t.split(",", -1);
                    if (c.length != 4) { d.parseProblems++; continue; }
                    int i;
                    try {
                        i = Integer.parseInt(c[0].trim());
                    } catch (Exception bad) {
                        d.parseProblems++;
                        continue;
                    }
                    if (i < 0 || i >= HOURS) {
                        d.parseProblems++;
                        continue;
                    }
                    float tv = parseStrict(c[1], d, -60, 70);
                    float hv = parseStrict(c[2], d, 0, 100);
                    float pv = parseStrict(c[3], d, 300, 1200);
                    if (seenPos[i]) {
                        if (!sameFloat(d.temp[i], tv)
                                || !sameFloat(d.hum[i], hv)
                                || !sameFloat(d.pressure[i], pv)) {
                            d.duplicateConflicts++;
                        }
                        continue; // primera gana, conflicto contado
                    }
                    seenPos[i] = true;
                    d.temp[i] = tv;
                    d.hum[i] = hv;
                    d.pressure[i] = pv;
                }
            } finally {
                r.close();
            }
            if (d.downloadedAt <= 0) d.parseProblems++;
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    /** Linea con tope: el resto de una linea gigante se
     *  descarta contando problema, sin cargarla en memoria. */
    private static String readBoundedLine(BufferedReader r, Data d)
            throws java.io.IOException {
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        boolean over = false;
        int ch;
        while ((ch = r.read()) != -1) {
            any = true;
            if (ch == '\n') break;
            if (ch == '\r') continue;
            if (sb.length() < MAX_CSV_LINE_CHARS) {
                sb.append((char) ch);
            } else if (!over) {
                over = true;
                d.parseProblems++;
            }
        }
        return any ? sb.toString() : null;
    }

    private static boolean sameFloat(float x, float y) {
        return (Float.isNaN(x) && Float.isNaN(y)) || x == y;
    }

    private static float parseStrict(String s, Data d,
                                     float min, float max) {
        if (s == null || s.trim().length() == 0) return Float.NaN;
        try {
            float v = Float.parseFloat(s.trim());
            // B4: "Infinity"/"NaN"/1e30 no son medidas.
            if (!Float.isFinite(v) || v < min || v > max) {
                d.parseProblems++;
                return Float.NaN;
            }
            return v;
        } catch (Exception e) {
            d.parseProblems++;
            return Float.NaN;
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
