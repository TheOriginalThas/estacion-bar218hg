package es.bar218hg.estacion;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Archivo local permanente de muestras, en el almacenamiento privado,
 * SEPARADO POR ESTACION (v2.3): estaciones/<clave>/serie_<n>.bin, donde
 * la clave deriva de la huella con sal de la MAC (nunca la MAC en claro)
 * o es "sin_identificar" para lo guardado antes de conocer la estacion.
 * Conectar otra estacion distinta crea su propio archivo: nunca se
 * mezclan series de dos estaciones en el mismo canal.
 *
 * Formato binario compacto, un fichero por serie:
 *   n = 0..11  temperatura/humedad (0 interior, 1..11 canales)
 *   n = 12     presion
 * Cabecera de 8 bytes: "BAR2", version, serie, flags, reservado.
 * Desde la v3.3 el bit 0 de flags guarda si la primera muestra es
 * de historico (antes se perdia al releer); los ficheros viejos lo
 * llevan a 0 y se leen igual que antes.
 * Version 2 (v2.3): primera muestra int32 epochMin UTC, int16 A,
 * uint16 B y 1 byte CRC8; resto uvarint(deltaMin*2 + esHistorico),
 * varint zigzag(deltaA), varint zigzag(deltaB) y 1 byte CRC8 encadenado
 * (cada CRC cubre el CRC anterior y los bytes del registro). Muestra
 * tipica: 4 bytes. La version 1 (sin CRC) se sigue leyendo y se
 * reescribe como v2 en la primera escritura.
 * A/B en series T/H: temperatura en decimas de grado (32767 = sin dato)
 * y humedad % (255 = sin dato). En presion: presion en decimas de hPa
 * (32767 = sin dato) y bits crudos u16 de la presion corregida.
 *
 * Garantias de escritura (v2.3): cada volcado hace fsync antes de dar
 * la muestra por guardada; las reescrituras completas van a fichero
 * temporal + fsync + renombrado atomico + fsync del directorio. Al
 * abrir cada serie se verifica la integridad: registro truncado, CRC
 * incorrecto o valor imposible => se descarta la cola desde ahi, se
 * repara el fichero con el prefijo valido y queda constancia en
 * integrityReport() para el diagnostico. Una cabecera invalida no se
 * borra: el fichero se aparta como .corrupto-<instante> y se informa.
 *
 * Las marcas son minutos epoch UTC. La hora local solo se usa al
 * mostrar. Sin conexion no hay muestras: el hueco queda como hueco.
 *
 * v3.2: el archivo se alimenta solo del historico de la estacion,
 * un valor por hora, el guardado en su memoria. Las medidas
 * instantaneas en vivo se muestran en pantalla pero no se archivan
 * (no hay via de guardado en vivo). Lo ya guardado por versiones
 * anteriores, incluidas muestras en vivo por minuto, se conserva
 * tal cual: actualizar no borra nada.
 */
public class Archive {

    public static final int SERIES_PRESSURE = 12;
    public static final int NO_TEMP = 32767;
    public static final int NO_HUM = 255;
    public static final int NO_PRESSURE = 32767;
    public static final String UNKNOWN_STATION = "sin_identificar";
    private static final int FORMAT_V2 = 2;
    // Limites de copia, identicos al exportar y al importar (v4.1):
    // la app nunca debe generar un ZIP que ella misma rechace.
    private static final long MAX_BACKUP_BYTES = 64L * 1024 * 1024;
    private static final long MAX_BACKUP_ENTRY_BYTES = 16L * 1024 * 1024;
    private static final long MAX_BACKUP_MANIFEST_BYTES = 64L * 1024;
    private static final int MAX_BACKUP_STATIONS = 32;
    // Manifiesto + 32 estaciones x 13 series.
    private static final int MAX_BACKUP_ENTRIES =
            1 + MAX_BACKUP_STATIONS * (SERIES_PRESSURE + 1);
    private static final int MAX_BACKUP_SAMPLES = 2000000;
    // Respaldos previos que se conservan tras sustituir (v4.1): el
    // mas reciente y uno mas, nunca una pila sin limite.
    private static final int MAX_ASIDES_KEPT = 2;

    public static class Series {
        public long[] tMin = new long[0];
        public int[] a = new int[0];
        public int[] b = new int[0];
        public boolean[] hist = new boolean[0];
        public int n = 0;
        int lastCrc = 0;
        int formatVersion = FORMAT_V2;

        void ensure(int cap) {
            if (tMin.length >= cap) return;
            int c = Math.max(cap, Math.max(16, tMin.length * 2));
            tMin = Arrays.copyOf(tMin, c);
            a = Arrays.copyOf(a, c);
            b = Arrays.copyOf(b, c);
            hist = Arrays.copyOf(hist, c);
        }
    }

    /** Resultado de decodificar: serie valida + bytes descartados. */
    static class Decoded {
        Series series = new Series();
        int discardedBytes = 0;
        boolean headerOk = false;
        String problem = null;
    }

    private final File dir;
    private String currentStation = UNKNOWN_STATION;
    private final Map<String, Series> cache = new HashMap<String, Series>();
    private final List<String> integrity = new ArrayList<String>();
    private String lastWriteError = null;
    // Respaldo previo pendiente de ofrecer/restaurar cuando una
    // sustitucion no pudo verificarse (v4.1). Null si no hay nada
    // pendiente: un respaldo antiguo a secas no resucita datos.
    private String pendingAside = null;

    public Archive(File dir) {
        this.dir = dir;
        recoverInterruptedRestore();
    }

    // ---------------- Estaciones ----------------

    public static String sanitizeStation(String key) {
        if (key == null || key.length() == 0) return UNKNOWN_STATION;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < key.length() && sb.length() < 32; i++) {
            char c = key.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? UNKNOWN_STATION : sb.toString();
    }

    /** Clave de archivo a partir de la huella con sal de la MAC. */
    public static String stationKeyFromHash(String hash) {
        if (hash == null || hash.length() < 16) return UNKNOWN_STATION;
        return "est_" + hash.substring(0, 16).toLowerCase(java.util.Locale.ROOT);
    }

    public synchronized void setCurrentStation(String key) {
        flush();
        currentStation = sanitizeStation(key);
    }

    public synchronized String currentStation() {
        return currentStation;
    }

    private File stationsDir() {
        return new File(dir, "estaciones");
    }

    private File stationDir(String station) {
        return new File(stationsDir(), sanitizeStation(station));
    }

    private File fileFor(String station, int series) {
        return new File(stationDir(station), "serie_" + series + ".bin");
    }

    /** Estaciones con archivo en disco, mas la actual. */
    public synchronized List<String> stations() {
        List<String> out = new ArrayList<String>();
        File sd = stationsDir();
        File[] kids = sd.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory()) out.add(k.getName());
            }
        }
        if (!out.contains(currentStation)) out.add(currentStation);
        Collections.sort(out);
        return out;
    }

    /**
     * Migra los serie_<n>.bin de la raiz (v<=2.2, sin separar por
     * estacion) a la estacion indicada (la conocida al actualizar) o a
     * "sin_identificar" si no se conoce ninguna. No pierde datos: si el
     * destino ya existe, fusiona en vez de sobrescribir.
     * Devuelve cuantas series se migraron.
     */
    public synchronized int migrateLegacy(String targetStation) {
        String target = sanitizeStation(targetStation);
        int moved = 0;
        for (int s = 0; s <= SERIES_PRESSURE; s++) {
            File legacy = new File(dir, "serie_" + s + ".bin");
            if (!legacy.exists()) continue;
            try {
                Decoded d = decode(readAll(legacy), s);
                if (!d.headerOk || d.discardedBytes > 0) {
                    // v4.3: un original antiguo que no decodifica
                    // limpio NO se borra: puede ser la unica copia.
                    integrity.add("Migracion de serie_" + s + ".bin no "
                            + "verificada (" + d.problem + "); fichero "
                            + "original conservado sin borrar");
                    continue;
                }
                if (d.series.n > 0) {
                    MergeResult r = mergeSeriesWithReport(
                            target, s, d.series, false);
                    if (!r.written) {
                        integrity.add("Migracion de serie_" + s
                                + ".bin no guardada; fichero original "
                                + "conservado sin borrar");
                        continue;
                    }
                }
                File dest = fileFor(target, s);
                if (!dest.exists()) {
                    dest.getParentFile().mkdirs();
                    writeAtomic(dest, encode(s, d.series));
                }
                // Solo se borra el original tras verificar el nuevo
                // en disco, limpio y con todas las muestras.
                Decoded check = decode(readAll(dest), s);
                if (!check.headerOk || check.discardedBytes > 0
                        || check.series.n < d.series.n) {
                    integrity.add("Migracion de serie_" + s + ".bin no "
                            + "verificada en destino; fichero original "
                            + "conservado sin borrar");
                    continue;
                }
                if (!legacy.delete()) {
                    integrity.add("Migracion de serie_" + s + ".bin "
                            + "verificada, pero no se pudo borrar el "
                            + "original; se conserva");
                    continue;
                }
                new File(dir, "serie_" + s + ".bin.tmp").delete();
                moved++;
            } catch (Exception e) {
                integrity.add("Migracion de serie_" + s + ".bin fallida: "
                        + e.getMessage() + " (fichero conservado)");
            }
        }
        if (moved > 0) {
            integrity.add("Archivo anterior migrado a la estacion \""
                    + target + "\" (" + moved + " series)");
        }
        return moved;
    }

    // ---------------- Integridad ----------------

    public synchronized List<String> integrityReport() {
        return new ArrayList<String>(integrity);
    }

    public synchronized String lastWriteError() {
        return lastWriteError;
    }

    /** Verifica (y repara) todas las series de todas las estaciones. */
    public synchronized List<String> verifyAll() {
        for (String st : stations()) {
            for (int s = 0; s <= SERIES_PRESSURE; s++) {
                if (fileFor(st, s).exists()) load(st, s);
            }
        }
        return integrityReport();
    }

    // ---------------- Carga ----------------

    public synchronized Series load(int series) {
        return load(currentStation, series);
    }

    public synchronized Series load(String station, int series) {
        station = sanitizeStation(station);
        String key = station + "/" + series;
        Series s = cache.get(key);
        if (s != null) return s;
        s = new Series();
        File f = fileFor(station, series);
        recoverTmp(f, station, series);
        if (f.exists()) {
            try {
                Decoded d = decode(readAll(f), series);
                if (!d.headerOk) {
                    File aside = new File(f.getParentFile(),
                            f.getName() + ".corrupto-" + System.currentTimeMillis());
                    boolean movedAside = f.renameTo(aside);
                    integrity.add(station + " serie " + series
                            + ": cabecera invalida, fichero apartado como "
                            + aside.getName() + (movedAside ? "" : " (renombrado fallido)")
                            + "; se empieza serie vacia sin borrar nada");
                    s = new Series();
                } else {
                    s = d.series;
                    if (d.discardedBytes > 0) {
                        integrity.add(station + " serie " + series + ": "
                                + d.discardedBytes + " bytes de cola corrupta o "
                                + "truncada descartados (" + d.problem + "); "
                                + s.n + " muestras validas conservadas");
                        writeAtomic(f, encode(series, s));
                    }
                }
            } catch (Exception e) {
                integrity.add(station + " serie " + series
                        + ": no se pudo leer (" + e.getMessage() + ")");
                s = new Series();
            }
        }
        cache.put(key, s);
        return s;
    }

    /** Temporal de una reescritura interrumpida: adoptar solo si el
     *  principal no existe y el temporal decodifica limpio entero. */
    private void recoverTmp(File f, String station, int series) {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        if (!tmp.exists()) return;
        try {
            if (!f.exists()) {
                Decoded d = decode(readAll(tmp), series);
                if (d.headerOk && d.discardedBytes == 0) {
                    if (tmp.renameTo(f)) {
                        integrity.add(station + " serie " + series
                                + ": recuperada de una escritura interrumpida");
                        return;
                    }
                }
            }
            tmp.delete();
        } catch (Exception ignored) {
            tmp.delete();
        }
    }

    /** Serie archivada, para el visor. Desde la v3.2 solo contiene
     *  el valor horario de la memoria de la estacion (mas lo que ya
     *  hubiera guardado de versiones anteriores, que no se borra);
     *  las medidas instantaneas en vivo no se archivan. */
    public synchronized Series view(int series) {
        return view(currentStation, series);
    }

    public synchronized Series view(String station, int series) {
        return load(sanitizeStation(station), series);
    }

    // ---------------- Escritura ----------------

    /**
     * Sin muestras pendientes desde la v3.2: lo instantaneo en vivo
     * no se archiva, solo se muestra. Se mantiene como no-op para
     * los llamantes del ciclo de vida; cada fusion de historico ya
     * escribe con fsync antes de dar las muestras por guardadas.
     */
    public synchronized void flush() {
    }

    /** Resultado de una fusion: muestras nuevas, conflictos
     *  descartados y centinelas completados. */
    public static class MergeResult {
        public int added = 0;
        /** Muestras entrantes descartadas porque en ese minuto ya
         *  habia un valor real distinto: manda el archivo (v3.1). */
        public int conflicts = 0;
        /** Muestras existentes sin dato (centinela) completadas con
         *  el valor entrante. */
        public int completed = 0;
        /** Muestras nuevas que traen algun valor real (added puede
         *  incluir posiciones sin dato de la estacion). v3.3. */
        public int addedWithData = 0;
        /** Muestras entrantes con valor que ya estaban igual en el
         *  archivo: ni nuevas ni conflicto. v3.3, para el resumen
         *  en lenguaje llano de la descarga. */
        public int unchanged = 0;
        /** True solo si la serie fusionada quedo guardada en disco
         *  (v4.1). Si es false, added/completed valen 0: no se
         *  cuenta como guardado lo que no se guardo. */
        public boolean written = true;
        /** Motivo del fallo de escritura, si written es false. */
        public String error = null;
    }

    /** Resultado de fusionar una copia entera (v4.1). */
    public static class BackupMergeResult {
        public int added = 0;
        public int seriesOk = 0;
        public int seriesFailed = 0;
        public String firstError = null;
        public boolean partial() { return seriesFailed > 0; }
    }

    /**
     * Fusiona muestras sin duplicar: clave = minuto epoch UTC. Regla
     * de el usuario (v3.1) para el historico de la estacion: al intentar
     * guardar un valor historico se comprueba si ya hay otro
     * diferente en ese minuto; si lo hay, se respeta el que esta y
     * el entrante se descarta (conflicto). Si no hay ninguno, el
     * historico rellena el hueco. Si el existente es centinela (sin
     * dato) y el entrante trae valor, se completa; si el existente
     * tiene valor y el entrante es centinela, se respeta el
     * existente. Con overwrite=false el entrante NUNCA gana frente a
     * un valor real guardado; la descarga de historico siempre usa
     * overwrite=false (desde la v3.2 no hay guardado en vivo).
     * Devuelve cuantas muestras nuevas entraron.
     */
    public synchronized int merge(int series, long[] t, int[] a, int[] b,
                                  boolean hist, boolean overwrite) {
        return merge(currentStation, series, t, a, b, hist, overwrite);
    }

    public synchronized int merge(String station, int series, long[] t,
                                  int[] a, int[] b, boolean hist,
                                  boolean overwrite) {
        Series in = new Series();
        in.ensure(Math.max(1, t.length));
        for (int i = 0; i < t.length; i++) {
            in.tMin[i] = t[i]; in.a[i] = a[i]; in.b[i] = b[i];
            in.hist[i] = hist;
        }
        in.n = t.length;
        return mergeSeries(station, series, in, overwrite);
    }

    /** Como merge, pero con el detalle de conflictos descartados. */
    public synchronized MergeResult mergeWithReport(int series, long[] t,
                                                    int[] a, int[] b,
                                                    boolean hist,
                                                    boolean overwrite) {
        Series in = new Series();
        in.ensure(Math.max(1, t.length));
        for (int i = 0; i < t.length; i++) {
            in.tMin[i] = t[i]; in.a[i] = a[i]; in.b[i] = b[i];
            in.hist[i] = hist;
        }
        in.n = t.length;
        return mergeSeriesWithReport(currentStation, series, in, overwrite);
    }

    /** Fusiona una serie entera conservando el flag historico por muestra. */
    public synchronized int mergeSeries(String station, int series,
                                        Series in, boolean overwrite) {
        return mergeSeriesWithReport(station, series, in, overwrite).added;
    }

    public synchronized MergeResult mergeSeriesWithReport(String station,
                                        int series, Series in,
                                        boolean overwrite) {
        MergeResult result = new MergeResult();
        station = sanitizeStation(station);
        Series s = load(station, series);
        Integer[] order = new Integer[in.n];
        for (int i = 0; i < in.n; i++) order[i] = i;
        final Series fin = in;
        Arrays.sort(order, new java.util.Comparator<Integer>() {
            public int compare(Integer x, Integer y) {
                return Long.compare(fin.tMin[x], fin.tMin[y]);
            }
        });
        Series out = new Series();
        out.ensure(s.n + in.n);
        int i = 0, j = 0;
        while (i < s.n || j < order.length) {
            long tt;
            int aa, bb;
            boolean hh;
            if (j >= order.length || (i < s.n && s.tMin[i] < in.tMin[order[j]])) {
                tt = s.tMin[i]; aa = s.a[i]; bb = s.b[i]; hh = s.hist[i];
                i++;
            } else if (i >= s.n || in.tMin[order[j]] < s.tMin[i]) {
                int k = order[j++];
                while (j < order.length && in.tMin[order[j]] == in.tMin[k]) k = order[j++];
                tt = in.tMin[k]; aa = in.a[k]; bb = in.b[k]; hh = in.hist[k];
                result.added++;
                int bMissNew = series == SERIES_PRESSURE ? 65535 : NO_HUM;
                if (aa != NO_TEMP || bb != bMissNew) result.addedWithData++;
            } else {
                int k = order[j++];
                while (j < order.length && in.tMin[order[j]] == in.tMin[k]) k = order[j++];
                tt = s.tMin[i];
                int bMissing = series == SERIES_PRESSURE ? 65535 : NO_HUM;
                // Conflicto (v3.1): ambos valores reales y distintos
                // en algun campo. Se respeta el guardado y el
                // entrante se descarta. Un centinela entrante frente
                // a un valor guardado no cuenta como conflicto: es
                // simplemente "sin dato" en la estacion.
                boolean conflict =
                        (s.a[i] != NO_TEMP && in.a[k] != NO_TEMP
                                && s.a[i] != in.a[k])
                        || (s.b[i] != bMissing && in.b[k] != bMissing
                                && s.b[i] != in.b[k]);
                if (conflict && !overwrite) result.conflicts++;
                boolean completes =
                        (s.a[i] == NO_TEMP && in.a[k] != NO_TEMP)
                        || (s.b[i] == bMissing && in.b[k] != bMissing);
                if (completes && !overwrite) result.completed++;
                // Ya estaba igual (v3.3): el entrante trae valor y no
                // aporta nada nuevo ni choca con el archivo.
                boolean incomingHasData = in.a[k] != NO_TEMP
                        || in.b[k] != bMissing;
                if (!overwrite && incomingHasData && !conflict
                        && !completes) {
                    result.unchanged++;
                }
                aa = pick(s.a[i], in.a[k], overwrite, NO_TEMP);
                bb = pick(s.b[i], in.b[k], overwrite, bMissing);
                hh = s.hist[i] && in.hist[k];
                i++;
            }
            if (out.n > 0 && out.tMin[out.n - 1] == tt) {
                out.a[out.n - 1] = pick(out.a[out.n - 1], aa, overwrite, NO_TEMP);
                out.b[out.n - 1] = pick(out.b[out.n - 1], bb, overwrite,
                        series == SERIES_PRESSURE ? 65535 : NO_HUM);
                continue;
            }
            out.tMin[out.n] = tt; out.a[out.n] = aa; out.b[out.n] = bb;
            out.hist[out.n] = hh; out.n++;
        }
        out.formatVersion = FORMAT_V2;
        try {
            writeAtomic(fileFor(station, series), encode(series, out));
            cache.put(station + "/" + series, out);
            lastWriteError = null;
        } catch (Exception e) {
            lastWriteError = "No se pudo guardar la serie " + series + " de "
                    + station + ": " + e.getMessage();
            integrity.add(lastWriteError);
            // v4.1: contar solo lo que quedo guardado. La cache no
            // se actualizo, asi que nada de esta fusion esta en el
            // archivo: added/completed a cero y fallo visible.
            result.written = false;
            result.error = lastWriteError;
            result.added = 0;
            result.addedWithData = 0;
            result.completed = 0;
        }
        return result;
    }

    // ---------- Editor de puntos (v3.3) ----------
    // Edicion punto a punto pedida por el usuario: cambiar el valor de
    // una muestra guardada o borrar ese punto (deja hueco). No hay
    // borrado de todo el historico. La reescritura usa el mismo
    // mecanismo seguro que el resto: temporal + fsync + renombrado
    // atomico, con CRC por registro al codificar. No se tocan otras
    // series ni estaciones, ni la fecha ni el origen del punto.

    /** Resultado de editar/borrar un punto. */
    public static class EditResult {
        public boolean found = false;
        public boolean written = false;
        public int oldA, oldB;
        public boolean oldHist;
    }

    /**
     * Cambia los valores (a, b) de la muestra de esa serie en ese
     * minuto epoch. Si no existe, found=false y no se toca nada.
     */
    public synchronized EditResult editPoint(String station, int series,
                                             long tMin, int newA, int newB) {
        EditResult r = new EditResult();
        station = sanitizeStation(station);
        Series s = load(station, series);
        for (int i = 0; i < s.n; i++) {
            if (s.tMin[i] != tMin) continue;
            r.found = true;
            r.oldA = s.a[i]; r.oldB = s.b[i]; r.oldHist = s.hist[i];
            Series out = copyOf(s);
            out.a[i] = newA; out.b[i] = newB;
            r.written = writeSeries(station, series, out);
            return r;
        }
        return r;
    }

    /**
     * Borra la muestra de esa serie en ese minuto epoch, dejando
     * hueco. Si no existe, found=false y no se toca nada.
     */
    public synchronized EditResult deletePoint(String station, int series,
                                               long tMin) {
        EditResult r = new EditResult();
        station = sanitizeStation(station);
        Series s = load(station, series);
        for (int i = 0; i < s.n; i++) {
            if (s.tMin[i] != tMin) continue;
            r.found = true;
            r.oldA = s.a[i]; r.oldB = s.b[i]; r.oldHist = s.hist[i];
            Series out = new Series();
            out.ensure(Math.max(1, s.n - 1));
            for (int j = 0; j < s.n; j++) {
                if (j == i) continue;
                out.tMin[out.n] = s.tMin[j];
                out.a[out.n] = s.a[j];
                out.b[out.n] = s.b[j];
                out.hist[out.n] = s.hist[j];
                out.n++;
            }
            r.written = writeSeries(station, series, out);
            return r;
        }
        return r;
    }

    private static Series copyOf(Series s) {
        Series out = new Series();
        out.ensure(Math.max(1, s.n));
        for (int i = 0; i < s.n; i++) {
            out.tMin[i] = s.tMin[i];
            out.a[i] = s.a[i];
            out.b[i] = s.b[i];
            out.hist[i] = s.hist[i];
        }
        out.n = s.n;
        return out;
    }

    /** Reescribe una serie con el mecanismo seguro habitual. */
    private boolean writeSeries(String station, int series, Series out) {
        out.formatVersion = FORMAT_V2;
        try {
            writeAtomic(fileFor(station, series), encode(series, out));
            cache.put(station + "/" + series, out);
            lastWriteError = null;
            return true;
        } catch (Exception e) {
            lastWriteError = "No se pudo guardar la serie " + series
                    + " de " + station + ": " + e.getMessage();
            integrity.add(lastWriteError);
            return false;
        }
    }

    private static int pick(int existing, int incoming, boolean overwrite, int missing) {
        boolean exMissing = existing == missing;
        boolean inMissing = incoming == missing;
        if (overwrite && !inMissing) return incoming;
        if (exMissing && !inMissing) return incoming;
        return existing;
    }

    // ---------------- Exportacion CSV ----------------

    /**
     * Exporta todo el archivo a CSV con columna de estacion. Devuelve
     * el numero de filas escritas.
     */
    /** Progreso/cancelacion de una exportacion (v4.3): devolver
     *  false cancela; la exportacion lanza excepcion y el fichero
     *  destino puede quedar parcial. */
    public interface ExportListener {
        boolean onProgress(String phase, int done, int total);
    }

    private static void checkExport(ExportListener listener, String phase,
                                    int done, int total) throws Exception {
        if (listener != null && !listener.onProgress(phase, done, total)) {
            throw new Exception("exportacion cancelada por el usuario");
        }
    }

    public synchronized int exportCsv(java.io.OutputStream out, ZoneId zone,
                                      Map<String, String> stationNames,
                                      Map<Integer, String> sensorNames)
            throws Exception {
        return exportCsv(out, zone, stationNames, sensorNames, null);
    }

    public synchronized int exportCsv(java.io.OutputStream out, ZoneId zone,
                                      Map<String, String> stationNames,
                                      Map<Integer, String> sensorNames,
                                      ExportListener listener)
            throws Exception {
        flush();
        java.io.BufferedWriter w = new java.io.BufferedWriter(
                new java.io.OutputStreamWriter(out, "UTF-8"));
        w.write("estacion,fecha_utc,fecha_local,serie,temperatura_c,humedad_pct,"
                + "presion_hpa,presion_corregida_hpa,origen\n");
        java.time.format.DateTimeFormatter fmt =
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
        int rows = 0;
        List<String> csvStations = stations();
        int csvTotal = csvStations.size() * (SERIES_PRESSURE + 1);
        int csvDone = 0;
        for (String station : csvStations) {
            String stName = stationNames != null && stationNames.containsKey(station)
                    ? stationNames.get(station) : station;
            for (int s = 0; s <= SERIES_PRESSURE; s++) {
                checkExport(listener, "Exportando CSV", csvDone, csvTotal);
                csvDone++;
                Series v = load(station, s);
                String name = s == SERIES_PRESSURE ? "presion"
                        : sensorNames != null && sensorNames.containsKey(s)
                          ? sensorNames.get(s)
                          : s == 0 ? "interior" : "canal" + s;
                for (int i = 0; i < v.n; i++) {
                    Instant inst = Instant.ofEpochSecond(v.tMin[i] * 60);
                    StringBuilder sb = new StringBuilder();
                    sb.append(csvCell(stName)).append(',');
                    sb.append(fmt.format(LocalDateTime.ofInstant(inst,
                            ZoneId.of("UTC")))).append("Z,");
                    sb.append(fmt.format(LocalDateTime.ofInstant(inst, zone)))
                            .append(',');
                    sb.append(csvCell(name)).append(',');
                    if (s == SERIES_PRESSURE) {
                        sb.append(",,");
                        if (v.a[i] != NO_PRESSURE) sb.append(v.a[i] / 10.0);
                        sb.append(',');
                        float corr = ((short) v.b[i]) / 10f;
                        if (v.b[i] != 65535 && corr >= 800 && corr <= 1100) {
                            sb.append(corr);
                        }
                    } else {
                        if (v.a[i] != NO_TEMP) sb.append(v.a[i] / 10.0);
                        sb.append(',');
                        if (v.b[i] != NO_HUM) sb.append(v.b[i]);
                        sb.append(",,");
                    }
                    sb.append(',').append(v.hist[i] ? "historico" : "en_vivo");
                    sb.append('\n');
                    w.write(sb.toString());
                    rows++;
                }
            }
        }
        w.flush();
        return rows;
    }

    private static String csvCell(String s) {
        if (s == null) return "";
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    // ---------------- Copia completa: exportar / importar ----------------

    /**
     * Exporta el archivo completo como ZIP: manifiesto.txt y
     * estaciones/<clave>/serie_<n>.bin tal cual estan en disco (tras
     * volcar pendientes). Devuelve el numero de series incluidas.
     */
    public synchronized int exportBackup(java.io.OutputStream out,
                                         Map<String, String> stationNames)
            throws Exception {
        return exportBackup(out, stationNames, null);
    }

    public synchronized int exportBackup(java.io.OutputStream out,
                                         Map<String, String> stationNames,
                                         ExportListener listener)
            throws Exception {
        flush();
        // v4.1: validar ANTES de escribir un solo byte, con los
        // mismos limites que readBackup aplica al importar. Si el
        // archivo los supera, no se exporta nada (nada de generar
        // un ZIP que la propia app rechazaria al restaurarlo).
        List<String> sts = stations();
        StringBuilder man = new StringBuilder();
        man.append("copia-archivo-bar218hg\nversion=1\n");
        man.append("exportado=").append(System.currentTimeMillis()).append('\n');
        for (String st : sts) {
            String name = stationNames != null ? stationNames.get(st) : null;
            man.append("estacion ").append(st);
            if (name != null) man.append(' ').append(name.replace('\n', ' '));
            man.append('\n');
        }
        byte[] manifest = man.toString().getBytes("UTF-8");
        if (manifest.length > MAX_BACKUP_MANIFEST_BYTES) {
            throw new Exception("el manifiesto de la copia supera el "
                    + "limite admitido; no se ha exportado nada");
        }
        // v4.2: no se acumula la copia entera en memoria. Primera
        // pasada: codificar serie a serie solo para medir y validar
        // (cada byte[] se descarta); segunda pasada al escribir:
        // volver a codificar y escribir serie a serie. Como mucho
        // hay una serie codificada en memoria en cada momento.
        List<String> entryStations = new ArrayList<String>();
        List<Integer> entrySeries = new ArrayList<Integer>();
        java.util.Set<String> stationsWithData =
                new java.util.HashSet<String>();
        long totalBytes = manifest.length;
        long totalSamples = 0;
        int validateTotal = sts.size() * (SERIES_PRESSURE + 1);
        int validateDone = 0;
        for (String st : sts) {
            for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
                checkExport(listener, "Comprobando la copia",
                        validateDone, validateTotal);
                validateDone++;
                Series v = load(st, ser);
                if (v.n == 0) continue;
                stationsWithData.add(st);
                if (stationsWithData.size() > MAX_BACKUP_STATIONS) {
                    throw new Exception("el archivo tiene mas de "
                            + MAX_BACKUP_STATIONS + " estaciones; "
                            + "no se ha exportado nada");
                }
                totalSamples += v.n;
                if (totalSamples > MAX_BACKUP_SAMPLES) {
                    throw new Exception("el archivo supera las "
                            + MAX_BACKUP_SAMPLES + " muestras que admite "
                            + "una copia; no se ha exportado nada");
                }
                byte[] encoded = encode(ser, v);
                if (encoded.length > MAX_BACKUP_ENTRY_BYTES) {
                    throw new Exception("una serie supera el tamano "
                            + "maximo por serie de una copia; "
                            + "no se ha exportado nada");
                }
                totalBytes += encoded.length;
                if (totalBytes > MAX_BACKUP_BYTES) {
                    throw new Exception("el archivo supera el tamano "
                            + "maximo de una copia; "
                            + "no se ha exportado nada");
                }
                entryStations.add(st);
                entrySeries.add(ser);
            }
        }
        if (1 + entryStations.size() > MAX_BACKUP_ENTRIES) {
            throw new Exception("el archivo tiene demasiadas series "
                    + "para una copia; no se ha exportado nada");
        }
        if (entryStations.isEmpty() || totalSamples == 0) {
            // v4.2: un ZIP sin series no se puede reabrir (la propia
            // importacion lo rechaza); bloquear antes de escribir.
            throw new Exception("el historico esta vacio; "
                    + "no hay nada que exportar");
        }
        checkExport(listener, "Exportando copia", 0,
                entryStations.size());
        ZipOutputStream zip = new ZipOutputStream(out);
        zip.putNextEntry(new ZipEntry("manifiesto.txt"));
        zip.write(manifest);
        zip.closeEntry();
        for (int i = 0; i < entryStations.size(); i++) {
            checkExport(listener, "Exportando copia", i,
                    entryStations.size());
            int ser = entrySeries.get(i);
            Series v = load(entryStations.get(i), ser);
            zip.putNextEntry(new ZipEntry("estaciones/"
                    + entryStations.get(i) + "/serie_" + ser + ".bin"));
            zip.write(encode(ser, v));
            zip.closeEntry();
        }
        checkExport(listener, "Exportando copia",
                entryStations.size(), entryStations.size());
        zip.finish();
        zip.flush();
        return entryStations.size();
    }

    /** Copia leida y validada, aun sin aplicar. */
    public static class Backup {
        public final Map<String, Map<Integer, Series>> data =
                new HashMap<String, Map<Integer, Series>>();
        public final Map<String, String> names = new HashMap<String, String>();
        public int totalSamples = 0;

        public String summary() {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Map<Integer, Series>> e : data.entrySet()) {
                int samples = 0;
                for (Series s : e.getValue().values()) samples += s.n;
                if (sb.length() > 0) sb.append("; ");
                String name = names.get(e.getKey());
                sb.append(name != null ? name : e.getKey())
                        .append(": ").append(samples).append(" muestras");
            }
            return sb.toString();
        }
    }

    /**
     * Lee y valida una copia sin tocar el archivo actual. Lanza
     * excepcion con el motivo si el fichero no es una copia valida:
     * entradas fuera de la lista blanca, rutas con .., tamanos
     * desmesurados o series que no decodifican limpias enteras.
     */
    public synchronized Backup readBackup(java.io.InputStream in) throws Exception {
        Backup backup = new Backup();
        ZipInputStream zip = new ZipInputStream(in);
        ZipEntry entry;
        long total = 0;
        int entries = 0;
        boolean sawManifest = false;
        byte[] buf = new byte[8192];
        java.util.regex.Pattern seriesName = java.util.regex.Pattern
                .compile("^estaciones/([a-z0-9_]{1,32})/serie_([0-9]{1,2})\\.bin$");
        while ((entry = zip.getNextEntry()) != null) {
            if (++entries > MAX_BACKUP_ENTRIES) {
                throw new Exception("la copia tiene demasiadas entradas");
            }
            String name = entry.getName();
            // Validar el nombre ANTES de descomprimir el contenido.
            boolean isManifest = name.equals("manifiesto.txt");
            java.util.regex.Matcher m = seriesName.matcher(name);
            String station = null;
            int series = -1;
            if (isManifest) {
                if (sawManifest) {
                    throw new Exception("manifiesto repetido en la copia");
                }
            } else if (m.matches()) {
                station = m.group(1);
                series = Integer.parseInt(m.group(2));
                if (series > SERIES_PRESSURE) {
                    throw new Exception("serie fuera de rango en la copia: " + name);
                }
                Map<Integer, Series> existing = backup.data.get(station);
                if (existing != null && existing.containsKey(series)) {
                    throw new Exception("serie repetida en la copia: " + name);
                }
                if (existing == null
                        && backup.data.size() >= MAX_BACKUP_STATIONS) {
                    throw new Exception("la copia tiene demasiadas estaciones");
                }
            } else {
                throw new Exception("entrada no admitida en la copia: " + name);
            }
            long entryLimit = isManifest ? MAX_BACKUP_MANIFEST_BYTES
                    : MAX_BACKUP_ENTRY_BYTES;
            if (entry.getSize() > entryLimit) {
                throw new Exception("entrada demasiado grande en la copia: " + name);
            }
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            long entryBytes = 0;
            int r;
            while ((r = zip.read(buf)) > 0) {
                entryBytes += r;
                total += r;
                if (entryBytes > entryLimit) {
                    throw new Exception("entrada demasiado grande en la copia: " + name);
                }
                if (total > MAX_BACKUP_BYTES) {
                    throw new Exception("la copia supera el tamano maximo admitido");
                }
                data.write(buf, 0, r);
            }
            if (isManifest) {
                sawManifest = true;
                String text = new String(data.toByteArray(), "UTF-8");
                if (!text.startsWith("copia-archivo-bar218hg\n")
                        && !text.equals("copia-archivo-bar218hg")) {
                    throw new Exception("el manifiesto no es de una copia BAR218HG");
                }
                for (String line : text.split("\n")) {
                    if (line.startsWith("estacion ")) {
                        String rest = line.substring(9).trim();
                        int sp = rest.indexOf(' ');
                        if (sp > 0 && backup.names.size() < MAX_BACKUP_STATIONS) {
                            backup.names.put(sanitizeStation(rest.substring(0, sp)),
                                    rest.substring(sp + 1));
                        }
                    }
                }
                continue;
            }
            Decoded d = decode(data.toByteArray(), series);
            if (!d.headerOk || d.discardedBytes > 0) {
                throw new Exception("serie corrupta en la copia: " + name
                        + (d.problem != null ? " (" + d.problem + ")" : ""));
            }
            if (backup.totalSamples + d.series.n > MAX_BACKUP_SAMPLES) {
                throw new Exception("la copia tiene demasiadas muestras");
            }
            Map<Integer, Series> bySeries = backup.data.get(station);
            if (bySeries == null) {
                bySeries = new HashMap<Integer, Series>();
                backup.data.put(station, bySeries);
            }
            bySeries.put(series, d.series);
            backup.totalSamples += d.series.n;
        }
        if (!sawManifest) {
            throw new Exception("no es una copia del archivo (falta el manifiesto)");
        }
        if (backup.data.isEmpty() || backup.totalSamples == 0) {
            throw new Exception("la copia no contiene ninguna muestra");
        }
        return backup;
    }

    /** Fusiona la copia con el archivo actual, sin duplicar.
     *  Devuelve solo las muestras que quedaron guardadas. */
    public synchronized int importBackupMerge(Backup backup) {
        return importBackupMergeWithReport(backup).added;
    }

    /** Como importBackupMerge, avisando si la fusion fue parcial
     *  porque alguna serie no se pudo guardar (v4.1). */
    public synchronized BackupMergeResult importBackupMergeWithReport(
            Backup backup) {
        BackupMergeResult result = new BackupMergeResult();
        for (Map.Entry<String, Map<Integer, Series>> e : backup.data.entrySet()) {
            for (Map.Entry<Integer, Series> se : e.getValue().entrySet()) {
                MergeResult r = mergeSeriesWithReport(
                        e.getKey(), se.getKey(), se.getValue(), false);
                if (r.written) {
                    result.added += r.added;
                    result.seriesOk++;
                } else {
                    result.seriesFailed++;
                    if (result.firstError == null) {
                        result.firstError = r.error;
                    }
                }
            }
        }
        return result;
    }

    /** Resultado de vincular un historico importado (v4.3). */
    public static class LinkResult {
        public int added = 0;
        public int conflicts = 0;
        public int seriesOk = 0;
        public int seriesFailed = 0;
        public boolean sourceRemoved = false;
        public String error = null;
        public boolean linked() {
            return seriesFailed == 0 && conflicts == 0 && sourceRemoved;
        }
    }

    /**
     * Vincula el historico de una estacion importada (otra clave,
     * p. ej. al cambiar de movil la sal cambia y la misma estacion
     * genera otra clave) con la estacion actual: fusiona serie a
     * serie en la actual sin compartir ni necesitar la direccion
     * Bluetooth. La estacion de origen solo se elimina despues de
     * verificar en disco que la actual contiene todas sus marcas;
     * si hay conflictos o fallos de escritura, el origen se
     * conserva entero y se informa.
     */
    public synchronized LinkResult linkStation(String sourceKey,
                                               String targetKey) {
        LinkResult result = new LinkResult();
        String source = sanitizeStation(sourceKey);
        String target = sanitizeStation(targetKey);
        if (source.equals(target)) {
            result.error = "es la misma estacion";
            return result;
        }
        if (UNKNOWN_STATION.equals(target)) {
            result.error = "todavia no hay una estacion actual conocida";
            return result;
        }
        if (totalSamples(source) == 0) {
            result.error = "esa estacion no tiene muestras archivadas";
            return result;
        }
        for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
            Series in = copyOf(load(source, ser));
            if (in.n == 0) continue;
            MergeResult r = mergeSeriesWithReport(target, ser, in, false);
            if (r.written) {
                result.added += r.added;
                result.conflicts += r.conflicts;
                result.seriesOk++;
            } else {
                result.seriesFailed++;
                if (result.error == null) result.error = r.error;
            }
        }
        if (result.seriesFailed > 0 || result.conflicts > 0) {
            integrity.add("Vinculacion de " + source + " a " + target
                    + " no completada (" + result.seriesFailed
                    + " series sin guardar, " + result.conflicts
                    + " conflictos); estacion de origen conservada");
            return result;
        }
        // Verificar en disco: cada marca del origen esta en el destino.
        Map<String, Integer> disk = verifyTreeMap(stationsDir());
        if (disk == null) {
            result.error = "no se pudo verificar el archivo en disco";
            return result;
        }
        for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
            Series in = load(source, ser);
            if (in.n == 0) continue;
            Integer onDisk = disk.get(target + "/" + ser);
            Series outSeries = load(target, ser);
            if (onDisk == null || onDisk.intValue() != outSeries.n) {
                result.error = "la verificacion en disco no coincide";
                return result;
            }
            for (int i = 0; i < in.n; i++) {
                if (Arrays.binarySearch(outSeries.tMin, 0,
                        outSeries.n, in.tMin[i]) < 0) {
                    result.error = "falta una muestra tras vincular";
                    return result;
                }
            }
        }
        File sourceDir = stationDir(source);
        if (!deleteTree(sourceDir) || sourceDir.exists()) {
            result.error = "vinculado, pero no se pudo eliminar la "
                    + "estacion de origen; queda duplicada";
            return result;
        }
        for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
            cache.remove(source + "/" + ser);
        }
        if (currentStation.equals(source)) currentStation = target;
        result.sourceRemoved = true;
        integrity.add("Historico de " + source + " vinculado a "
                + target + " y verificado (" + result.added
                + " muestras nuevas)");
        return result;
    }

    /**
     * Sustituye el archivo actual por la copia de forma atomica:
     * primero prepara y verifica la copia entera en
     * restauracion_en_curso/ sin tocar el archivo; despues aparta el
     * actual en respaldo_previo_<instante>/ y renombra el preparado a
     * su sitio. Un diario (restauracion.txt) marca la fase, de modo
     * que si Android cierra la app a mitad, al arrancar
     * recoverInterruptedRestore() completa el cambio o deja el
     * original intacto: nunca queda el historico vacio ni a medias.
     * Devuelve el nombre del respaldo previo.
     *
     * v4.2 (autoauditoria del area completa): ninguna afirmacion de
     * «intacto» o «restaurado y verificado» sin verificar en disco;
     * si algo no verifica se conservan AMBAS copias (la preparada en
     * restauracion_en_curso/ y el archivo anterior apartado), queda
     * el diario y el respaldo se ofrece al arrancar. Mientras haya
     * un respaldo pendiente de restaurar no se permite otra
     * sustitucion, para no destruir ninguna de las dos copias
     * (fusionar sigue disponible).
     */
    public synchronized String importBackupReplace(Backup backup) throws Exception {
        flush();
        if (backup == null || backup.data.isEmpty()
                || backup.totalSamples == 0) {
            throw new Exception("la copia no contiene ninguna muestra");
        }
        if (pendingAside != null) {
            throw new Exception("hay una sustitucion anterior sin "
                    + "verificar y un archivo anterior conservado "
                    + "pendiente de restaurar; restauralo primero "
                    + "(fusionar sigue disponible). No se ha tocado nada");
        }
        File staging = stagingDir();
        File journal = journalFile();
        deleteTree(staging);
        journal.delete();
        String asideName = uniqueAsideName();
        File aside = new File(dir, asideName);
        // 1) Preparar y comprobar la copia entera, sin tocar el archivo.
        try {
            int stagedSamples = 0;
            java.util.Set<String> stagedKeys =
                    new java.util.HashSet<String>();
            for (Map.Entry<String, Map<Integer, Series>> e : backup.data.entrySet()) {
                for (Map.Entry<Integer, Series> se : e.getValue().entrySet()) {
                    Series ser = se.getValue();
                    ser.formatVersion = FORMAT_V2;
                    String stagedKey = sanitizeStation(e.getKey())
                            + "/" + se.getKey();
                    if (!stagedKeys.add(stagedKey)) {
                        throw new Exception("la copia tiene estaciones "
                                + "que colisionan: " + e.getKey());
                    }
                    File f = new File(staging, "estaciones/"
                            + sanitizeStation(e.getKey())
                            + "/serie_" + se.getKey() + ".bin");
                    writeAtomic(f, encode(se.getKey(), ser));
                    Decoded d = decode(readAll(f), se.getKey());
                    if (!d.headerOk || d.discardedBytes > 0
                            || d.series.n != ser.n) {
                        throw new Exception("la copia preparada no verifica: "
                                + e.getKey() + " serie " + se.getKey());
                    }
                    stagedSamples += d.series.n;
                }
            }
            if (stagedSamples != backup.totalSamples
                    || verifyTree(new File(staging, "estaciones"))
                            != backup.totalSamples) {
                throw new Exception("la copia preparada no verifica: muestras");
            }
            writeAtomic(new File(staging, "COMPLETA"),
                    ("muestras=" + stagedSamples + "\n").getBytes("UTF-8"));
            syncDir(staging);
        } catch (Exception ex) {
            deleteTree(staging);
            throw new Exception("no se pudo preparar la copia ("
                    + ex.getMessage() + "); no se ha sustituido nada");
        }
        try {
            writeJournal("preparada", asideName);
        } catch (Exception ex) {
            deleteTree(staging);
            throw new Exception("no se pudo escribir el diario de "
                    + "restauracion (" + ex.getMessage()
                    + "); no se ha sustituido nada");
        }
        // 2) Apartar el archivo actual, sabiendo antes si verifica.
        File sd = stationsDir();
        boolean hadCurrent = sd.exists();
        int originalSamples = hadCurrent ? verifyTree(sd) : 0;
        if (hadCurrent) {
            aside.mkdirs();
            if (!sd.renameTo(new File(aside, "estaciones"))) {
                deleteTree(staging);
                journal.delete();
                throw new Exception("no se pudo apartar el archivo actual; "
                        + "no se ha sustituido nada");
            }
            syncDir(dir);
        }
        // Si este diario no se puede escribir, el de «preparada» con
        // el original ya apartado lo resuelve la recuperacion al
        // arrancar conservando ambas copias y ofreciendo el respaldo.
        try { writeJournal("apartado", asideName); } catch (Exception ignored) {}
        // 3) Poner el preparado en su sitio y VERIFICARLO en su sitio.
        boolean placed = new File(staging, "estaciones").renameTo(sd);
        syncDir(dir);
        if (placed && verifyTree(sd) == backup.totalSamples) {
            try { writeJournal("hecha", asideName); } catch (Exception ignored) {}
            deleteTree(staging);
            journal.delete();
            syncDir(dir);
            cache.clear();
            pruneAsides();
            return asideName;
        }
        // No se pudo poner o no verifica: volver atras, comprobando.
        if (placed) {
            File failed = new File(staging, "estaciones_fallidas");
            deleteTree(failed);
            if (!sd.renameTo(failed)) {
                try { writeJournal("verificacion_fallida", asideName); }
                catch (Exception ignored) {}
                pendingAside = hadCurrent ? asideName : null;
                cache.clear();
                throw new Exception("la copia no verifico en su sitio "
                        + "y no se pudo deshacer el cambio; tu archivo "
                        + "anterior se conserva apartado y la app te "
                        + "ofrecera restaurarlo");
            }
            syncDir(dir);
        }
        cache.clear();
        if (!hadCurrent) {
            deleteTree(staging);
            journal.delete();
            syncDir(dir);
            throw new Exception("no se pudo poner la copia en su sitio; "
                    + "no habia archivo anterior que restaurar");
        }
        if (originalSamples < 0) {
            // v4.2: el original no verificaba ya antes del cambio.
            // No se afirma que se haya restaurado y verificado: se
            // conserva apartado junto a la copia preparada, queda el
            // diario y se ofrece restaurarlo.
            try { writeJournal("verificacion_fallida", asideName); }
            catch (Exception ignored) {}
            pendingAside = asideName;
            throw new Exception("la copia no verifico y tu archivo "
                    + "anterior tampoco verificaba; ambas copias se "
                    + "conservan apartadas y la app te ofrecera "
                    + "restaurar el archivo anterior");
        }
        if (new File(aside, "estaciones").renameTo(sd)) {
            syncDir(dir);
            if (verifyTree(sd) == originalSamples) {
                deleteTree(staging);
                journal.delete();
                syncDir(dir);
                throw new Exception("no se pudo poner la copia en su "
                        + "sitio; se ha restaurado y verificado el "
                        + "archivo anterior");
            }
            // Volvio a su sitio pero ya no verifica: apartarlo otra
            // vez para conservarlo y poder ofrecerlo, sin afirmar nada.
            if (sd.renameTo(new File(aside, "estaciones"))) syncDir(dir);
        }
        try { writeJournal("verificacion_fallida", asideName); }
        catch (Exception ignored) {}
        pendingAside = asideName;
        throw new Exception("la copia no verifico y el archivo anterior "
                + "no se pudo restaurar automaticamente; se conserva "
                + "apartado y la app te ofrecera restaurarlo");
    }

    /** Nombre de respaldo previo que no pise uno existente. */
    private String uniqueAsideName() {
        String base = "respaldo_previo_" + System.currentTimeMillis();
        String name = base;
        int n = 1;
        while (new File(dir, name).exists()) {
            name = base + "_" + (++n);
        }
        return name;
    }

    /** Nombre del respaldo previo pendiente de restaurar, o null. */
    public synchronized String pendingRestoreBackup() {
        return pendingAside;
    }

    /**
     * Descarta explicitamente el respaldo pendiente (v4.3): sin
     * esto, un respaldo que el usuario no quiere recuperar dejaba
     * «Sustituir» bloqueado para siempre. Solo se da por descartado
     * si el respaldo y el diario desaparecen de verdad; el archivo
     * actual no se toca.
     */
    public synchronized boolean discardPendingBackup() {
        if (pendingAside == null) return false;
        File aside = new File(dir, pendingAside);
        if (!deleteTree(aside) || aside.exists()) {
            integrity.add("No se pudo descartar el respaldo pendiente "
                    + pendingAside + "; sigue conservado");
            return false;
        }
        File journal = journalFile();
        journal.delete();
        if (journal.exists()) {
            integrity.add("Respaldo pendiente descartado, pero no se "
                    + "pudo borrar el diario de restauracion");
            return false;
        }
        integrity.add("Respaldo pendiente descartado por el usuario: "
                + pendingAside);
        pendingAside = null;
        syncDir(dir);
        pruneAsides();
        return true;
    }

    /**
     * Restaura el respaldo pendiente, verificando en disco antes de
     * darlo por bueno (v4.2). Lo que hubiera en su sitio NO se borra:
     * se aparta como un respaldo previo mas, para conservar ambas
     * copias hasta que una verifica en su sitio. Si la restauracion
     * no verifica, se deshace el cambio moviendo cada copia de vuelta
     * a su sitio (nunca borrando) y el respaldo sigue pendiente con
     * su diario.
     */
    public synchronized boolean restorePendingBackup() {
        if (pendingAside == null) return false;
        File aside = new File(dir, pendingAside);
        File asideStations = new File(aside, "estaciones");
        if (!asideStations.isDirectory()) return false;
        // v4.3: validar las series recuperadas una a una, no solo
        // un total: mapa estacion/serie -> muestras, leido de disco.
        Map<String, Integer> expectedMap = verifyTreeMap(asideStations);
        int expected = mapTotal(expectedMap);
        if (expectedMap == null || expected <= 0) return false;
        File sd = stationsDir();
        boolean hadCurrent = sd.exists();
        String displacedName = null;
        File displacedStations = null;
        if (hadCurrent) {
            displacedName = uniqueAsideName();
            displacedStations = new File(new File(dir, displacedName),
                    "estaciones");
        }
        // Diario ANTES de mover nada: si el almacenamiento falla o
        // Android cierra la app durante la recuperacion, al arrancar
        // se sabe que copias hay y ninguna se da por buena sin
        // verificar sus series en disco.
        try {
            writeJournal("restaurando", pendingAside, displacedName,
                    expected);
        } catch (Exception e) {
            integrity.add("No se pudo escribir el diario de "
                    + "restauracion; no se ha movido nada");
            return false;
        }
        boolean displacedMoved = false;
        if (hadCurrent) {
            new File(dir, displacedName).mkdirs();
            if (!sd.renameTo(displacedStations)) {
                deleteTree(new File(dir, displacedName));
                try { writeJournal("verificacion_fallida", pendingAside); }
                catch (Exception ignored) {}
                integrity.add("Restauracion del respaldo pendiente no "
                        + "iniciada: no se pudo apartar el archivo "
                        + "actual; ambas copias se conservan");
                return false;
            }
            displacedMoved = true;
            syncDir(dir);
        }
        boolean placed = asideStations.renameTo(sd);
        syncDir(dir);
        Map<String, Integer> placedMap = placed
                ? verifyTreeMap(sd) : null;
        if (placed && expectedMap.equals(placedMap)) {
            deleteTree(stagingDir());
            journalFile().delete();
            if (journalFile().exists()) {
                integrity.add("Archivo anterior restaurado y verificado, "
                        + "pero no se pudo borrar el diario; se "
                        + "comprobara al arrancar");
            }
            deleteTree(aside);
            pendingAside = null;
            cache.clear();
            integrity.add("Archivo anterior restaurado y verificado ("
                    + expected + " muestras)");
            pruneAsides();
            return true;
        }
        // Deshacer sin borrar nada y comprobando el deshacer: lo
        // restaurado a medias vuelve a su respaldo y lo desplazado
        // vuelve a su sitio. Si el deshacer no verifica, queda el
        // diario «restaurando» y ambas copias donde esten.
        boolean backAside = !placed;
        if (placed && sd.exists() && !asideStations.exists()) {
            backAside = sd.renameTo(asideStations);
            syncDir(dir);
        }
        boolean backCurrent = !displacedMoved;
        if (displacedMoved && displacedStations.exists()
                && !sd.exists()) {
            backCurrent = displacedStations.renameTo(sd);
            syncDir(dir);
            if (backCurrent) deleteTree(new File(dir, displacedName));
        }
        cache.clear();
        boolean undoVerified = backAside && backCurrent
                && expectedMap.equals(verifyTreeMap(asideStations));
        if (undoVerified) {
            try { writeJournal("verificacion_fallida", pendingAside); }
            catch (Exception ignored) {}
            integrity.add("Restauracion del respaldo pendiente no "
                    + "verificada; ambas copias se conservan");
        } else {
            integrity.add("Restauracion del respaldo pendiente "
                    + "interrumpida por un fallo de almacenamiento; "
                    + "ambas copias se conservan y se comprobara al "
                    + "arrancar");
        }
        return false;
    }

    /**
     * Verifica un arbol estaciones/ en disco: cada serie decodifica
     * limpia y entera, con nombre canonico y estacion valida.
     * Devuelve el total de muestras, o -1 si algo no verifica.
     * Un arbol ausente o sin series devuelve 0.
     */
    private int verifyTree(File stationsRoot) {
        Map<String, Integer> map = verifyTreeMap(stationsRoot);
        return map == null ? -1 : mapTotal(map);
    }

    private static int mapTotal(Map<String, Integer> map) {
        if (map == null) return -1;
        int total = 0;
        for (Integer n : map.values()) total += n.intValue();
        return total;
    }

    /**
     * Mapa estacion/serie -> muestras de un arbol estaciones/,
     * verificando cada serie en disco. Null si algo no se puede
     * leer o no verifica (v4.3: un fallo de almacenamiento al
     * listar/leer ya no se confunde con un arbol vacio valido, que
     * era dar por buena una recuperacion sin comprobarla). Un
     * arbol ausente devuelve el mapa vacio.
     */
    private Map<String, Integer> verifyTreeMap(File stationsRoot) {
        Map<String, Integer> out = new HashMap<String, Integer>();
        if (stationsRoot == null) return null;
        if (!stationsRoot.exists()) return out;
        if (!stationsRoot.isDirectory()) return null;
        File[] kids = stationsRoot.listFiles();
        if (kids == null) return null;
        for (File station : kids) {
            if (!station.isDirectory()) return null;
            if (!station.getName().matches("[a-z0-9_]{1,32}")) return null;
            File[] series = station.listFiles();
            if (series == null) return null;
            for (File f : series) {
                String name = f.getName();
                if (!name.startsWith("serie_")
                        || !name.endsWith(".bin")) continue;
                try {
                    int ser = Integer.parseInt(name.substring(
                            6, name.length() - 4));
                    if (ser < 0 || ser > SERIES_PRESSURE
                            || !name.equals("serie_" + ser + ".bin")) {
                        return null;
                    }
                    Decoded d = decode(readAll(f), ser);
                    if (!d.headerOk || d.discardedBytes > 0) return null;
                    out.put(station.getName() + "/" + ser, d.series.n);
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return out;
    }

    /** Poda los respaldos previos: quedan los mas recientes. */
    private void pruneAsides() {
        java.util.List<File> asides = new ArrayList<File>();
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory()
                        && k.getName().startsWith("respaldo_previo_")) {
                    asides.add(k);
                }
            }
        }
        Collections.sort(asides, new java.util.Comparator<File>() {
            public int compare(File x, File y) {
                int byTime = Long.compare(y.lastModified(),
                        x.lastModified());
                return byTime != 0 ? byTime
                        : y.getName().compareTo(x.getName());
            }
        });
        for (int i = MAX_ASIDES_KEPT; i < asides.size(); i++) {
            // Nunca podar el respaldo pendiente de restaurar.
            if (pendingAside != null
                    && pendingAside.equals(asides.get(i).getName())) {
                continue;
            }
            deleteTree(asides.get(i));
        }
    }

    private File stagingDir() {
        return new File(dir, "restauracion_en_curso");
    }

    private File journalFile() {
        return new File(dir, "restauracion.txt");
    }

    private void writeJournal(String phase, String asideName) throws Exception {
        writeJournal(phase, asideName, null, -1);
    }

    private void writeJournal(String phase, String asideName,
                              String displacedName, int samples)
            throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("fase=").append(phase).append("\n");
        sb.append("respaldo=").append(asideName).append("\n");
        if (displacedName != null) {
            sb.append("desplazado=").append(displacedName).append("\n");
        }
        if (samples >= 0) sb.append("muestras=").append(samples).append("\n");
        writeAtomic(journalFile(), sb.toString().getBytes("UTF-8"));
    }

    private boolean stationsHasData() {
        File sd = stationsDir();
        File[] kids = sd.listFiles();
        if (kids == null) return false;
        for (File k : kids) {
            File[] series = k.listFiles();
            if (series != null) {
                for (File f : series) {
                    if (f.getName().startsWith("serie_")
                            && f.getName().endsWith(".bin")) return true;
                }
            }
        }
        return false;
    }

    /** Muestras que dice el marcador COMPLETA, o -1 si no se sabe. */
    private int stagedExpectedSamples(File staging) {
        try {
            for (String line : new String(readAll(
                    new File(staging, "COMPLETA")), "UTF-8").split("\n")) {
                if (line.startsWith("muestras=")) {
                    return Integer.parseInt(line.substring(9).trim());
                }
            }
        } catch (Exception ignored) {}
        return -1;
    }

    /**
     * Recupera una restauracion interrumpida (Android cerro la app a
     * mitad de «Sustituir»). Regla v4.2: solo se limpia el diario y
     * lo preparado cuando lo que hay en su sitio VERIFICA en disco y
     * se sabe que es; en cualquier caso ambiguo o no verificado se
     * conservan ambas copias y el diario, y el respaldo apartado se
     * ofrece para restaurar. Nunca se afirma «intacto» sin comprobar.
     * Sin diario no hubo sustitucion interrumpida: un archivo vacio
     * es un archivo vacio y un respaldo antiguo solo se ofrece.
     */
    private void recoverInterruptedRestore() {
        try {
            File staging = stagingDir();
            File journal = journalFile();
            if (!journal.exists()) {
                if (!stationsHasData()) {
                    File newest = newestAside();
                    if (newest != null) {
                        pendingAside = newest.getName();
                        integrity.add("Archivo vacio con un respaldo "
                                + "previo conservado (" + pendingAside
                                + "); no se restaura solo, se ofrece");
                        // Conservar tambien lo preparado, si lo hubiera,
                        // hasta que una copia verifique en su sitio.
                        pruneAsides();
                        return;
                    }
                }
                // v4.3: si lo que hay no se puede ni leer, no se
                // borra lo preparado ni se podan respaldos: podrian
                // ser la unica copia utilizable.
                if (verifyTree(stationsDir()) >= 0) {
                    if (staging.exists()) deleteTree(staging);
                    pruneAsides();
                } else {
                    integrity.add("Archivo actual no verificable; se "
                            + "conservan copia preparada y respaldos");
                }
                return;
            }
            String phase = "", asideName = "", displacedName = "";
            int journalSamples = -1;
            for (String line : new String(readAll(journal), "UTF-8")
                    .split("\n")) {
                if (line.startsWith("fase=")) phase = line.substring(5).trim();
                if (line.startsWith("respaldo=")) {
                    asideName = line.substring(9).trim();
                }
                if (line.startsWith("desplazado=")) {
                    displacedName = line.substring(11).trim();
                }
                if (line.startsWith("muestras=")) {
                    try {
                        journalSamples = Integer.parseInt(
                                line.substring(9).trim());
                    } catch (Exception ignored) {}
                }
            }
            if (!displacedName.matches(
                    "respaldo_previo_[0-9]+(_[0-9]+)?")) {
                displacedName = "";
            }
            if (!asideName.matches("respaldo_previo_[0-9]+(_[0-9]+)?")) {
                integrity.add("Diario de restauracion no reconocido; "
                        + "se conserva todo sin tocar nada");
                return;
            }
            File aside = new File(dir, asideName);
            boolean asideOk = new File(aside, "estaciones").isDirectory();
            int currentVerify = verifyTree(stationsDir());
            boolean currentHas = stationsHasData();
            if ("restaurando".equals(phase)) {
                // Interrupcion durante restorePendingBackup (v4.3).
                File asideStations = new File(aside, "estaciones");
                int asideVerify = verifyTree(asideStations);
                if (asideStations.isDirectory()
                        && journalSamples > 0
                        && asideVerify == journalSamples) {
                    pendingAside = asideName;
                    integrity.add("Restauracion interrumpida; el "
                            + "respaldo verifica y se ofrece, ambas "
                            + "copias se conservan");
                    return;
                }
                if (!asideStations.exists() && journalSamples > 0
                        && currentVerify == journalSamples
                        && currentHas) {
                    deleteTree(staging);
                    journal.delete();
                    integrity.add("Restauracion ya aplicada y "
                            + "verificada; restos limpiados");
                    pruneAsides();
                    return;
                }
                File displacedStations = displacedName.length() == 0
                        ? null : new File(new File(dir, displacedName),
                                "estaciones");
                if (!asideStations.exists()
                        && displacedStations != null
                        && displacedStations.isDirectory()) {
                    // Lo restaurado quedo en su sitio sin verificar
                    // y el archivo anterior esta desplazado: ofrecer
                    // ese, conservando tambien lo que hay en su sitio.
                    pendingAside = displacedName;
                    try {
                        writeJournal("verificacion_fallida",
                                displacedName);
                    } catch (Exception ignored) {}
                    integrity.add("Restauracion interrumpida sin "
                            + "verificar; ambas copias se conservan y "
                            + "se ofrece el archivo anterior ("
                            + displacedName + ")");
                    return;
                }
                pendingAside = asideOk ? asideName
                        : displacedStations != null
                                && displacedStations.isDirectory()
                                ? displacedName : null;
                integrity.add("Restauracion interrumpida sin verificar; "
                        + "ambas copias se conservan"
                        + (pendingAside != null
                                ? " y se ofrece restaurar el archivo "
                                        + "anterior (" + pendingAside + ")"
                                : ""));
                return;
            }
            if ("preparada".equals(phase)) {
                if (!asideOk && currentVerify >= 0) {
                    // Interrupcion antes de apartar el original, y lo
                    // que hay en su sitio verifica: manda el original.
                    deleteTree(staging);
                    journal.delete();
                    integrity.add("Restauracion interrumpida antes de "
                            + "sustituir; archivo original verificado "
                            + "en su sitio (" + currentVerify
                            + " muestras)");
                    pruneAsides();
                    return;
                }
                // El original puede estar ya apartado (interrupcion
                // entre apartarlo y actualizar el diario) o no
                // verificar: no afirmar nada, conservar ambas copias
                // y ofrecer el respaldo.
                pendingAside = asideOk ? asideName : null;
                integrity.add("Restauracion interrumpida sin verificar; "
                        + "ambas copias se conservan"
                        + (asideOk ? " y se ofrece restaurar el "
                                + "archivo anterior (" + asideName + ")"
                                : ""));
                return;
            }
            if ("hecha".equals(phase)) {
                if (currentHas && currentVerify > 0) {
                    deleteTree(staging);
                    journal.delete();
                    integrity.add("Restauracion ya aplicada y "
                            + "verificada; restos limpiados");
                    pruneAsides();
                    return;
                }
                pendingAside = asideOk ? asideName : null;
                integrity.add("Restauracion marcada hecha pero lo que "
                        + "hay no verifica; se conserva todo"
                        + (asideOk ? " y se ofrece el respaldo" : ""));
                return;
            }
            if ("verificacion_fallida".equals(phase)) {
                // Nunca se limpia sola: el respaldo se ofrece y ambas
                // copias quedan hasta que una verifique en su sitio.
                pendingAside = asideOk ? asideName : null;
                integrity.add("Sustitucion anterior no verificada; "
                        + "ambas copias se conservan"
                        + (asideOk ? " y se ofrece restaurar el "
                                + "archivo anterior (" + asideName + ")"
                                : ""));
                return;
            }
            if (!"apartado".equals(phase)) {
                integrity.add("Diario de restauracion con fase no "
                        + "reconocida; se conserva todo sin tocar nada");
                return;
            }
            // Fase apartado: el original ya estaba apartado.
            int expected = stagedExpectedSamples(staging);
            if (currentHas && expected > 0
                    && currentVerify == expected) {
                // La copia ya estaba en su sitio y verifica entera.
                deleteTree(staging);
                journal.delete();
                integrity.add("Restauracion interrumpida ya aplicada "
                        + "y verificada; restos limpiados");
                pruneAsides();
                return;
            }
            File stagedStations = new File(staging, "estaciones");
            boolean stagingComplete = expected > 0
                    && stagedStations.isDirectory()
                    && verifyTree(stagedStations) == expected;
            if (!currentHas && stagingComplete
                    && verifyTree(stationsDir()) >= 0) {
                deleteTree(stationsDir());
                if (stagedStations.renameTo(stationsDir())
                        && verifyTree(stationsDir()) == expected) {
                    deleteTree(staging);
                    journal.delete();
                    syncDir(dir);
                    integrity.add("Restauracion interrumpida completada "
                            + "al arrancar y verificada");
                    pruneAsides();
                    return;
                }
                // No verifico al ponerla: devolverla a lo preparado
                // si se puede y ofrecer el archivo anterior.
                if (stationsDir().exists() && !stagedStations.exists()) {
                    stationsDir().renameTo(stagedStations);
                }
                syncDir(dir);
            }
            if (asideOk) {
                pendingAside = asideName;
                if (!stationsHasData() && restorePendingBackup()) {
                    integrity.add("Restauracion interrumpida: archivo "
                            + "anterior recuperado y verificado de "
                            + asideName);
                    return;
                }
                integrity.add("Restauracion no verificada; el archivo "
                        + "anterior se conserva en " + asideName
                        + " y se ofrece restaurarlo");
                return;
            }
            integrity.add("Restauracion interrumpida sin respaldo "
                    + "utilizable; diario y copia preparada conservados");
        } catch (Exception e) {
            integrity.add("No se pudo comprobar una restauracion "
                    + "interrumpida: " + e.getMessage());
        }
    }

    private File newestAside() {
        File[] kids = dir.listFiles();
        File newest = null;
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory()
                        && k.getName().startsWith("respaldo_previo_")
                        && new File(k, "estaciones").isDirectory()
                        && (newest == null || k.getName()
                                .compareTo(newest.getName()) > 0)) {
                    newest = k;
                }
            }
        }
        return newest;
    }

    private static boolean deleteTree(File f) {
        if (f == null || !f.exists()) return true;
        File[] kids = f.listFiles();
        boolean ok = true;
        if (kids != null) for (File k : kids) ok = deleteTree(k) && ok;
        return f.delete() && ok;
    }

    // ---------------- Tamanos ----------------

    public synchronized long totalBytes() {
        long total = 0;
        for (String st : stations()) total += totalBytes(st);
        return total;
    }

    public synchronized long totalBytes(String station) {
        long total = 0;
        for (int s = 0; s <= SERIES_PRESSURE; s++) {
            File f = fileFor(station, s);
            if (f.exists()) total += f.length();
        }
        return total;
    }

    /** ¿Hay alguna muestra en disco? Sin decodificar (v4.3). */
    public synchronized boolean hasSamples() {
        File sd = stationsDir();
        File[] kids = sd.listFiles();
        if (kids == null) return false;
        for (File station : kids) {
            File[] series = station.listFiles();
            if (series == null) continue;
            for (File f : series) {
                if (f.getName().startsWith("serie_")
                        && f.getName().endsWith(".bin")
                        && f.length() > 8) return true;
            }
        }
        return false;
    }

    public synchronized int totalSamples() {
        int total = 0;
        for (String st : stations()) total += totalSamples(st);
        return total;
    }

    public synchronized int totalSamples(String station) {
        int total = 0;
        for (int s = 0; s <= SERIES_PRESSURE; s++) total += load(station, s).n;
        return total;
    }

    // ---- Marcas de tiempo del historico de la estacion ----

    /**
     * La estacion guarda 168 posiciones horarias en hora local sin zona;
     * la posicion 167 es la hora local en curso al descargar. Se asume
     * que el reloj de la estacion coincide con la hora local del movil
     * (para eso esta "Sincronizar hora"). Cada posicion se convierte a
     * epoch UTC restando horas reales: en el cambio de otono la hora
     * repetida ocupa dos epoch distintos y en primavera la hora que no
     * existe simplemente no aparece.
     *
     * Cota del error posible (v2.3): si el firmware de la estacion
     * indexa su historico por hora de reloj local en vez de por horas
     * reales transcurridas, las muestras anteriores a un cambio de
     * hora dentro de la ventana de 7 dias podrian quedar desplazadas
     * como maximo 1 hora. Sin leer la hora de la estacion (formato de
     * lectura no verificado) no se puede distinguir; nunca es mas de
     * esa hora ni afecta a las muestras posteriores al cambio.
     */
    public static long[] historyEpochMinutes(long downloadedAtMillis, ZoneId zone, int hours) {
        ZonedDateTime z = ZonedDateTime.ofInstant(
                Instant.ofEpochMilli(downloadedAtMillis), zone)
                .truncatedTo(java.time.temporal.ChronoUnit.HOURS);
        long lastMin = z.toEpochSecond() / 60;
        long[] out = new long[hours];
        for (int i = 0; i < hours; i++) {
            out[i] = lastMin - (hours - 1 - i) * 60L;
        }
        return out;
    }

    // ---- Codificacion ----

    static byte[] encode(int series, Series s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('B'); out.write('A'); out.write('R'); out.write('2');
        out.write(FORMAT_V2); out.write(series);
        out.write(s.n > 0 && s.hist[0] ? 1 : 0); out.write(0);
        if (s.n == 0) {
            s.lastCrc = 0;
            return out.toByteArray();
        }
        ByteArrayOutputStream first = new ByteArrayOutputStream();
        writeInt32(first, (int) s.tMin[0]);
        writeInt16(first, s.a[0]);
        writeInt16(first, s.b[0]);
        byte[] fb = first.toByteArray();
        int crc = crc8(0, fb, 0, fb.length);
        out.write(fb, 0, fb.length);
        out.write(crc);
        for (int i = 1; i < s.n; i++) {
            ByteArrayOutputStream rec = new ByteArrayOutputStream();
            writeUvarint(rec, (s.tMin[i] - s.tMin[i - 1]) * 2 + (s.hist[i] ? 1 : 0));
            writeZigzag(rec, s.a[i] - s.a[i - 1]);
            writeZigzag(rec, s.b[i] - s.b[i - 1]);
            byte[] rb = rec.toByteArray();
            crc = crc8(crc, rb, 0, rb.length);
            out.write(rb, 0, rb.length);
            out.write(crc);
        }
        s.lastCrc = crc;
        return out.toByteArray();
    }

    static Decoded decode(byte[] data, int series) {
        Decoded d = new Decoded();
        Series s = d.series;
        if (data.length < 8 || data[0] != 'B' || data[1] != 'A'
                || data[2] != 'R' || data[3] != '2') {
            d.problem = "cabecera no reconocida";
            return d;
        }
        int version = data[4] & 0xFF;
        if (version != 1 && version != FORMAT_V2) {
            d.problem = "version de formato desconocida: " + version;
            return d;
        }
        if ((data[5] & 0xFF) != series) {
            d.problem = "la cabecera dice serie " + (data[5] & 0xFF)
                    + " y el fichero es la " + series;
            return d;
        }
        d.headerOk = true;
        s.formatVersion = version;
        int[] pos = {8};
        if (data.length == 8) return d;
        try {
            int firstStart = pos[0];
            long t = readInt32(data, pos);
            int a = readInt16(data, pos);
            int b = readUint16(data, pos);
            int crc = 0;
            if (version == FORMAT_V2) {
                if (pos[0] >= data.length) throw new IndexOutOfBoundsException();
                int stored = data[pos[0]++] & 0xFF;
                crc = crc8(0, data, firstStart, 8);
                if (stored != crc) {
                    d.discardedBytes = data.length - firstStart;
                    d.problem = "CRC de la primera muestra incorrecto";
                    return d;
                }
            }
            if (!plausible(series, a, b)) {
                d.discardedBytes = data.length - firstStart;
                d.problem = "primera muestra con valores imposibles";
                return d;
            }
            s.ensure(1024);
            s.tMin[0] = t; s.a[0] = a; s.b[0] = b;
            s.hist[0] = (data[6] & 1) == 1; s.n = 1;
            s.lastCrc = crc;
            while (pos[0] < data.length) {
                int save = pos[0];
                try {
                    long delta = readUvarint(data, pos);
                    int da = readZigzag(data, pos);
                    int db = readZigzag(data, pos);
                    int recCrc = crc;
                    if (version == FORMAT_V2) {
                        if (pos[0] >= data.length) {
                            throw new IndexOutOfBoundsException();
                        }
                        int stored = data[pos[0]] & 0xFF;
                        recCrc = crc8(crc, data, save, pos[0] - save);
                        pos[0]++;
                        if (stored != recCrc) {
                            d.discardedBytes = data.length - save;
                            d.problem = "CRC incorrecto en el registro "
                                    + s.n + " (cola corrupta)";
                            break;
                        }
                    }
                    long deltaMin = delta / 2;
                    long nt = t + deltaMin;
                    int na = a + da;
                    int nb = b + db;
                    if (deltaMin <= 0 || deltaMin > 60L * 24 * 366 * 10
                            || !plausible(series, na, nb)) {
                        d.discardedBytes = data.length - save;
                        d.problem = "registro " + s.n + " con valores imposibles";
                        break;
                    }
                    t = nt; a = na; b = nb; crc = recCrc;
                    s.ensure(s.n + 1);
                    s.tMin[s.n] = t; s.a[s.n] = a; s.b[s.n] = b;
                    s.hist[s.n] = (delta & 1) == 1;
                    s.n++;
                    s.lastCrc = crc;
                } catch (IndexOutOfBoundsException e) {
                    d.discardedBytes = data.length - save;
                    d.problem = "registro final truncado (corte a mitad de escritura)";
                    break;
                }
            }
        } catch (IndexOutOfBoundsException e) {
            d.discardedBytes = data.length - 8;
            d.problem = "primera muestra truncada";
            s.n = 0;
        }
        return d;
    }

    private static boolean plausible(int series, int a, int b) {
        if (series == SERIES_PRESSURE) {
            return a == NO_PRESSURE || (a >= 2000 && a <= 13000);
        }
        boolean tempOk = a == NO_TEMP || (a >= -1500 && a <= 1500);
        boolean humOk = b == NO_HUM || (b >= 0 && b <= 100);
        return tempOk && humOk;
    }

    /** CRC8 (polinomio 0x07) encadenado: entra el CRC anterior. */
    static int crc8(int crc, byte[] data, int off, int len) {
        int c = crc & 0xFF;
        for (int i = off; i < off + len; i++) {
            c ^= data[i] & 0xFF;
            for (int bit = 0; bit < 8; bit++) {
                c = (c & 0x80) != 0 ? ((c << 1) ^ 0x07) & 0xFF : (c << 1) & 0xFF;
            }
        }
        return c;
    }

    private static void writeInt32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF); out.write((v >> 24) & 0xFF);
    }

    private static void writeInt16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >> 8) & 0xFF);
    }

    private static int readInt32(byte[] d, int[] pos) {
        if (pos[0] + 4 > d.length) throw new IndexOutOfBoundsException();
        int v = (d[pos[0]] & 0xFF) | ((d[pos[0] + 1] & 0xFF) << 8)
                | ((d[pos[0] + 2] & 0xFF) << 16) | ((d[pos[0] + 3] & 0xFF) << 24);
        pos[0] += 4;
        return v;
    }

    private static int readInt16(byte[] d, int[] pos) {
        if (pos[0] + 2 > d.length) throw new IndexOutOfBoundsException();
        int v = (short) ((d[pos[0]] & 0xFF) | ((d[pos[0] + 1] & 0xFF) << 8));
        pos[0] += 2;
        return v;
    }

    private static int readUint16(byte[] d, int[] pos) {
        if (pos[0] + 2 > d.length) throw new IndexOutOfBoundsException();
        int v = (d[pos[0]] & 0xFF) | ((d[pos[0] + 1] & 0xFF) << 8);
        pos[0] += 2;
        return v;
    }

    static void writeUvarint(ByteArrayOutputStream out, long v) {
        while (true) {
            int bits = (int) (v & 0x7F);
            v >>>= 7;
            if (v == 0) {
                out.write(bits);
                return;
            }
            out.write(bits | 0x80);
        }
    }

    static void writeZigzag(ByteArrayOutputStream out, int v) {
        writeUvarint(out, ((long) (v << 1) ^ (v >> 31)) & 0xFFFFFFFFL);
    }

    private static long readUvarint(byte[] d, int[] pos) {
        long v = 0;
        int shift = 0;
        while (true) {
            if (pos[0] >= d.length) throw new IndexOutOfBoundsException();
            int bits = d[pos[0]++] & 0xFF;
            v |= (long) (bits & 0x7F) << shift;
            if ((bits & 0x80) == 0) return v;
            shift += 7;
            if (shift > 63) throw new IndexOutOfBoundsException();
        }
    }

    private static int readZigzag(byte[] d, int[] pos) {
        long v = readUvarint(d, pos);
        return (int) ((v >>> 1) ^ -(v & 1));
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        in.close();
        return out.toByteArray();
    }

    /**
     * Escritura atomica con fsync: temporal en el mismo directorio,
     * fsync del temporal, renombrado y fsync del directorio. Si el
     * renombrado falla se lanza excepcion y el fichero anterior queda
     * intacto (nunca se sobrescribe directamente).
     */
    static void writeAtomic(File f, byte[] data) throws Exception {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, f.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(data);
            out.getFD().sync();
        } finally {
            out.close();
        }
        if (!tmp.renameTo(f)) {
            throw new java.io.IOException("no se pudo renombrar " + tmp.getName()
                    + " sobre " + f.getName());
        }
        syncDir(parent);
    }

    private static void syncDir(File dirFile) {
        if (dirFile == null) return;
        try {
            FileInputStream in = new FileInputStream(dirFile);
            try {
                in.getFD().sync();
            } finally {
                in.close();
            }
        } catch (Exception ignored) {
            // Algunos sistemas de ficheros no permiten fsync de directorio;
            // el renombrado ya es atomico y el contenido iba con fsync.
        }
    }
}
