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
    // M4: cotas del archivo en disco, coherentes con las de
    // copia: una serie no puede crecer hasta no ser exportable
    // ni un fichero plantado/corrupto puede tumbar la app al
    // leerlo entero en memoria.
    private static final long MAX_SERIES_BYTES =
            MAX_BACKUP_ENTRY_BYTES;
    private static final long MAX_JOURNAL_BYTES = 64L * 1024;
    private static final int MAX_SERIES_SAMPLES = MAX_BACKUP_SAMPLES;
    private static final int MAX_VERIFY_SAMPLES = 4000000;
    private static final int MAX_CACHE_SERIES = 64;
    private static final int MAX_STATION_DIRS = 64;
    // Respaldos previos que se conservan tras sustituir (v4.1): el
    // mas reciente y uno mas, nunca una pila sin limite.
    private static final int MAX_ASIDES_KEPT = 2;
    // v4.6: hueco maximo entre muestras consecutivas. Antes el
    // decodificador rechazaba >10 anos pero el codificador lo
    // escribia igual: perdida silenciosa al reiniciar y ZIP que la
    // propia app rechazaba. Ahora codificar y decodificar comparten
    // el mismo limite (200 anos) y codificar valida antes de escribir.
    static final long MAX_DELTA_MIN = 60L * 24 * 366 * 200;
    // Un solo cerrojo para todas las instancias del proceso (v4.6):
    // dos Archive sobre el mismo directorio no pueden entrelazar
    // escrituras aunque la UI cree otro.
    // v4.7: cerrojo global DE PROCESO de verdad (antes declarado y
    // sin usar): Fusionar de una instancia recreada no se entrelaza
    // con Sustituir/exportar de la anterior. Reentrante porque los
    // metodos publicos se llaman entre si.
    private static final java.util.concurrent.locks.ReentrantLock
            GLOBAL_LOCK =
            new java.util.concurrent.locks.ReentrantLock();
    // Ultimo respaldo creado en este proceso: la poda nunca lo
    // borra recien creado aunque el reloj haya retrocedido y su
    // nombre parezca el mas antiguo (v4.7). Solo el ultimo: los
    // anteriores si se podan con normalidad.
    private static volatile String LAST_CREATED_ASIDE = null;
    private static final java.util.concurrent.atomic.AtomicLong
            DATA_GENERATION = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong
            TMP_COUNTER = new java.util.concurrent.atomic.AtomicLong();

    public static class Series {
        public long[] tMin = new long[0];
        public int[] a = new int[0];
        public int[] b = new int[0];
        public boolean[] hist = new boolean[0];
        public int n = 0;
        int lastCrc = 0;
        int formatVersion = FORMAT_V2;

        void ensure(int cap) {
            if (cap > MAX_SERIES_SAMPLES) {
                throw new IllegalStateException(
                        "serie demasiado grande");
            }
            if (tMin.length >= cap) return;
            int grown = tMin.length > MAX_SERIES_SAMPLES / 2
                    ? MAX_SERIES_SAMPLES : tMin.length * 2;
            int c = Math.min(MAX_SERIES_SAMPLES,
                    Math.max(cap, Math.max(16, grown)));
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
    private final Map<String, Series> cache =
            new java.util.LinkedHashMap<String, Series>();

    /** Cache acotada (M4): al pasar de MAX_CACHE_SERIES se
     *  sueltan las series mas antiguas que no sean de la
     *  estacion actual; en disco siguen enteras. */
    private void cachePut(String key, Series s) {
        cache.remove(key);
        cache.put(key, s);
        while (cache.size() > MAX_CACHE_SERIES) {
            String evict = null;
            for (String k : cache.keySet()) {
                if (!k.startsWith(currentStation + "/")) {
                    evict = k;
                    break;
                }
            }
            if (evict == null) break;
            cache.remove(evict);
        }
    }
    private final List<String> integrity = new ArrayList<String>();

    /** Integridad acotada (v4.7, M5): ultimas 200 lineas. */
    private void addIntegrity(String line) {
        integrity.add(line);
        while (integrity.size() > 200) integrity.remove(0);
    }
    private String lastWriteError = null;
    // Respaldo previo pendiente de ofrecer/restaurar cuando una
    // sustitucion no pudo verificarse (v4.1). Null si no hay nada
    // pendiente: un respaldo antiguo a secas no resucita datos.
    private String pendingAside = null;
    // v4.7: cola de respaldos/restos pendientes de ofrecer, en
    // orden. Antes solo cabia uno: «Sustituir conservando» con un
    // respaldo ya pendiente dejaba los restos huerfanos, no
    // ofrecibles y podables. pendingAside es la cabeza de la cola.
    private final List<String> pendingAsides =
            new ArrayList<String>();
    // v4.6: series que no se pudieron leer/reparar sin riesgo. No se
    // cachea un vacio que luego sobrescriba el fichero: fusionar o
    // editar esas series se rechaza hasta resolverlo.
    private final java.util.Map<String, String> loadProblems =
            new java.util.concurrent.ConcurrentHashMap<String, String>();
    // v4.6: recuperacion ambigua sin respaldo ofrecible (diario o
    // copia preparada sin respaldo): no queda varada ni se destruye
    // al sustituir; hay salida explicita (descartar verificando el
    // activo o sustituir conservando los restos).
    private boolean recoveryBlocked = false;
    private String recoveryMessage = null;
    private String lastWarning = null;

    /** Generacion de datos: cambia con cada escritura (v4.6). */
    public static long dataGeneration() { return DATA_GENERATION.get(); }
    static void bumpGeneration() { DATA_GENERATION.incrementAndGet(); }
    /** Aviso veraz no fatal (p. ej. diario no borrado), o null. */
    public String lastWarning() {
        GLOBAL_LOCK.lock();
        try {
            return lastWarningLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private String lastWarningLocked() { return lastWarning; }
    public boolean recoveryBlocked() {
        GLOBAL_LOCK.lock();
        try {
            return recoveryBlockedLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private boolean recoveryBlockedLocked() {
        return recoveryBlocked;
    }
    public String recoveryMessage() {
        GLOBAL_LOCK.lock();
        try {
            return recoveryMessageLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private String recoveryMessageLocked() {
        return recoveryMessage;
    }
    /** Problemas de lectura que bloquean escribir una serie. */
    public java.util.Map<String, String> loadProblems() {
        GLOBAL_LOCK.lock();
        try {
            return loadProblemsLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private java.util.Map<String, String> loadProblemsLocked() {
        return new HashMap<String, String>(loadProblems);
    }

    public Archive(File dir) {
        this.dir = dir;
        GLOBAL_LOCK.lock();
        try {
            recoverInterruptedRestore();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    /** Cola de pendientes (copia), cabeza primero (v4.7). */
    public List<String> pendingRestoreBackups() {
        GLOBAL_LOCK.lock();
        try {
            return new ArrayList<String>(pendingAsides);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private void addPendingAside(String name) {
        if (name == null || name.length() == 0) return;
        if (!pendingAsides.contains(name)) pendingAsides.add(name);
        if (pendingAside == null) pendingAside = name;
    }

    private void setPendingAside(String name) {
        // Cabeza explicita (diario): va primera sin perder el resto.
        if (name == null) {
            pendingAside = pendingAsides.isEmpty()
                    ? null : pendingAsides.get(0);
            return;
        }
        pendingAsides.remove(name);
        pendingAsides.add(0, name);
        pendingAside = name;
    }

    private void removePendingAside(String name) {
        pendingAsides.remove(name);
        if (name != null && name.equals(pendingAside)) {
            pendingAside = pendingAsides.isEmpty()
                    ? null : pendingAsides.get(0);
        }
    }

    private void clearPendingAsides() {
        pendingAsides.clear();
        pendingAside = null;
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

    public void setCurrentStation(String key) {
        GLOBAL_LOCK.lock();
        try {
            setCurrentStationLocked(key);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private void setCurrentStationLocked(String key) {
        flush();
        currentStation = sanitizeStation(key);
    }

    public String currentStation() {
        GLOBAL_LOCK.lock();
        try {
            return currentStationLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private String currentStationLocked() {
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
    public List<String> stations() {
        GLOBAL_LOCK.lock();
        try {
            return stationsLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private List<String> stationsLocked() {
        List<String> out = new ArrayList<String>();
        File sd = stationsDir();
        File[] kids = sd.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (out.size() >= MAX_STATION_DIRS) break;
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
    public int migrateLegacy(String targetStation) {
        GLOBAL_LOCK.lock();
        try {
            return migrateLegacyLocked(targetStation);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private int migrateLegacyLocked(String targetStation) {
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
                    addIntegrity("Migracion de serie_" + s + ".bin no "
                            + "verificada (" + d.problem + "); fichero "
                            + "original conservado sin borrar");
                    continue;
                }
                if (d.series.n > 0) {
                    MergeResult r = mergeSeriesWithReport(
                            target, s, d.series, false);
                    if (r.conflicts > 0) {
                        // v4.6: valores del original perdieron por
                        // conflicto: el original NO se borra.
                        addIntegrity("Migracion de serie_" + s
                                + ".bin con " + r.conflicts
                                + " conflictos; fichero original "
                                + "conservado sin borrar");
                        continue;
                    }
                    if (!r.written) {
                        addIntegrity("Migracion de serie_" + s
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
                // v4.6: cotejar marcas Y valores, no solo contar:
                // cada dato real del original debe estar en destino
                // con su mismo valor (un centinela original puede
                // quedar completado por el destino).
                boolean valuesOk = check.headerOk
                        && check.discardedBytes == 0;
                if (valuesOk) {
                    int bMiss = s == SERIES_PRESSURE ? 65535 : NO_HUM;
                    for (int i = 0; i < d.series.n && valuesOk; i++) {
                        int at = Arrays.binarySearch(
                                check.series.tMin, 0,
                                check.series.n, d.series.tMin[i]);
                        if (at < 0
                                || (d.series.a[i] != NO_TEMP
                                    && check.series.a[at]
                                            != d.series.a[i])
                                || (d.series.b[i] != bMiss
                                    && check.series.b[at]
                                            != d.series.b[i])) {
                            valuesOk = false;
                        }
                    }
                }
                if (!valuesOk) {
                    addIntegrity("Migracion de serie_" + s + ".bin no "
                            + "verificada en destino; fichero original "
                            + "conservado sin borrar");
                    continue;
                }
                if (!legacy.delete()) {
                    addIntegrity("Migracion de serie_" + s + ".bin "
                            + "verificada, pero no se pudo borrar el "
                            + "original; se conserva");
                    continue;
                }
                // El temporal heredado no se borra a ciegas (v4.6):
                // puede ser la unica copia de otra escritura.
                moved++;
            } catch (Exception e) {
                addIntegrity("Migracion de serie_" + s + ".bin fallida: "
                        + e.getMessage() + " (fichero conservado)");
            }
        }
        if (moved > 0) {
            addIntegrity("Archivo anterior migrado a la estacion \""
                    + target + "\" (" + moved + " series)");
        }
        return moved;
    }

    // ---------------- Integridad ----------------

    public List<String> integrityReport() {
        GLOBAL_LOCK.lock();
        try {
            return integrityReportLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private List<String> integrityReportLocked() {
        return new ArrayList<String>(integrity);
    }

    public String lastWriteError() {
        GLOBAL_LOCK.lock();
        try {
            return lastWriteErrorLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private String lastWriteErrorLocked() {
        return lastWriteError;
    }

    /** Verifica (y repara) todas las series de todas las estaciones. */
    public List<String> verifyAll() {
        GLOBAL_LOCK.lock();
        try {
            return verifyAllLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private List<String> verifyAllLocked() {
        for (String st : stations()) {
            for (int s = 0; s <= SERIES_PRESSURE; s++) {
                if (fileFor(st, s).exists()) load(st, s);
            }
        }
        return integrityReport();
    }

    // ---------------- Carga ----------------

    public Series load(int series) {
        GLOBAL_LOCK.lock();
        try {
            return loadLocked(series);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private Series loadLocked(int series) {
        return load(currentStation, series);
    }

    public Series load(String station, int series) {
        GLOBAL_LOCK.lock();
        try {
            return loadLocked(station, series);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private Series loadLocked(String station, int series) {
        if (series < 0 || series > SERIES_PRESSURE) {
            return new Series();
        }
        station = sanitizeStation(station);
        String key = station + "/" + series;
        Series s = cache.get(key);
        if (s != null) return s;
        s = new Series();
        File f = fileFor(station, series);
        recoverTmp(f, station, series);
        if (f.exists()) {
            try {
                byte[] raw = readAll(f);
                Decoded d = decode(raw, series);
                if (!d.headerOk) {
                    File aside = new File(f.getParentFile(),
                            f.getName() + ".corrupto-"
                                    + System.currentTimeMillis());
                    boolean movedAside = f.renameTo(aside);
                    addIntegrity(station + " serie " + series
                            + ": cabecera invalida, fichero apartado como "
                            + aside.getName()
                            + (movedAside ? "" : " (renombrado fallido)")
                            + "; se empieza serie vacia sin borrar nada");
                    s = new Series();
                    if (!movedAside) {
                        // v4.6: no cachear un vacio que una fusion
                        // posterior escriba encima del corrupto.
                        loadProblems.put(key,
                                "cabecera invalida y no se pudo apartar");
                        return s;
                    }
                } else {
                    s = d.series;
                    if (d.discardedBytes > 0) {
                        addIntegrity(station + " serie " + series + ": "
                                + d.discardedBytes + " bytes de cola corrupta o "
                                + "truncada descartados (" + d.problem + "); "
                                + s.n + " muestras validas conservadas");
                        // v4.6: conservar el original entero apartado
                        // antes de reparar; si no se puede, no se
                        // cachea ni se sobrescribe nada.
                        File aside = new File(f.getParentFile(),
                                f.getName() + ".corrupto-"
                                        + System.currentTimeMillis());
                        try {
                            writeAtomic(aside, raw);
                            writeAtomic(f, encode(series, s));
                            bumpGeneration();
                        } catch (Exception repairFail) {
                            loadProblems.put(key,
                                    "cola corrupta y reparacion fallida: "
                                            + repairFail.getMessage());
                            addIntegrity(station + " serie " + series
                                    + ": reparacion no aplicada ("
                                    + repairFail.getMessage()
                                    + "); prefijo valido mostrado sin "
                                    + "cachear y sin sobrescribir");
                            return s;
                        }
                    }
                }
            } catch (Exception e) {
                // v4.6: fallo de lectura != serie vacia. No cachear:
                // una fusion posterior no debe sobrescribir a ciegas.
                addIntegrity(station + " serie " + series
                        + ": no se pudo leer (" + e.getMessage()
                        + "); no se cachea como vacia");
                loadProblems.put(key, "no se pudo leer: "
                        + e.getMessage());
                return new Series();
            }
        }
        loadProblems.remove(key);
        cachePut(key, s);
        return s;
    }

    /** Temporal de una reescritura interrumpida (v4.6): nunca se
     *  borra si puede ser la unica copia util. Si el principal falta
     *  o esta corrupto y el temporal decodifica limpio, se adopta
     *  apartando el principal; en cualquier otro caso el temporal
     *  se conserva como .interrumpido-<instante>. */
    private void recoverTmp(File f, String station, int series) {
        File parent = f.getParentFile();
        if (parent == null || !parent.isDirectory()) return;
        File[] kids = parent.listFiles();
        if (kids == null) return;
        for (File tmp : kids) {
            String name = tmp.getName();
            if (!name.startsWith(f.getName() + ".tmp")) continue;
            try {
                Decoded d = decode(readAll(tmp), series);
                boolean tmpClean = d.headerOk && d.discardedBytes == 0;
                boolean mainUsable = false;
                if (f.exists()) {
                    Decoded dm = decode(readAll(f), series);
                    mainUsable = dm.headerOk && dm.discardedBytes == 0;
                }
                if (tmpClean && !mainUsable) {
                    if (f.exists()) {
                        File aside = new File(parent, f.getName()
                                + ".corrupto-"
                                + System.currentTimeMillis());
                        if (!f.renameTo(aside)) {
                            addIntegrity(station + " serie " + series
                                    + ": temporal limpio conservado, "
                                    + "no se pudo apartar el principal");
                            continue;
                        }
                    }
                    if (tmp.renameTo(f)) {
                        addIntegrity(station + " serie " + series
                                + ": recuperada de una escritura "
                                + "interrumpida");
                        bumpGeneration();
                        continue;
                    }
                }
                File kept = new File(parent, f.getName()
                        + ".interrumpido-" + System.currentTimeMillis());
                if (tmp.renameTo(kept)) {
                    addIntegrity(station + " serie " + series
                            + ": temporal de escritura interrumpida "
                            + "conservado como " + kept.getName()
                            + " (no se borra: puede ser la unica copia)");
                }
            } catch (Exception e) {
                addIntegrity(station + " serie " + series
                        + ": temporal interrumpido conservado sin "
                        + "tocar (" + e.getMessage() + ")");
            }
        }
    }

    /** Serie archivada, para el visor. Desde la v3.2 solo contiene
     *  el valor horario de la memoria de la estacion (mas lo que ya
     *  hubiera guardado de versiones anteriores, que no se borra);
     *  las medidas instantaneas en vivo no se archivan. */
    public Series view(int series) {
        GLOBAL_LOCK.lock();
        try {
            return viewLocked(series);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private Series viewLocked(int series) {
        return view(currentStation, series);
    }

    public Series view(String station, int series) {
        GLOBAL_LOCK.lock();
        try {
            return viewLocked(station, series);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private Series viewLocked(String station, int series) {
        return load(sanitizeStation(station), series);
    }

    // ---------------- Escritura ----------------

    /**
     * Sin muestras pendientes desde la v3.2: lo instantaneo en vivo
     * no se archiva, solo se muestra. Se mantiene como no-op para
     * los llamantes del ciclo de vida; cada fusion de historico ya
     * escribe con fsync antes de dar las muestras por guardadas.
     */
    public void flush() { // no-op: sin cerrojo (v4.4)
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
        public int conflicts = 0;
        public int completed = 0;
        public int unchanged = 0;
        public int seriesOk = 0;
        public int seriesFailed = 0;
        public String firstError = null;
        /** Aviso si tras fusionar el archivo ya no es exportable. */
        public String warning = null;
        public boolean partial() { return seriesFailed > 0; }
    }

    /**
     * Fusiona muestras sin duplicar: clave = minuto epoch UTC. Regla
     * del usuario (v3.1) para el historico de la estacion: al intentar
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
    public int merge(int series, long[] t, int[] a, int[] b,
                                  boolean hist, boolean overwrite) {
        GLOBAL_LOCK.lock();
        try {
            return mergeLocked(series, t, a, b, hist, overwrite);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private int mergeLocked(int series, long[] t, int[] a, int[] b,
                                  boolean hist, boolean overwrite) {
        return merge(currentStation, series, t, a, b, hist, overwrite);
    }

    public int merge(String station, int series, long[] t,
                                  int[] a, int[] b, boolean hist,
                                  boolean overwrite) {
        GLOBAL_LOCK.lock();
        try {
            return mergeLocked(station, series, t, a, b, hist, overwrite);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private static Series seriesFromArrays(long[] t, int[] a,
                                           int[] b, boolean hist) {
        if (t == null || a == null || b == null
                || a.length != t.length || b.length != t.length
                || t.length > MAX_SERIES_SAMPLES) return null;
        Series in = new Series();
        in.ensure(Math.max(1, t.length));
        for (int i = 0; i < t.length; i++) {
            in.tMin[i] = t[i]; in.a[i] = a[i]; in.b[i] = b[i];
            in.hist[i] = hist;
        }
        in.n = t.length;
        return in;
    }

    private int mergeLocked(String station, int series, long[] t,
                                  int[] a, int[] b, boolean hist,
                                  boolean overwrite) {
        Series in = seriesFromArrays(t, a, b, hist);
        if (in == null) {
            lastWriteError = "muestras entrantes no validas";
            return 0;
        }
        return mergeSeries(station, series, in, overwrite);
    }

    /** Como merge, pero con el detalle de conflictos descartados. */
    public MergeResult mergeWithReport(int series, long[] t,
                                                    int[] a, int[] b,
                                                    boolean hist,
                                                    boolean overwrite) {
        GLOBAL_LOCK.lock();
        try {
            return mergeWithReportLocked(series, t, a, b, hist, overwrite);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private MergeResult mergeWithReportLocked(int series, long[] t,
                                                    int[] a, int[] b,
                                                    boolean hist,
                                                    boolean overwrite) {
        Series in = seriesFromArrays(t, a, b, hist);
        if (in == null) {
            MergeResult bad = new MergeResult();
            bad.written = false;
            bad.error = "muestras entrantes no validas";
            lastWriteError = bad.error;
            return bad;
        }
        return mergeSeriesWithReport(currentStation, series, in, overwrite);
    }

    /** Fusiona una serie entera conservando el flag historico por muestra. */
    public int mergeSeries(String station, int series,
                                        Series in, boolean overwrite) {
        GLOBAL_LOCK.lock();
        try {
            return mergeSeriesLocked(station, series, in, overwrite);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private int mergeSeriesLocked(String station, int series,
                                        Series in, boolean overwrite) {
        return mergeSeriesWithReport(station, series, in, overwrite).added;
    }

    public MergeResult mergeSeriesWithReport(String station,
                                        int series, Series in,
                                        boolean overwrite) {
        GLOBAL_LOCK.lock();
        try {
            return mergeSeriesWithReportLocked(station, series, in, overwrite);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private MergeResult mergeSeriesWithReportLocked(String station,
                                        int series, Series in,
                                        boolean overwrite) {
        MergeResult result = new MergeResult();
        station = sanitizeStation(station);
        // M4: validar antes de copiar/fusionar nada.
        String invalid = validateIncoming(series, in);
        if (invalid != null) {
            result.written = false;
            result.error = invalid;
            lastWriteError = invalid;
            return result;
        }
        Series s = load(station, series);
        if ((long) s.n + in.n > MAX_SERIES_SAMPLES
                && countNewTimestamps(s, in)
                        > MAX_SERIES_SAMPLES - s.n) {
            result.written = false;
            result.error = "la serie superaria el maximo de "
                    + MAX_SERIES_SAMPLES + " muestras; no se ha "
                    + "fusionado nada de esta serie";
            lastWriteError = result.error;
            addIntegrity(lastWriteError);
            return result;
        }
        if (loadProblems.containsKey(station + "/" + series)) {
            result.written = false;
            result.error = "serie no legible sin riesgo ("
                    + loadProblems.get(station + "/" + series)
                    + "); no se sobrescribe";
            lastWriteError = result.error;
            return result;
        }
        Series out;
        try {
            out = computeMerge(series, s, in, overwrite, result);
        } catch (IllegalStateException tooBig) {
            result.written = false;
            result.error = tooBig.getMessage();
            result.added = 0;
            result.addedWithData = 0;
            result.completed = 0;
            lastWriteError = result.error;
            return result;
        }
        out.formatVersion = FORMAT_V2;
        try {
            writeAtomic(fileFor(station, series), encode(series, out));
            cachePut(station + "/" + series, out);
            loadProblems.remove(station + "/" + series);
            bumpGeneration();
            lastWriteError = null;
        } catch (Exception e) {
            lastWriteError = "No se pudo guardar la serie " + series + " de "
                    + station + ": " + e.getMessage();
            addIntegrity(lastWriteError);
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

    private static String validateIncoming(int series, Series in) {
        if (series < 0 || series > SERIES_PRESSURE) {
            return "serie fuera de rango: " + series;
        }
        if (in == null || in.n < 0 || in.n > MAX_SERIES_SAMPLES
                || in.tMin == null || in.a == null || in.b == null
                || in.hist == null || in.n > in.tMin.length
                || in.n > in.a.length || in.n > in.b.length
                || in.n > in.hist.length) {
            return "muestras entrantes no validas o demasiadas";
        }
        for (int i = 0; i < in.n; i++) {
            if (!plausible(series, in.a[i], in.b[i])) {
                return "valor imposible en la serie " + series;
            }
        }
        return null;
    }

    /** Marcas entrantes que no estan ya en la serie. */
    private static long countNewTimestamps(Series existing,
                                           Series in) {
        long fresh = 0;
        long prev = Long.MIN_VALUE;
        long[] sorted = Arrays.copyOf(in.tMin, in.n);
        Arrays.sort(sorted);
        for (long t : sorted) {
            if (t == prev) continue;
            prev = t;
            if (Arrays.binarySearch(existing.tMin, 0,
                    existing.n, t) < 0) fresh++;
        }
        return fresh;
    }

    /** Fusion pura en memoria, sin tocar disco (v4.4): permite
     *  preparar todas las series y decidir antes de escribir
     *  ninguna (vinculacion todo o nada). */
    private static Series computeMerge(int series, Series s, Series in,
                                       boolean overwrite,
                                       MergeResult result) {
        Integer[] order = new Integer[in.n];
        for (int i = 0; i < in.n; i++) order[i] = i;
        final Series fin = in;
        Arrays.sort(order, new java.util.Comparator<Integer>() {
            public int compare(Integer x, Integer y) {
                return Long.compare(fin.tMin[x], fin.tMin[y]);
            }
        });
        Series out = new Series();
        out.ensure((int) Math.min(MAX_SERIES_SAMPLES,
                (long) s.n + in.n));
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
                // Duplicado entrante: gana el dato real, nunca un
                // centinela tardio pisa un valor. Sin copiar la
                // serie por duplicado (M4: era O(n^2)).
                int inA = in.a[k], inB = in.b[k];
                boolean inHist = in.hist[k];
                while (j < order.length
                        && in.tMin[order[j]] == in.tMin[k]) {
                    int dup = order[j++];
                    int bM = series == SERIES_PRESSURE ? 65535 : NO_HUM;
                    inA = pick(inA, in.a[dup], false, NO_TEMP);
                    inB = pick(inB, in.b[dup], false, bM);
                    inHist = inHist && in.hist[dup];
                }
                tt = in.tMin[k]; aa = inA; bb = inB; hh = inHist;
                result.added++;
                int bMissNew = series == SERIES_PRESSURE ? 65535 : NO_HUM;
                if (aa != NO_TEMP || bb != bMissNew) result.addedWithData++;
            } else {
                int k = order[j++];
                int inA = in.a[k], inB = in.b[k];
                boolean inHist = in.hist[k];
                while (j < order.length
                        && in.tMin[order[j]] == in.tMin[k]) {
                    int dup = order[j++];
                    int bM = series == SERIES_PRESSURE ? 65535 : NO_HUM;
                    inA = pick(inA, in.a[dup], false, NO_TEMP);
                    inB = pick(inB, in.b[dup], false, bM);
                    inHist = inHist && in.hist[dup];
                }
                tt = s.tMin[i];
                int bMissing = series == SERIES_PRESSURE ? 65535 : NO_HUM;
                // Conflicto (v3.1): ambos valores reales y distintos
                // en algun campo. Se respeta el guardado y el
                // entrante se descarta. Un centinela entrante frente
                // a un valor guardado no cuenta como conflicto: es
                // simplemente "sin dato" en la estacion.
                boolean conflict =
                        (s.a[i] != NO_TEMP && inA != NO_TEMP
                                && s.a[i] != inA)
                        || (s.b[i] != bMissing && inB != bMissing
                                && s.b[i] != inB);
                if (conflict && !overwrite) result.conflicts++;
                boolean completes =
                        (s.a[i] == NO_TEMP && inA != NO_TEMP)
                        || (s.b[i] == bMissing && inB != bMissing);
                if (completes && !overwrite) result.completed++;
                // Ya estaba igual (v3.3): el entrante trae valor y no
                // aporta nada nuevo ni choca con el archivo.
                boolean incomingHasData = inA != NO_TEMP
                        || inB != bMissing;
                if (!overwrite && incomingHasData && !conflict
                        && !completes) {
                    result.unchanged++;
                }
                aa = pick(s.a[i], inA, overwrite, NO_TEMP);
                bb = pick(s.b[i], inB, overwrite, bMissing);
                hh = s.hist[i] && inHist;
                i++;
            }
            if (out.n > 0 && out.tMin[out.n - 1] == tt) {
                out.a[out.n - 1] = pick(out.a[out.n - 1], aa, overwrite, NO_TEMP);
                out.b[out.n - 1] = pick(out.b[out.n - 1], bb, overwrite,
                        series == SERIES_PRESSURE ? 65535 : NO_HUM);
                continue;
            }
            if (out.n >= MAX_SERIES_SAMPLES) {
                throw new IllegalStateException(
                        "serie demasiado grande");
            }
            out.tMin[out.n] = tt; out.a[out.n] = aa; out.b[out.n] = bb;
            out.hist[out.n] = hh; out.n++;
        }
        return out;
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
    public EditResult editPoint(String station, int series,
                                             long tMin, int newA, int newB) {
        GLOBAL_LOCK.lock();
        try {
            return editPointLocked(station, series, tMin, newA, newB);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private EditResult editPointLocked(String station, int series,
                                             long tMin, int newA, int newB) {
        EditResult r = new EditResult();
        station = sanitizeStation(station);
        if (series < 0 || series > SERIES_PRESSURE
                || !plausible(series, newA, newB)) {
            lastWriteError = "valor de editor no valido";
            return r;
        }
        Series s = load(station, series);
        if (loadProblems.containsKey(station + "/" + series)) {
            lastWriteError = "serie no legible sin riesgo; "
                    + "no se edita encima";
            return r;
        }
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
    public EditResult deletePoint(String station, int series,
                                               long tMin) {
        GLOBAL_LOCK.lock();
        try {
            return deletePointLocked(station, series, tMin);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private EditResult deletePointLocked(String station, int series,
                                               long tMin) {
        EditResult r = new EditResult();
        station = sanitizeStation(station);
        Series s = load(station, series);
        if (loadProblems.containsKey(station + "/" + series)) {
            lastWriteError = "serie no legible sin riesgo; "
                    + "no se borra encima";
            return r;
        }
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
            cachePut(station + "/" + series, out);
            loadProblems.remove(station + "/" + series);
            bumpGeneration();
            lastWriteError = null;
            return true;
        } catch (Exception e) {
            lastWriteError = "No se pudo guardar la serie " + series
                    + " de " + station + ": " + e.getMessage();
            addIntegrity(lastWriteError);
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

    public int exportCsv(java.io.OutputStream out, ZoneId zone,
                                      Map<String, String> stationNames,
                                      Map<Integer, String> sensorNames)
            throws Exception {
        return exportCsvLocked(out, zone, stationNames, sensorNames);
    }

    private int exportCsvLocked(java.io.OutputStream out, ZoneId zone,
                                      Map<String, String> stationNames,
                                      Map<Integer, String> sensorNames)
            throws Exception {
        return exportCsv(out, zone, stationNames, sensorNames, null);
    }

    /** Foto coherente del archivo para exportar (v4.6): series,
     *  recuento de ESA foto y ficheros corruptos/interrumpidos que
     *  quedarian fuera, para no anunciar exito omitiendolos. */
    public static class Snapshot {
        public final Map<String, Series[]> series =
                new HashMap<String, Series[]>();
        public final List<String> corruptOmitted =
                new ArrayList<String>();
        public long samples = 0;
        public int stationsWithData = 0;
        public String warning() {
            if (corruptOmitted.isEmpty()) return null;
            return "Ojo: " + corruptOmitted.size()
                    + " elemento(s) NO van en la exportacion "
                    + "(corruptos, interrumpidos, respaldo pendiente, "
                    + "copia preparada, diario, restos o legado) y se "
                    + "conservan en la app: "
                    + corruptOmitted;
        }
    }

    /** Resultado de exportar, con el recuento de la foto (v4.6). */
    public static class ExportResult {
        public int series = 0;
        public long samples = 0;
        public int rows = 0;
        public String warning = null;
    }

    /** Ficheros apartados que una exportacion no incluye. */
    public List<String> corruptFiles() {
        GLOBAL_LOCK.lock();
        try {
            return corruptFilesLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private List<String> corruptFilesLocked() {
        return omittedFromExport();
    }

    /**
     * Todo lo que una exportacion NO incluye (v4.7): antes solo se
     * avisaba de corruptos/interrumpidos dentro de estaciones/;
     * el respaldo pendiente, la copia preparada, el diario, los
     * restos de «Sustituir conservando» y el legado de la raiz
     * (serie_*.bin, historico_canal*.csv) se omitian en silencio y
     * el usuario podia creer que la copia era completa.
     */
    public List<String> omittedFromExport() {
        GLOBAL_LOCK.lock();
        try {
            return omittedFromExportLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private List<String> omittedFromExportLocked() {
        // M4: lista acotada; miles de ficheros apartados no
        // inflan el aviso ni el manifiesto.
        final int maxListed = 200;
        int[] omittedTotal = {0};
        List<String> out = new ArrayList<String>();
        File sd = stationsDir();
        File[] stations = sd.listFiles();
        if (stations != null) {
            for (File st : stations) {
                File[] kids = st.listFiles();
                if (kids == null) continue;
                for (File k : kids) {
                    String n = k.getName();
                    if (!n.matches("serie_[0-9]{1,2}\\.bin")) {
                        omittedTotal[0]++;
                        if (out.size() < maxListed) {
                            out.add(shortName(st.getName()
                                    + "/" + n));
                        }
                    }
                }
            }
        }
        File[] root = dir.listFiles();
        if (root != null) {
            for (File k : root) {
                String n = k.getName();
                if ("estaciones".equals(n)) continue;
                String why;
                if (pendingAsides.contains(n)) {
                    why = "respaldo/restos pendiente de ofrecer";
                } else if (n.startsWith("respaldo_previo_")) {
                    why = new File(k, "restos").isDirectory()
                            ? "restos de una sustitucion conservados"
                            : "respaldo anterior apartado";
                } else if ("restauracion_en_curso".equals(n)) {
                    why = "copia preparada de una sustitucion";
                } else if ("restauracion.txt".equals(n)) {
                    why = "diario de restauracion";
                } else if (n.matches("serie_[0-9]{1,2}\\.bin.*")) {
                    why = "legado sin migrar";
                } else if (n.startsWith("historico_canal")
                        && n.contains(".csv")) {
                    why = "CSV legado v1 sin migrar";
                } else {
                    why = "no forma parte del archivo exportable";
                }
                omittedTotal[0]++;
                if (out.size() < maxListed) {
                    out.add(shortName(n) + " (" + why + ")");
                }
            }
        }
        for (Map.Entry<String, String> e : loadProblems.entrySet()) {
            omittedTotal[0]++;
            if (out.size() < maxListed) {
                out.add(shortName(e.getKey()) + " ("
                        + shortName(e.getValue()) + ")");
            }
        }
        Collections.sort(out);
        if (omittedTotal[0] > out.size()) {
            out.add("… y " + (omittedTotal[0] - out.size())
                    + " elemento(s) mas");
        }
        return out;
    }

    /** Nombre para dialogo/error/manifiesto, acotado (B7). */
    static String shortName(String name) {
        if (name == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 120; i++) {
            char c = name.charAt(i);
            sb.append(c < 0x20 || c == 0x7F ? ' ' : c);
        }
        return name.length() > 120
                ? sb.toString() + "…" : sb.toString();
    }

    /** Nombre de estacion del manifiesto, acotado (B7). */
    static String cleanStationName(String name) {
        if (name == null) return null;
        String t = shortName(name).trim();
        if (t.length() > 60) t = t.substring(0, 60).trim();
        return t.length() == 0 ? null : t;
    }

    /**
     * Foto coherente y acotada (M4): el cerrojo solo se tiene
     * mientras se copia; validar/escribir la exportacion va
     * fuera, para que un destino SAF lento no bloquee la UI
     * que pide series al archivo.
     */
    private Snapshot snapshotAll() throws Exception {
        GLOBAL_LOCK.lock();
        try {
            return snapshotAllLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private Snapshot snapshotAllLocked() throws Exception {
        Snapshot snap = new Snapshot();
        List<String> sts = stations();
        if (sts.size() > MAX_STATION_DIRS) {
            throw new Exception("el archivo tiene demasiadas "
                    + "estaciones; no se ha exportado nada");
        }
        for (String st : sts) {
            Series[] arr = new Series[SERIES_PRESSURE + 1];
            boolean has = false;
            for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
                Series loaded = load(st, ser);
                if (snap.samples + loaded.n > MAX_BACKUP_SAMPLES) {
                    throw new Exception("el archivo supera las "
                            + MAX_BACKUP_SAMPLES + " muestras que "
                            + "admite una exportacion; no se ha "
                            + "exportado nada");
                }
                arr[ser] = copyOf(loaded);
                snap.samples += arr[ser].n;
                if (arr[ser].n > 0) has = true;
            }
            if (has) snap.stationsWithData++;
            snap.series.put(st, arr);
        }
        snap.corruptOmitted.addAll(omittedFromExport());
        return snap;
    }

    /** Copia preparada y validada, aun sin abrir el destino (v4.6):
     *  validar ANTES de truncar el fichero SAF elegido. */
    public static class PreparedBackup {
        Snapshot snapshot;
        byte[] manifest;
        List<String> entryStations = new ArrayList<String>();
        List<Integer> entrySeries = new ArrayList<Integer>();
        public long samples = 0;
        public int seriesCount() { return entryStations.size(); }
        public String warning() { return snapshot.warning(); }
    }

    public PreparedBackup prepareBackup(
            Map<String, String> stationNames,
            ExportListener listener) throws Exception {
        // Sin cerrojo global: snapshotAll ya copia bajo cerrojo
        // y la validacion trabaja sobre la foto (M4).
        return prepareBackupLocked(stationNames, listener);
    }

    private PreparedBackup prepareBackupLocked(
            Map<String, String> stationNames,
            ExportListener listener) throws Exception {
        Snapshot snapshot = snapshotAll();
        List<String> sts = new ArrayList<String>(snapshot.series.keySet());
        Collections.sort(sts);
        StringBuilder man = new StringBuilder();
        man.append("copia-archivo-bar218hg\nversion=1\n");
        man.append("exportado=").append(System.currentTimeMillis()).append('\n');
        for (String st : sts) {
            String name = stationNames != null ? stationNames.get(st) : null;
            man.append("estacion ").append(st);
            String clean = cleanStationName(name);
            if (clean != null) {
                man.append(' ').append(clean);
            }
            man.append('\n');
        }
        if (snapshot.warning() != null) {
            String warn = snapshot.warning().replace('\n', ' ');
            if (warn.length() > 4000) warn = warn.substring(0, 4000);
            man.append("aviso ").append(warn).append('\n');
        }
        byte[] manifest = man.toString().getBytes("UTF-8");
        if (manifest.length > MAX_BACKUP_MANIFEST_BYTES) {
            throw new Exception("el manifiesto de la copia supera el "
                    + "limite admitido; no se ha exportado nada");
        }
        PreparedBackup prep = new PreparedBackup();
        prep.snapshot = snapshot;
        prep.manifest = manifest;
        prep.samples = snapshot.samples;
        long totalBytes = manifest.length;
        long totalSamples = 0;
        int validateTotal = sts.size() * (SERIES_PRESSURE + 1);
        int validateDone = 0;
        for (String st : sts) {
            for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
                checkExport(listener, "Comprobando la copia",
                        validateDone, validateTotal);
                validateDone++;
                Series v = snapshot.series.get(st)[ser];
                if (v.n == 0) continue;
                if (snapshot.stationsWithData > MAX_BACKUP_STATIONS) {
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
                byte[] encoded;
                try {
                    encoded = encode(ser, v);
                } catch (IllegalStateException bad) {
                    throw new Exception("una serie no se puede "
                            + "exportar sin perder datos: "
                            + bad.getMessage()
                            + "; no se ha exportado nada");
                }
                // Round-trip: lo exportado debe releerse identico.
                Decoded back = decode(encoded, ser);
                if (!back.headerOk || back.discardedBytes > 0
                        || !seriesEqual(v, back.series)) {
                    throw new Exception("una serie no verifica al "
                            + "releerla; no se ha exportado nada");
                }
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
                prep.entryStations.add(st);
                prep.entrySeries.add(ser);
            }
        }
        if (1 + prep.entryStations.size() > MAX_BACKUP_ENTRIES) {
            throw new Exception("el archivo tiene demasiadas series "
                    + "para una copia; no se ha exportado nada");
        }
        if (prep.entryStations.isEmpty() || totalSamples == 0) {
            throw new Exception("el historico esta vacio; "
                    + "no hay nada que exportar");
        }
        prep.samples = totalSamples;
        return prep;
    }

    public ExportResult exportPreparedBackup(PreparedBackup prep,
            java.io.OutputStream out,
            ExportListener listener) throws Exception {
        // M4: escribir el ZIP fuera del cerrojo global; la foto
        // ya es coherente y un destino lento no bloquea la UI.
        return exportPreparedBackupLocked(prep, out, listener);
    }

    private ExportResult exportPreparedBackupLocked(PreparedBackup prep,
            java.io.OutputStream out,
            ExportListener listener) throws Exception {
        checkExport(listener, "Exportando copia", 0,
                prep.entryStations.size());
        ZipOutputStream zip = new ZipOutputStream(out);
        zip.putNextEntry(new ZipEntry("manifiesto.txt"));
        zip.write(prep.manifest);
        zip.closeEntry();
        for (int i = 0; i < prep.entryStations.size(); i++) {
            checkExport(listener, "Exportando copia", i,
                    prep.entryStations.size());
            int ser = prep.entrySeries.get(i);
            Series v = prep.snapshot.series
                    .get(prep.entryStations.get(i))[ser];
            zip.putNextEntry(new ZipEntry("estaciones/"
                    + prep.entryStations.get(i) + "/serie_" + ser + ".bin"));
            zip.write(encode(ser, v));
            zip.closeEntry();
        }
        checkExport(listener, "Exportando copia",
                prep.entryStations.size(), prep.entryStations.size());
        zip.finish();
        zip.flush();
        ExportResult r = new ExportResult();
        r.series = prep.entryStations.size();
        r.samples = prep.samples;
        r.warning = prep.warning();
        return r;
    }

    /** CSV preparado (foto) antes de abrir el destino (v4.6). */
    public static class PreparedCsv {
        Snapshot snapshot;
        public long samples = 0;
        public String warning() { return snapshot.warning(); }
    }

    public PreparedCsv prepareCsv(ExportListener listener)
            throws Exception {
        return prepareCsvLocked(listener);
    }

    private PreparedCsv prepareCsvLocked(ExportListener listener)
            throws Exception {
        checkExport(listener, "Comprobando el CSV", 0, 1);
        PreparedCsv prep = new PreparedCsv();
        // M4: prepareCsv con los mismos topes que la copia
        // (snapshotAll acota muestras/estaciones); antes un
        // archivo enorme se copiaba entero sin limite.
        prep.snapshot = snapshotAll();
        if (prep.snapshot.stationsWithData > MAX_BACKUP_STATIONS) {
            throw new Exception("el archivo tiene mas de "
                    + MAX_BACKUP_STATIONS + " estaciones; no se "
                    + "ha exportado nada");
        }
        prep.samples = prep.snapshot.samples;
        if (prep.samples == 0 && prep.snapshot.corruptOmitted.isEmpty()) {
            throw new Exception("el historico esta vacio; "
                    + "no hay nada que exportar");
        }
        checkExport(listener, "Comprobando el CSV", 1, 1);
        return prep;
    }

    public ExportResult exportPreparedCsv(PreparedCsv prep,
            java.io.OutputStream out, ZoneId zone,
            Map<String, String> stationNames,
            Map<Integer, String> sensorNames,
            ExportListener listener) throws Exception {
        // M4: fuera del cerrojo global (foto ya coherente).
        return exportPreparedCsvLocked(prep, out, zone,
                stationNames, sensorNames, listener);
    }

    private ExportResult exportPreparedCsvLocked(PreparedCsv prep,
            java.io.OutputStream out, ZoneId zone,
            Map<String, String> stationNames,
            Map<Integer, String> sensorNames,
            ExportListener listener) throws Exception {
        java.io.BufferedWriter w = new java.io.BufferedWriter(
                new java.io.OutputStreamWriter(out, "UTF-8"));
        w.write("estacion,fecha_utc,fecha_local,serie,temperatura_c,humedad_pct,"
                + "presion_hpa,presion_corregida_hpa,origen\n");
        java.time.format.DateTimeFormatter fmt =
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
        int rows = 0;
        List<String> csvStations =
                new ArrayList<String>(prep.snapshot.series.keySet());
        Collections.sort(csvStations);
        int csvTotal = csvStations.size() * (SERIES_PRESSURE + 1);
        int csvDone = 0;
        for (String station : csvStations) {
            String stName = stationNames != null && stationNames.containsKey(station)
                    ? stationNames.get(station) : station;
            for (int s = 0; s <= SERIES_PRESSURE; s++) {
                checkExport(listener, "Exportando CSV", csvDone, csvTotal);
                csvDone++;
                Series v = prep.snapshot.series.get(station)[s];
                String name = s == SERIES_PRESSURE ? "presion"
                        : sensorNames != null && sensorNames.containsKey(s)
                          ? sensorNames.get(s)
                          : s == 0 ? "interior" : "canal" + s;
                for (int i = 0; i < v.n; i++) {
                    // v4.6: cancelacion tambien por filas, no solo
                    // por serie: una serie enorme no bloquea Cancelar.
                    if ((rows & 511) == 0) {
                        checkExport(listener, "Exportando CSV",
                                csvDone, csvTotal);
                    }
                    long tMin = Math.max(-100000000L,
                            Math.min(100000000L, v.tMin[i]));
                    Instant inst = Instant.ofEpochSecond(tMin * 60);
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
        ExportResult r = new ExportResult();
        r.rows = rows;
        r.samples = prep.samples;
        r.warning = prep.warning();
        return r;
    }

    public int exportCsv(java.io.OutputStream out, ZoneId zone,
                                      Map<String, String> stationNames,
                                      Map<Integer, String> sensorNames,
                                      ExportListener listener)
            throws Exception {
        return exportCsvLocked(out, zone, stationNames,
                sensorNames, listener);
    }

    private int exportCsvLocked(java.io.OutputStream out, ZoneId zone,
                                      Map<String, String> stationNames,
                                      Map<Integer, String> sensorNames,
                                      ExportListener listener)
            throws Exception {
        return exportPreparedCsv(prepareCsv(listener), out, zone,
                stationNames, sensorNames, listener).rows;
    }

    private static String csvCell(String s) {
        if (s == null) return "";
        String t = s.length() > 200 ? s.substring(0, 200) : s;
        int i = 0;
        while (i < t.length() && (t.charAt(i) == ' '
                || t.charAt(i) == '\t')) i++;
        if (i < t.length() && "=+-@\t\r|%".indexOf(t.charAt(i)) >= 0) {
            t = "'" + t;
        }
        if (t.contains(",") || t.contains("\"") || t.contains("\n")
                || t.contains("\r")) {
            return "\"" + t.replace("\"", "\"\"") + "\"";
        }
        return t;
    }

    public int exportBackup(java.io.OutputStream out,
                                         Map<String, String> stationNames)
            throws Exception {
        return exportBackupLocked(out, stationNames);
    }

    private int exportBackupLocked(java.io.OutputStream out,
                                         Map<String, String> stationNames)
            throws Exception {
        return exportBackup(out, stationNames, null);
    }

    public int exportBackup(java.io.OutputStream out,
                                         Map<String, String> stationNames,
                                         ExportListener listener)
            throws Exception {
        return exportBackupLocked(out, stationNames, listener);
    }

    private int exportBackupLocked(java.io.OutputStream out,
                                         Map<String, String> stationNames,
                                         ExportListener listener)
            throws Exception {
        // Validar la foto entera antes de escribir un solo byte.
        return exportPreparedBackup(
                prepareBackup(stationNames, listener), out,
                listener).series;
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
                String name = cleanStationName(names.get(e.getKey()));
                sb.append(name != null ? name : shortName(e.getKey()))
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
    public Backup readBackup(java.io.InputStream in) throws Exception { // sin cerrojo: no toca estado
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
            if (name == null || name.length() > 128) {
                throw new Exception("entrada con nombre demasiado "
                        + "largo en la copia");
            }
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
                    throw new Exception("serie fuera de rango en la copia: " + shortName(name));
                }
                Map<Integer, Series> existing = backup.data.get(station);
                if (existing != null && existing.containsKey(series)) {
                    throw new Exception("serie repetida en la copia: " + shortName(name));
                }
                if (existing == null
                        && backup.data.size() >= MAX_BACKUP_STATIONS) {
                    throw new Exception("la copia tiene demasiadas estaciones");
                }
            } else {
                throw new Exception("entrada no admitida en la copia: " + shortName(name));
            }
            long entryLimit = isManifest ? MAX_BACKUP_MANIFEST_BYTES
                    : MAX_BACKUP_ENTRY_BYTES;
            if (entry.getSize() > entryLimit) {
                throw new Exception("entrada demasiado grande en la copia: " + shortName(name));
            }
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            long entryBytes = 0;
            int r;
            while ((r = zip.read(buf)) > 0) {
                entryBytes += r;
                total += r;
                if (entryBytes > entryLimit) {
                    throw new Exception("entrada demasiado grande en la copia: " + shortName(name));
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
                // B7: lineas y nombres acotados; un nombre de
                // 64 KB no llega ni al dialogo ni a preferencias.
                String[] lines = text.split("\n");
                for (int li = 0; li < lines.length && li < 512; li++) {
                    String line = lines[li];
                    if (line.startsWith("estacion ")) {
                        String rest = line.substring(9).trim();
                        int sp = rest.indexOf(' ');
                        if (sp > 0 && sp <= 32
                                && backup.names.size()
                                        < MAX_BACKUP_STATIONS) {
                            String key = sanitizeStation(
                                    rest.substring(0, sp));
                            String clean = cleanStationName(
                                    rest.substring(sp + 1));
                            if (clean != null
                                    && !backup.names.containsKey(key)) {
                                backup.names.put(key, clean);
                            }
                        }
                    }
                }
                continue;
            }
            Decoded d = decode(data.toByteArray(), series);
            if (!d.headerOk || d.discardedBytes > 0) {
                throw new Exception("serie corrupta en la copia: " + shortName(name)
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
    public int importBackupMerge(Backup backup) {
        return importBackupMergeLocked(backup);
    }

    private int importBackupMergeLocked(Backup backup) {
        return importBackupMergeWithReport(backup).added;
    }

    /** Como importBackupMerge, avisando si la fusion fue parcial
     *  porque alguna serie no se pudo guardar (v4.1). */
    public BackupMergeResult importBackupMergeWithReport(
            Backup backup) {
        // Sin cerrojo durante toda la fusion (M4): preflight
        // bajo cerrojo y cada serie fusiona bajo el suyo.
        return importBackupMergeWithReportLocked(backup);
    }

    private BackupMergeResult importBackupMergeWithReportLocked(
            Backup backup) {
        BackupMergeResult result = new BackupMergeResult();
        if (backup == null || backup.data == null
                || backup.data.isEmpty()
                || backup.data.size() > MAX_BACKUP_STATIONS
                || backup.totalSamples <= 0
                || backup.totalSamples > MAX_BACKUP_SAMPLES) {
            result.seriesFailed = 1;
            result.firstError = "la copia no es valida o supera "
                    + "los limites; no se ha fusionado nada";
            return result;
        }
        // M4 preflight: si fusionar dejara el archivo por
        // encima de los limites de copia, se rechaza ANTES de
        // escribir (antes se fusionaba y solo se avisaba,
        // dejando un archivo no exportable). Reimportar lo
        // mismo no suma: se cuentan solo marcas nuevas.
        GLOBAL_LOCK.lock();
        try {
            java.util.Set<String> stationsWithData =
                    new java.util.HashSet<String>();
            long existingSamples = 0;
            for (String st : stations()) {
                boolean has = false;
                for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
                    int n = load(st, ser).n;
                    existingSamples += n;
                    if (n > 0) has = true;
                }
                if (has) stationsWithData.add(st);
            }
            long projectedSamples = existingSamples;
            java.util.Set<String> projectedStations =
                    new java.util.HashSet<String>(stationsWithData);
            for (Map.Entry<String, Map<Integer, Series>> e
                    : backup.data.entrySet()) {
                String station = sanitizeStation(e.getKey());
                boolean has = false;
                for (Map.Entry<Integer, Series> se
                        : e.getValue().entrySet()) {
                    Series in = se.getValue();
                    String invalid = validateIncoming(
                            se.getKey(), in);
                    if (invalid != null) {
                        result.seriesFailed = 1;
                        result.firstError = invalid
                                + "; no se ha fusionado nada";
                        return result;
                    }
                    if (in.n > 0) has = true;
                    Series existing = load(station, se.getKey());
                    projectedSamples +=
                            countNewTimestamps(existing, in);
                }
                if (has) projectedStations.add(station);
            }
            if ((projectedSamples > MAX_BACKUP_SAMPLES
                        && projectedSamples > existingSamples)
                    || (projectedStations.size()
                                > MAX_BACKUP_STATIONS
                        && projectedStations.size()
                                > stationsWithData.size())) {
                result.seriesFailed = 1;
                result.firstError = "fusionar dejaria el archivo "
                        + "con " + projectedStations.size()
                        + " estaciones y " + projectedSamples
                        + " muestras, por encima de los limites "
                        + "de una copia (" + MAX_BACKUP_STATIONS
                        + " estaciones, " + MAX_BACKUP_SAMPLES
                        + " muestras); no se ha fusionado nada. "
                        + "Vincula estaciones o sustituye en vez "
                        + "de fusionar.";
                result.warning = result.firstError;
                addIntegrity(result.firstError);
                return result;
            }
        } finally {
            GLOBAL_LOCK.unlock();
        }
        for (Map.Entry<String, Map<Integer, Series>> e : backup.data.entrySet()) {
            for (Map.Entry<Integer, Series> se : e.getValue().entrySet()) {
                MergeResult r = mergeSeriesWithReport(
                        e.getKey(), se.getKey(), se.getValue(), false);
                result.conflicts += r.conflicts;
                result.completed += r.completed;
                result.unchanged += r.unchanged;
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
        // Aviso si ya estaba por encima de los limites antes
        // (archivo legado): la fusion no lo empeoro, pero
        // sigue sin poder exportarse entero.
        try {
            Snapshot snap = snapshotAll();
            if (snap.stationsWithData > MAX_BACKUP_STATIONS) {
                result.warning = "Ojo: el archivo tiene "
                        + snap.stationsWithData + " estaciones; "
                        + "supera el limite de una copia ("
                        + MAX_BACKUP_STATIONS + ") y no se podra "
                        + "exportar entero hasta vincular o "
                        + "reducir estaciones.";
            }
        } catch (Exception overLimit) {
            result.warning = "Ojo: el archivo supera los limites "
                    + "de una copia y no se podra exportar entero "
                    + "hasta vincular o reducir estaciones.";
        }
        return result;
    }

    /** Resultado de vincular un historico importado (v4.3). */
    public static class LinkResult {
        public int added = 0;
        public int conflicts = 0;
        public int completed = 0;
        public int seriesOk = 0;
        public int seriesFailed = 0;
        public int extrasPreserved = 0;
        public boolean sourceRemoved = false;
        public String error = null;
        public boolean linked() {
            return seriesFailed == 0 && conflicts == 0 && sourceRemoved;
        }
    }

    /** Lectura sin mutar (v4.6): decodifica el fichero tal cual,
     *  sin reparar, apartar ni cachear. Null si no verifica limpio. */
    private Series loadReadOnly(String station, int series) {
        File f = fileFor(station, series);
        if (!f.exists()) return new Series();
        try {
            Decoded d = decode(readAll(f), series);
            if (!d.headerOk || d.discardedBytes > 0) return null;
            return d.series;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Vincula el historico de una estacion importada con la actual,
     * todo o nada (v4.6): preparar no muta nada (lectura sin
     * reparar), un centinela de origen frente a un valor de destino
     * vincula conservando el valor, una tercera estacion corrupta
     * no rompe la verificacion, y los ficheros .corrupto-* del
     * origen se conservan en destino, nunca se borran.
     */
    public LinkResult linkStation(String sourceKey,
                                               String targetKey) {
        GLOBAL_LOCK.lock();
        try {
            return linkStationLocked(sourceKey, targetKey);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private LinkResult linkStationLocked(String sourceKey,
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
        Series[] sourceSeries = new Series[SERIES_PRESSURE + 1];
        Series[] previous = new Series[SERIES_PRESSURE + 1];
        Series[] prepared = new Series[SERIES_PRESSURE + 1];
        boolean[] hadFile = new boolean[SERIES_PRESSURE + 1];
        long sourceSamples = 0;
        for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
            sourceSeries[ser] = loadReadOnly(source, ser);
            previous[ser] = loadReadOnly(target, ser);
            if (sourceSeries[ser] == null || previous[ser] == null) {
                result.error = "una serie de origen o destino no "
                        + "verifica limpia (serie " + ser
                        + "); no se ha tocado nada";
                return result;
            }
            sourceSamples += sourceSeries[ser].n;
            hadFile[ser] = fileFor(target, ser).exists();
        }
        if (sourceSamples == 0) {
            result.error = "esa estacion no tiene muestras archivadas";
            return result;
        }
        for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
            if (sourceSeries[ser].n == 0) continue;
            MergeResult r = new MergeResult();
            prepared[ser] = computeMerge(ser, previous[ser],
                    sourceSeries[ser], false, r);
            result.added += r.added;
            result.conflicts += r.conflicts;
            result.completed += r.completed;
            result.seriesOk++;
            // Validar codificacion antes de escribir ninguna.
            try {
                encode(ser, prepared[ser]);
            } catch (IllegalStateException bad) {
                result.error = bad.getMessage()
                        + "; no se ha tocado nada";
                result.added = 0;
                result.seriesOk = 0;
                return result;
            }
        }
        if (result.conflicts > 0) {
            result.added = 0;
            result.seriesOk = 0;
            addIntegrity("Vinculacion de " + source + " a " + target
                    + " no realizada: " + result.conflicts
                    + " conflictos; no se ha tocado ninguna serie "
                    + "de destino y el origen se conserva");
            return result;
        }
        int writtenUpTo = -1;
        for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
            if (prepared[ser] == null) continue;
            if (!writeSeries(target, ser, prepared[ser])) {
                result.seriesFailed++;
                result.error = lastWriteError;
                boolean undone = rollbackLink(target, prepared,
                        previous, hadFile, writtenUpTo);
                result.added = 0;
                result.seriesOk = 0;
                addIntegrity("Vinculacion de " + source + " a "
                        + target + " fallida al guardar; destino "
                        + (undone ? "devuelto a su estado anterior"
                                : "NO se pudo devolver entero a su "
                                        + "estado anterior")
                        + "; origen conservado");
                return result;
            }
            writtenUpTo = ser;
        }
        // Verificar SOLO las series esperadas en disco (una tercera
        // estacion corrupta no debe romper esto tras escribir) y
        // cada dato real del origen con su valor; un centinela de
        // origen puede quedar completado por el destino.
        for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
            if (prepared[ser] == null) continue;
            Series onDisk = loadReadOnly(target, ser);
            boolean ok = onDisk != null
                    && seriesEqual(prepared[ser], onDisk);
            if (ok) {
                int bMiss = ser == SERIES_PRESSURE ? 65535 : NO_HUM;
                Series in = sourceSeries[ser];
                for (int i = 0; i < in.n && ok; i++) {
                    int at = Arrays.binarySearch(onDisk.tMin, 0,
                            onDisk.n, in.tMin[i]);
                    if (at < 0
                            || (in.a[i] != NO_TEMP
                                && onDisk.a[at] != in.a[i])
                            || (in.b[i] != bMiss
                                && onDisk.b[at] != in.b[i])) {
                        ok = false;
                    }
                }
            }
            if (!ok) {
                boolean undone = rollbackLink(target, prepared,
                        previous, hadFile, writtenUpTo);
                result.error = "la verificacion en disco no coincide; "
                        + "origen conservado y destino "
                        + (undone ? "devuelto a su estado anterior"
                                  : "NO devuelto entero");
                result.added = 0;
                result.seriesOk = 0;
                return result;
            }
        }
        // Conservar extras del origen (.corrupto-*, .interrumpido-*,
        // temporales): se mueven a destino, nunca se borran.
        File sourceDir = stationDir(source);
        File targetDir = stationDir(target);
        targetDir.mkdirs();
        File[] kids = sourceDir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                String n = k.getName();
                boolean isSeries = n.matches("serie_[0-9]{1,2}\\.bin");
                if (isSeries) continue;
                File dest = new File(targetDir,
                        "vinculado_" + source + "_" + n);
                int suffix = 1;
                while (dest.exists()) {
                    dest = new File(targetDir, "vinculado_" + source
                            + "_" + (++suffix) + "_" + n);
                }
                if (!k.renameTo(dest)) {
                    result.error = "vinculado y verificado, pero no "
                            + "se pudo conservar " + n
                            + " del origen; el origen no se elimina";
                    return result;
                }
                result.extrasPreserved++;
            }
        }
        if (!deleteTree(sourceDir) || sourceDir.exists()) {
            result.error = "vinculado, pero no se pudo eliminar la "
                    + "estacion de origen; queda duplicada";
            return result;
        }
        for (int ser = 0; ser <= SERIES_PRESSURE; ser++) {
            cache.remove(source + "/" + ser);
            loadProblems.remove(source + "/" + ser);
        }
        if (currentStation.equals(source)) currentStation = target;
        result.sourceRemoved = true;
        bumpGeneration();
        addIntegrity("Historico de " + source + " vinculado a "
                + target + " y verificado (" + result.added
                + " muestras nuevas"
                + (result.extrasPreserved > 0
                        ? ", " + result.extrasPreserved
                                + " fichero(s) apartado(s) conservados"
                        : "") + ")");
        return result;
    }

    private boolean rollbackLink(String target, Series[] prepared,
                                 Series[] previous, boolean[] hadFile,
                                 int writtenUpTo) {
        boolean undone = true;
        for (int u = 0; u <= writtenUpTo; u++) {
            if (prepared[u] == null) continue;
            if (hadFile[u]) {
                undone = writeSeries(target, u, previous[u]) && undone;
            } else {
                File f = fileFor(target, u);
                undone = (!f.exists() || f.delete()) && undone;
                cache.remove(target + "/" + u);
            }
        }
        return undone;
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
    public String importBackupReplace(Backup backup)
            throws Exception {
        GLOBAL_LOCK.lock();
        try {
            return importBackupReplaceLocked(backup);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private String importBackupReplaceLocked(Backup backup)
            throws Exception {
        return importBackupReplace(backup, false);
    }

    /** Sustituir conservando los restos de una recuperacion
     *  anterior (v4.6): diario, copia preparada y respaldos se
     *  apartan como un respaldo mas y se ofrecen despues; nada se
     *  destruye en silencio. Es la salida cuando restaurar o
     *  descartar no son posibles. */
    public String importBackupReplace(Backup backup,
            boolean preserveRecovery) throws Exception {
        GLOBAL_LOCK.lock();
        try {
            return importBackupReplaceLocked(backup, preserveRecovery);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private String importBackupReplaceLocked(Backup backup,
            boolean preserveRecovery) throws Exception {
        flush();
        lastWarning = null;
        if (backup == null || backup.data.isEmpty()
                || backup.totalSamples == 0) {
            throw new Exception("la copia no contiene ninguna muestra");
        }
        File staging = stagingDir();
        File journal = journalFile();
        scanRestosAsides();
        boolean recoveryPending = pendingAside != null
                || recoveryBlocked || journal.exists()
                || staging.exists();
        String preservedAside = null;
        if (recoveryPending && !preserveRecovery) {
            throw new Exception("hay una sustitucion anterior sin "
                    + "verificar conservada (diario, copia preparada "
                    + "o archivo anterior apartado). Restaurala, "
                    + "descartala verificando el archivo actual, o "
                    + "sustituye conservando esos restos "
                    + "(fusionar sigue disponible). "
                    + "No se ha tocado nada");
        }
        if (recoveryPending) {
            // El respaldo que nombra el diario tambien entra en la
            // cola: conservar los restos no lo deja huerfano.
            String journalOwner = journal.exists()
                    ? journalAsideName(journal) : null;
            if (journalOwner != null
                    && new File(new File(dir, journalOwner),
                            "estaciones").isDirectory()) {
                addPendingAside(journalOwner);
            }
            preservedAside = uniqueAsideName();
            File restos = new File(new File(dir, preservedAside),
                    "restos");
            restos.mkdirs();
            if (staging.exists()
                    && !staging.renameTo(new File(restos,
                            "restauracion_en_curso"))) {
                throw new Exception("no se pudieron conservar los "
                        + "restos de la recuperacion anterior; "
                        + "no se ha tocado nada");
            }
            if (journal.exists()
                    && !journal.renameTo(new File(restos,
                            "restauracion.txt"))) {
                // Devolver lo preparado a su sitio si se puede.
                new File(restos, "restauracion_en_curso")
                        .renameTo(staging);
                throw new Exception("no se pudo conservar el diario "
                        + "de la recuperacion anterior; "
                        + "no se ha tocado nada");
            }
            syncDir(dir);
            lastWarning = "Los restos de la recuperacion anterior "
                    + "quedaron conservados en " + preservedAside
                    + " y se ofreceran para restaurar.";
            addIntegrity(lastWarning);
            // El respaldo anterior sigue pendiente tras sustituir:
            // se ofrece, no se poda ni se olvida.
            addPendingAside(preservedAside);
            recoveryBlocked = false;
            recoveryMessage = null;
        }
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
                            || !seriesEqual(ser, d.series)) {
                        throw new Exception("la copia preparada no verifica: "
                                + e.getKey() + " serie " + se.getKey());
                    }
                    stagedSamples += d.series.n;
                }
            }
            Map<String, Series> expectedStaged =
                    new HashMap<String, Series>();
            for (Map.Entry<String, Map<Integer, Series>> e
                    : backup.data.entrySet()) {
                for (Map.Entry<Integer, Series> se
                        : e.getValue().entrySet()) {
                    expectedStaged.put(sanitizeStation(e.getKey())
                            + "/" + se.getKey(), se.getValue());
                }
            }
            if (stagedSamples != backup.totalSamples
                    || !treeMatches(new File(staging, "estaciones"),
                            expectedStaged)) {
                throw new Exception("la copia preparada no verifica: muestras");
            }
            // v4.4: huella de todos los valores, para cotejar la
            // restauracion tambien tras una interrupcion.
            writeAtomic(new File(staging, "COMPLETA"),
                    ("muestras=" + stagedSamples + "\nhuella="
                            + seriesDigest(expectedStaged) + "\n")
                            .getBytes("UTF-8"));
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
        Map<String, Series> originalSeries = hadCurrent
                ? verifyTreeSeries(sd) : null;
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
        Map<String, Series> expectedPlaced =
                new HashMap<String, Series>();
        for (Map.Entry<String, Map<Integer, Series>> e
                : backup.data.entrySet()) {
            for (Map.Entry<Integer, Series> se
                    : e.getValue().entrySet()) {
                expectedPlaced.put(sanitizeStation(e.getKey())
                        + "/" + se.getKey(), se.getValue());
            }
        }
        if (placed && treeMatches(sd, expectedPlaced)) {
            try { writeJournal("hecha", asideName); } catch (Exception ignored) {}
            deleteTree(staging);
            journal.delete();
            if (journal.exists()) {
                lastWarning = "Archivo sustituido y verificado, "
                        + "pero no se pudo borrar el diario de "
                        + "restauracion; se comprobara al arrancar.";
                addIntegrity(lastWarning);
            }
            syncDir(dir);
            cache.clear();
            loadProblems.clear();
            bumpGeneration();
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
                setPendingAside(hadCurrent ? asideName : null);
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
            setPendingAside(asideName);
            throw new Exception("la copia no verifico y tu archivo "
                    + "anterior tampoco verificaba; ambas copias se "
                    + "conservan apartadas y la app te ofrecera "
                    + "restaurar el archivo anterior");
        }
        if (new File(aside, "estaciones").renameTo(sd)) {
            syncDir(dir);
            if (originalSeries != null
                    && treeMatches(sd, originalSeries)) {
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
        setPendingAside(asideName);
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
        // v4.7: recien creado en esta sesion; la poda no lo toca
        // aunque el reloj retroceda y su nombre parezca antiguo.
        LAST_CREATED_ASIDE = name;
        return name;
    }

    /** Nombre del respaldo previo pendiente de restaurar, o null. */
    public String pendingRestoreBackup() {
        GLOBAL_LOCK.lock();
        try {
            return pendingRestoreBackupLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private String pendingRestoreBackupLocked() {
        return pendingAside;
    }

    /**
     * Descarta explicitamente el respaldo pendiente (v4.3): sin
     * esto, un respaldo que el usuario no quiere recuperar dejaba
     * «Sustituir» bloqueado para siempre. Solo se da por descartado
     * si el respaldo y el diario desaparecen de verdad; el archivo
     * actual no se toca.
     */
    /** Respaldo que nombra un diario, o null si no se puede leer. */
    private String journalAsideName(File journal) {
        try {
            for (String line : new String(readAll(journal, MAX_JOURNAL_BYTES), "UTF-8")
                    .split("\n")) {
                if (line.startsWith("respaldo=")) {
                    return line.substring(9).trim();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** Ofrece los restos apartados que aun no esten en la cola. */
    private void scanRestosAsides() {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        java.util.List<File> restos = new ArrayList<File>();
        for (File k : kids) {
            if (k.isDirectory()
                    && k.getName().startsWith("respaldo_previo_")
                    && new File(k, "restos").isDirectory()) {
                restos.add(k);
            }
        }
        Collections.sort(restos, new java.util.Comparator<File>() {
            public int compare(File x, File y) {
                return Long.compare(asideTime(x.getName()),
                        asideTime(y.getName()));
            }
        });
        for (File k : restos) addPendingAside(k.getName());
    }

    public boolean discardPendingBackup() {
        GLOBAL_LOCK.lock();
        try {
            return discardPendingBackupLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private boolean discardPendingBackupLocked() {
        if (pendingAside == null) return false;
        // v4.4 (hallazgo ALTA): nunca borrar la ultima copia util
        // sin comprobar que el historico activo es legible y
        // verifica entero, con muestras. Si el activo esta vacio
        // o corrupto, el respaldo se conserva y se ofrece
        // restaurarlo: descartarlo seria perder el historico.
        Map<String, Series> active = verifyTreeSeries(stationsDir());
        int activeSamples = 0;
        if (active != null) {
            for (Series ser : active.values()) activeSamples += ser.n;
        }
        if (active == null || activeSamples == 0) {
            addIntegrity("Descartar el respaldo rechazado: el "
                    + "historico activo no verifica o esta vacio; "
                    + "el respaldo pendiente sigue conservado");
            return false;
        }
        // v4.7 (A3): descartar tambien limpia la copia preparada
        // (staging) de ESTA recuperacion; antes quedaba y bloqueaba
        // «Sustituir» sin salida. Solo se toca el diario/staging de
        // arriba si pertenecen a este respaldo (o no hay diario y
        // no queda otro pendiente): los de otra recuperacion en
        // cola se conservan y se ofrecen despues.
        final String name = pendingAside;
        File journal = journalFile();
        String journalOwner = journal.exists()
                ? journalAsideName(journal) : null;
        boolean cleanTop = name.equals(journalOwner)
                || (!journal.exists() && pendingAsides.size() <= 1);
        if (cleanTop && journal.exists()) {
            journal.delete();
            if (journal.exists()) {
                addIntegrity("No se pudo borrar el diario de "
                        + "restauracion; el respaldo pendiente sigue "
                        + "conservado");
                lastWarning = "No se pudo borrar el diario; el "
                        + "respaldo sigue conservado.";
                return false;
            }
        }
        if (cleanTop && stagingDir().exists()
                && (!deleteTree(stagingDir())
                        || stagingDir().exists())) {
            try {
                writeJournal("verificacion_fallida", name);
            } catch (Exception ignored) {}
            lastWarning = "No se pudo borrar la copia preparada; "
                    + "el respaldo sigue conservado.";
            addIntegrity(lastWarning);
            return false;
        }
        File aside = new File(dir, name);
        if (!deleteTree(aside) || aside.exists()) {
            if (cleanTop) {
                try {
                    writeJournal("verificacion_fallida", name);
                } catch (Exception ignored) {}
            }
            addIntegrity("No se pudo descartar el respaldo pendiente "
                    + name + "; sigue conservado");
            return false;
        }
        addIntegrity("Respaldo pendiente descartado por el usuario: "
                + name);
        removePendingAside(name);
        recoveryBlocked = journalFile().exists()
                || stagingDir().exists();
        recoveryMessage = pendingAside != null
                ? "Queda otro respaldo/restos apartado pendiente "
                        + "de restaurar o descartar: " + pendingAside
                : recoveryBlocked
                        ? "Quedan restos de recuperacion conservados."
                        : null;
        syncDir(dir);
        pruneAsides();
        return true;
    }

    /** Descarta restos de recuperacion sin respaldo ofrecible
     *  (v4.6), solo si el archivo activo verifica con muestras. */
    public boolean discardRecovery() {
        GLOBAL_LOCK.lock();
        try {
            return discardRecoveryLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private boolean discardRecoveryLocked() {
        if (pendingAside != null) return discardPendingBackup();
        if (!recoveryBlocked && !journalFile().exists()
                && !stagingDir().exists()) {
            return false;
        }
        Map<String, Series> active = verifyTreeSeries(stationsDir());
        int activeSamples = 0;
        if (active != null) {
            for (Series ser : active.values()) activeSamples += ser.n;
        }
        if (active == null || activeSamples == 0) {
            lastWarning = "El historico activo no verifica o esta "
                    + "vacio; los restos se conservan.";
            addIntegrity("Descartar restos rechazado: " + lastWarning);
            return false;
        }
        journalFile().delete();
        if (journalFile().exists()) {
            lastWarning = "No se pudo borrar el diario; los "
                    + "restos se conservan.";
            return false;
        }
        if (!deleteTree(stagingDir()) || stagingDir().exists()) {
            lastWarning = "No se pudo borrar la copia preparada; "
                    + "se conserva.";
            return false;
        }
        recoveryBlocked = false;
        recoveryMessage = null;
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
    /**
     * Restaura unos restos apartados (v4.7): repone la copia
     * preparada y el diario en su sitio y sigue la cadena hasta
     * el respaldo que el diario nombra, restaurandolo verificado
     * en la misma accion. Si ese respaldo ya no existe o no
     * verifica, los restos quedan repuestos arriba como
     * recuperacion visible (descartar verificando el activo o
     * sustituir conservando), nunca huerfanos.
     */
    private boolean restoreRestosAside(String name) {
        File aside = new File(dir, name);
        File restos = new File(aside, "restos");
        File restosStaging = new File(restos, "restauracion_en_curso");
        File restosJournal = new File(restos, "restauracion.txt");
        if (stagingDir().exists() || journalFile().exists()) {
            lastWarning = "Ya hay una recuperacion en curso arriba; "
                    + "los restos apartados " + name + " se "
                    + "conservan y se ofreceran despues.";
            addIntegrity(lastWarning);
            return false;
        }
        boolean movedStaging = !restosStaging.exists()
                || restosStaging.renameTo(stagingDir());
        boolean movedJournal = movedStaging
                && (!restosJournal.exists()
                        || restosJournal.renameTo(journalFile()));
        if (!movedStaging || !movedJournal) {
            // Deshacer lo movido si se puede; nada se borra.
            if (movedStaging && stagingDir().exists()
                    && !restosStaging.exists()) {
                stagingDir().renameTo(restosStaging);
            }
            lastWarning = "No se pudieron reponer los restos "
                    + "apartados " + name + "; se conservan.";
            addIntegrity(lastWarning);
            return false;
        }
        syncDir(dir);
        String target = journalFile().exists()
                ? journalAsideName(journalFile()) : null;
        deleteTree(aside);
        removePendingAside(name);
        addIntegrity("Restos apartados repuestos (" + name + ")"
                + (target != null
                        ? "; el diario nombra el respaldo " + target
                        : "; sin diario utilizable"));
        if (target != null
                && new File(new File(dir, target), "estaciones")
                        .isDirectory()) {
            setPendingAside(target);
            recoveryBlocked = false;
            recoveryMessage = "Archivo anterior apartado pendiente "
                    + "de restaurar o descartar: " + target;
            return restorePendingBackup();
        }
        recoveryBlocked = true;
        recoveryMessage = "Restos de una sustitucion anterior "
                + "repuestos y conservados; el respaldo que nombra "
                + "el diario ya no esta o no es restaurable. "
                + "Salidas: descartar verificando el archivo "
                + "actual o sustituir conservando los restos.";
        lastWarning = recoveryMessage;
        return false;
    }

    public boolean restorePendingBackup() {
        GLOBAL_LOCK.lock();
        try {
            return restorePendingBackupLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private boolean restorePendingBackupLocked() {
        if (pendingAside == null) return false;
        File aside = new File(dir, pendingAside);
        File asideStations = new File(aside, "estaciones");
        if (!asideStations.isDirectory()) {
            // v4.7 (A1): restos de «Sustituir conservando» sin
            // estaciones propias: reponer diario+copia preparada
            // arriba y seguir la cadena hasta el respaldo que el
            // diario nombra. Antes devolvia false para siempre.
            if (new File(aside, "restos").isDirectory()) {
                return restoreRestosAside(pendingAside);
            }
            lastWarning = "El respaldo apartado " + pendingAside
                    + " no contiene un archivo restaurable; se "
                    + "conserva y puedes descartarlo verificando el "
                    + "actual o sustituir conservando los restos.";
            addIntegrity(lastWarning);
            return false;
        }
        // v4.3: validar las series recuperadas una a una, no solo
        // un total: mapa estacion/serie -> muestras, leido de disco.
        Map<String, Series> expectedSeries =
                verifyTreeSeries(asideStations);
        int expected = 0;
        if (expectedSeries != null) {
            for (Series ser : expectedSeries.values()) expected += ser.n;
        }
        if (expectedSeries == null || expected <= 0) {
            lastWarning = "El respaldo apartado " + pendingAside
                    + " no verifica entero; se conserva sin tocar. "
                    + "Salidas: descartarlo solo si el archivo "
                    + "actual verifica, o sustituir conservando "
                    + "los restos.";
            addIntegrity(lastWarning);
            return false;
        }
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
                    expected, seriesDigest(expectedSeries));
        } catch (Exception e) {
            addIntegrity("No se pudo escribir el diario de "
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
                addIntegrity("Restauracion del respaldo pendiente no "
                        + "iniciada: no se pudo apartar el archivo "
                        + "actual; ambas copias se conservan");
                return false;
            }
            displacedMoved = true;
            syncDir(dir);
        }
        boolean placed = asideStations.renameTo(sd);
        syncDir(dir);
        // v4.4: cotejar TODOS los valores, no solo el recuento
        // por serie: una restauracion con valores cambiados no
        // se da por verificada.
        if (placed && treeMatches(sd, expectedSeries)) {
            final String restoredName = pendingAside;
            // Restos dentro del mismo apartado: se conservan como
            // un pendiente mas, nunca se borran con el respaldo.
            File restosInside = new File(aside, "restos");
            if (restosInside.isDirectory()) {
                String keepName = uniqueAsideName();
                File keepRestos = new File(new File(dir, keepName),
                        "restos");
                keepRestos.getParentFile().mkdirs();
                if (restosInside.renameTo(keepRestos)) {
                    addPendingAside(keepName);
                    addIntegrity("Restos conservados aparte y "
                            + "pendientes de ofrecer: " + keepName);
                }
            }
            deleteTree(stagingDir());
            journalFile().delete();
            if (journalFile().exists()) {
                lastWarning = "Archivo anterior restaurado y "
                        + "verificado, pero no se pudo borrar el "
                        + "diario; se comprobara al arrancar.";
                addIntegrity(lastWarning);
            }
            if (!deleteTree(aside) || aside.exists()) {
                lastWarning = "Archivo anterior restaurado y "
                        + "verificado, pero el respaldo apartado no "
                        + "se pudo eliminar entero; se conserva.";
                addIntegrity(lastWarning);
            }
            removePendingAside(restoredName);
            recoveryBlocked = journalFile().exists()
                    || stagingDir().exists();
            recoveryMessage = pendingAside != null
                    ? "Queda otro respaldo/restos apartado "
                            + "pendiente de restaurar o descartar: "
                            + pendingAside
                    : recoveryBlocked
                            ? "Quedan restos de recuperacion "
                                    + "conservados."
                            : null;
            cache.clear();
            loadProblems.clear();
            bumpGeneration();
            addIntegrity("Archivo anterior restaurado y verificado ("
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
                && treeMatches(asideStations, expectedSeries);
        if (undoVerified) {
            try { writeJournal("verificacion_fallida", pendingAside); }
            catch (Exception ignored) {}
            addIntegrity("Restauracion del respaldo pendiente no "
                    + "verificada; ambas copias se conservan");
        } else {
            addIntegrity("Restauracion del respaldo pendiente "
                    + "interrumpida por un fallo de almacenamiento; "
                    + "ambas copias se conservan y se comprobara al "
                    + "arrancar");
        }
        return false;
    }

    /** Igualdad completa de dos series: marcas y TODOS los valores. */
    private static boolean seriesEqual(Series x, Series y) {
        if (x == null || y == null || x.n != y.n) return false;
        for (int i = 0; i < x.n; i++) {
            if (x.tMin[i] != y.tMin[i] || x.a[i] != y.a[i]
                    || x.b[i] != y.b[i] || x.hist[i] != y.hist[i]) {
                return false;
            }
        }
        return true;
    }

    /** Mapa estacion/serie -> serie decodificada de un arbol, o
     *  null si algo no se puede leer o no verifica (v4.4: cotejar
     *  valores, no solo contar muestras). */
    private Map<String, Series> verifyTreeSeries(File stationsRoot) {
        Map<String, Series> out = new HashMap<String, Series>();
        if (stationsRoot == null) return null;
        if (!stationsRoot.exists()) return out;
        if (!stationsRoot.isDirectory()) return null;
        File[] kids = stationsRoot.listFiles();
        if (kids == null || kids.length > MAX_STATION_DIRS) {
            return null;
        }
        long totalSamples = 0;
        for (File station : kids) {
            if (!station.isDirectory()
                    || java.nio.file.Files.isSymbolicLink(
                            station.toPath())) return null;
            if (!station.getName().matches("[a-z0-9_]{1,32}")) return null;
            File[] series = station.listFiles();
            if (series == null || series.length > 128) return null;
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
                    if (java.nio.file.Files.isSymbolicLink(
                            f.toPath())) return null;
                    Decoded d = decode(readAll(f), ser);
                    if (!d.headerOk || d.discardedBytes > 0) return null;
                    totalSamples += d.series.n;
                    if (totalSamples > MAX_VERIFY_SAMPLES) {
                        return null;
                    }
                    out.put(station.getName() + "/" + ser, d.series);
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return out;
    }

    /** True si el arbol en disco contiene exactamente las series
     *  esperadas, con todos sus valores (v4.4). Las series vacias
     *  esperadas no exigen fichero. */
    private boolean treeMatches(File stationsRoot,
                                Map<String, Series> expected) {
        Map<String, Series> disk = verifyTreeSeries(stationsRoot);
        if (disk == null) return false;
        for (Map.Entry<String, Series> e : expected.entrySet()) {
            if (e.getValue().n == 0) continue;
            Series onDisk = disk.get(e.getKey());
            if (!seriesEqual(e.getValue(), onDisk)) return false;
        }
        for (Map.Entry<String, Series> e : disk.entrySet()) {
            if (e.getValue().n == 0) continue;
            Series exp = expected.get(e.getKey());
            if (exp == null || exp.n == 0) return false;
        }
        return true;
    }

    /** Huella SHA-256 canonica de un mapa de series (v4.4), para
     *  cotejar todos los valores tras una interrupcion sin guardar
     *  la copia entera en el diario. */
    private static String seriesDigest(Map<String, Series> map) {
        try {
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            List<String> keys = new ArrayList<String>(map.keySet());
            Collections.sort(keys);
            for (String key : keys) {
                Series ser = map.get(key);
                if (ser.n == 0) continue;
                md.update((key + "\n").getBytes("UTF-8"));
                for (int i = 0; i < ser.n; i++) {
                    md.update((ser.tMin[i] + "," + ser.a[i] + ","
                            + ser.b[i] + "," + (ser.hist[i] ? 1 : 0)
                            + "\n").getBytes("UTF-8"));
                }
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private String treeDigest(File stationsRoot) {
        Map<String, Series> map = verifyTreeSeries(stationsRoot);
        return map == null ? null : seriesDigest(map);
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
        Map<String, Series> series = verifyTreeSeries(stationsRoot);
        if (series == null) return null;
        Map<String, Integer> out = new HashMap<String, Integer>();
        for (Map.Entry<String, Series> e : series.entrySet()) {
            out.put(e.getKey(), e.getValue().n);
        }
        return out;
    }

    /**
     * Poda los respaldos previos: quedan los mas recientes.
     * v4.7: nunca se poda un respaldo pendiente de ofrecer, uno
     * con restos de «Sustituir conservando», ni uno creado en esta
     * sesion (reloj retrocedido: su nombre parece el mas antiguo y
     * antes la poda lo borraba recien creado). Lo podado queda
     * avisado en integridad y lastWarning, nunca en silencio.
     */
    private void pruneAsides() {
        java.util.List<File> asides = new ArrayList<File>();
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory()
                        && k.getName().startsWith("respaldo_previo_")
                        && !pendingAsides.contains(k.getName())
                        && !k.getName().equals(LAST_CREATED_ASIDE)
                        && !new File(k, "restos").isDirectory()) {
                    asides.add(k);
                }
            }
        }
        // Podar por el instante del nombre, no por mtime
        // (copiar/restaurar cambia mtime); mtime solo desempata.
        Collections.sort(asides, new java.util.Comparator<File>() {
            public int compare(File x, File y) {
                int byTime = Long.compare(asideTime(y.getName()),
                        asideTime(x.getName()));
                if (byTime != 0) return byTime;
                int byMtime = Long.compare(y.lastModified(),
                        x.lastModified());
                return byMtime != 0 ? byMtime
                        : y.getName().compareTo(x.getName());
            }
        });
        // El recien creado cuenta dentro de los que se quedan.
        int keep = MAX_ASIDES_KEPT
                - (LAST_CREATED_ASIDE != null
                        && new File(dir, LAST_CREATED_ASIDE)
                                .isDirectory() ? 1 : 0);
        if (keep < 0) keep = 0;
        for (int i = keep; i < asides.size(); i++) {
            String name = asides.get(i).getName();
            if (deleteTree(asides.get(i))
                    && !asides.get(i).exists()) {
                String msg = "Respaldo anterior antiguo podado "
                        + "(quedan los " + MAX_ASIDES_KEPT
                        + " mas recientes, mas los pendientes/"
                        + "restos/recien creados): " + name;
                addIntegrity(msg);
                lastWarning = msg;
            } else {
                addIntegrity("No se pudo podar el respaldo "
                        + "antiguo " + name + "; se conserva");
            }
        }
    }

    static long asideTime(String name) {
        try {
            String rest = name.substring("respaldo_previo_".length());
            int us = rest.indexOf('_');
            long t = Long.parseLong(us >= 0 ? rest.substring(0, us)
                    : rest);
            long suffix = us >= 0
                    ? Long.parseLong(rest.substring(us + 1)) : 0;
            return t * 1000 + Math.min(999, suffix);
        } catch (Exception e) {
            return 0;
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
        writeJournal(phase, asideName, displacedName, samples, null);
    }

    private void writeJournal(String phase, String asideName,
                              String displacedName, int samples,
                              String digest) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("fase=").append(phase).append("\n");
        sb.append("respaldo=").append(asideName).append("\n");
        if (displacedName != null) {
            sb.append("desplazado=").append(displacedName).append("\n");
        }
        if (samples >= 0) sb.append("muestras=").append(samples).append("\n");
        if (digest != null && digest.length() > 0) {
            sb.append("huella=").append(digest).append("\n");
        }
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

    /** Huella que dice el marcador COMPLETA, o "" si no se sabe. */
    private String stagedDigest(File staging) {
        try {
            for (String line : new String(readAll(
                    new File(staging, "COMPLETA"),
                    MAX_JOURNAL_BYTES), "UTF-8").split("\n")) {
                if (line.startsWith("huella=")) {
                    return line.substring(7).trim();
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    /** Muestras que dice el marcador COMPLETA, o -1 si no se sabe. */
    private int stagedExpectedSamples(File staging) {
        try {
            for (String line : new String(readAll(
                    new File(staging, "COMPLETA"),
                    MAX_JOURNAL_BYTES), "UTF-8").split("\n")) {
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
                        setPendingAside(newest.getName());
                        addIntegrity("Archivo vacio con un respaldo "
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
                if (staging.exists()) {
                    // v4.6: copia preparada sin diario no se borra
                    // ni queda varada: se ofrece descartarla
                    // verificando el activo o sustituir
                    // conservandola.
                    recoveryBlocked = true;
                    recoveryMessage = "Hay una copia preparada de "
                            + "una sustitucion interrumpida sin "
                            + "diario; se conserva sin tocar.";
                    addIntegrity(recoveryMessage);
                    return;
                }
                if (verifyTree(stationsDir()) >= 0) {
                    pruneAsides();
                } else if (newestAside() != null
                        && verifyTree(new File(newestAside(),
                                "estaciones")) > 0) {
                    // v4.7 (A4): activo no verificable con un
                    // respaldo valido y sin diario: asignarlo
                    // pendiente y ofrecer restaurarlo, no solo
                    // bloquear sin salida restaurable.
                    setPendingAside(newestAside().getName());
                    recoveryBlocked = false;
                    recoveryMessage = "Archivo actual no "
                            + "verificable; el respaldo apartado "
                            + pendingAside + " si verifica y se "
                            + "ofrece restaurarlo.";
                    addIntegrity(recoveryMessage);
                } else if (newestAside() != null) {
                    recoveryBlocked = true;
                    recoveryMessage = "Archivo actual no "
                            + "verificable y el respaldo apartado "
                            + "tampoco verifica; se conserva todo "
                            + "con salida explicita.";
                    addIntegrity(recoveryMessage);
                } else {
                    // Corrupto sin restos que preservar: Sustituir
                    // sigue disponible y apartara el corrupto.
                    addIntegrity("Archivo actual no verificable; "
                            + "fusionar o sustituir sigue disponible "
                            + "y el corrupto quedara apartado");
                }
                return;
            }
            String phase = "", asideName = "", displacedName = "";
            String journalDigest = "";
            int journalSamples = -1;
            for (String line : new String(readAll(journal, MAX_JOURNAL_BYTES), "UTF-8")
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
                if (line.startsWith("huella=")) {
                    journalDigest = line.substring(7).trim();
                }
            }
            if (!displacedName.matches(
                    "respaldo_previo_[0-9]+(_[0-9]+)?")) {
                displacedName = "";
            }
            if (!asideName.matches("respaldo_previo_[0-9]+(_[0-9]+)?")) {
                File newest = newestAside();
                setPendingAside(newest != null ? newest.getName() : null);
                recoveryBlocked = true;
                recoveryMessage = "Diario de restauracion no "
                        + "reconocido; se conserva todo sin tocar "
                        + "nada y se ofrece salida explicita.";
                addIntegrity(recoveryMessage);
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
                    setPendingAside(asideName);
                    addIntegrity("Restauracion interrumpida; el "
                            + "respaldo verifica y se ofrece, ambas "
                            + "copias se conservan");
                    return;
                }
                if (!asideStations.exists() && journalSamples > 0
                        && currentVerify == journalSamples
                        && (journalDigest.length() == 0
                                || journalDigest.equals(
                                        treeDigest(stationsDir())))
                        && currentHas) {
                    deleteTree(staging);
                    journal.delete();
                    addIntegrity("Restauracion ya aplicada y "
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
                    setPendingAside(displacedName);
                    try {
                        writeJournal("verificacion_fallida",
                                displacedName);
                    } catch (Exception ignored) {}
                    addIntegrity("Restauracion interrumpida sin "
                            + "verificar; ambas copias se conservan y "
                            + "se ofrece el archivo anterior ("
                            + displacedName + ")");
                    return;
                }
                setPendingAside(asideOk ? asideName
                        : displacedStations != null
                                && displacedStations.isDirectory()
                                ? displacedName : null);
                addIntegrity("Restauracion interrumpida sin verificar; "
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
                    addIntegrity("Restauracion interrumpida antes de "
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
                setPendingAside(asideOk ? asideName : null);
                addIntegrity("Restauracion interrumpida sin verificar; "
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
                    addIntegrity("Restauracion ya aplicada y "
                            + "verificada; restos limpiados");
                    pruneAsides();
                    return;
                }
                setPendingAside(asideOk ? asideName : null);
                addIntegrity("Restauracion marcada hecha pero lo que "
                        + "hay no verifica; se conserva todo"
                        + (asideOk ? " y se ofrece el respaldo" : ""));
                return;
            }
            if ("verificacion_fallida".equals(phase)) {
                // Nunca se limpia sola: el respaldo se ofrece y ambas
                // copias quedan hasta que una verifique en su sitio.
                setPendingAside(asideOk ? asideName : null);
                addIntegrity("Sustitucion anterior no verificada; "
                        + "ambas copias se conservan"
                        + (asideOk ? " y se ofrece restaurar el "
                                + "archivo anterior (" + asideName + ")"
                                : ""));
                return;
            }
            if (!"apartado".equals(phase)) {
                recoveryBlocked = true;
                recoveryMessage = "Diario de restauracion con fase "
                        + "no reconocida; se conserva todo con "
                        + "salida explicita.";
                addIntegrity(recoveryMessage);
                return;
            }
            // Fase apartado: el original ya estaba apartado.
            int expected = stagedExpectedSamples(staging);
            String expectedDigest = stagedDigest(staging);
            if (currentHas && expected > 0
                    && currentVerify == expected
                    && (expectedDigest.length() == 0
                            || expectedDigest.equals(
                                    treeDigest(stationsDir())))) {
                // La copia ya estaba en su sitio y verifica entera.
                deleteTree(staging);
                journal.delete();
                addIntegrity("Restauracion interrumpida ya aplicada "
                        + "y verificada; restos limpiados");
                pruneAsides();
                return;
            }
            File stagedStations = new File(staging, "estaciones");
            boolean stagingComplete = expected > 0
                    && stagedStations.isDirectory()
                    && verifyTree(stagedStations) == expected
                    && (expectedDigest.length() == 0
                            || expectedDigest.equals(
                                    treeDigest(stagedStations)));
            if (!currentHas && stagingComplete
                    && verifyTree(stationsDir()) >= 0) {
                deleteTree(stationsDir());
                if (stagedStations.renameTo(stationsDir())
                        && verifyTree(stationsDir()) == expected
                        && (expectedDigest.length() == 0
                                || expectedDigest.equals(
                                        treeDigest(stationsDir())))) {
                    deleteTree(staging);
                    journal.delete();
                    syncDir(dir);
                    addIntegrity("Restauracion interrumpida completada "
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
                setPendingAside(asideName);
                if (!stationsHasData() && restorePendingBackup()) {
                    addIntegrity("Restauracion interrumpida: archivo "
                            + "anterior recuperado y verificado de "
                            + asideName);
                    return;
                }
                addIntegrity("Restauracion no verificada; el archivo "
                        + "anterior se conserva en " + asideName
                        + " y se ofrece restaurarlo");
                return;
            }
            recoveryBlocked = true;
            recoveryMessage = "Restauracion interrumpida sin "
                    + "respaldo utilizable; diario y copia preparada "
                    + "conservados con salida explicita.";
            addIntegrity(recoveryMessage);
        } catch (Exception e) {
            recoveryBlocked = journalFile().exists()
                    || stagingDir().exists()
                    || pendingAside != null;
            recoveryMessage = "No se pudo comprobar una "
                    + "restauracion interrumpida: " + e.getMessage()
                    + "; se conserva todo.";
            addIntegrity(recoveryMessage);
        } finally {
            // v4.7: restos apartados de «Sustituir conservando»
            // siempre en la cola de ofrecibles, tambien tras
            // reiniciar; nunca huerfanos ni podables.
            scanRestosAsides();
            // Ningun caso ambiguo queda sin salida: si el diario
            // sigue ahi y no hay respaldo ofrecible, bloqueado con
            // mensaje (descartar verificando o sustituir
            // conservando restos).
            if (journalFile().exists() && pendingAside == null) {
                recoveryBlocked = true;
                if (recoveryMessage == null) {
                    recoveryMessage = "Sustitucion anterior sin "
                            + "verificar conservada; se ofrece "
                            + "descartarla o sustituir conservando "
                            + "los restos.";
                }
            }
            if (pendingAside != null && recoveryMessage == null) {
                recoveryMessage = "Archivo anterior apartado "
                        + "pendiente de restaurar o descartar.";
            }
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
                        && (newest == null
                                || asideTime(k.getName())
                                        > asideTime(newest.getName()))) {
                    newest = k;
                }
            }
        }
        return newest;
    }

    private static boolean deleteTree(File f) {
        if (f == null || !f.exists()) return true;
        // M4: iterativo, acotado y sin seguir enlaces
        // simbolicos (un enlace plantado no borra fuera).
        java.util.ArrayDeque<File> stack =
                new java.util.ArrayDeque<File>();
        java.util.List<File> order = new ArrayList<File>();
        stack.push(f);
        while (!stack.isEmpty()) {
            File cur = stack.pop();
            order.add(cur);
            if (order.size() > 10000) return false;
            if (cur.isDirectory()
                    && !java.nio.file.Files.isSymbolicLink(
                            cur.toPath())) {
                File[] kids = cur.listFiles();
                if (kids != null) {
                    for (File k : kids) stack.push(k);
                }
            }
        }
        boolean ok = true;
        for (int i = order.size() - 1; i >= 0; i--) {
            File cur = order.get(i);
            if (cur.exists() && !cur.delete()) ok = false;
        }
        return ok && !f.exists();
    }

    // ---------------- Tamanos ----------------

    public long totalBytes() {
        GLOBAL_LOCK.lock();
        try {
            return totalBytesLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private long totalBytesLocked() {
        long total = 0;
        for (String st : stations()) total += totalBytes(st);
        return total;
    }

    public long totalBytes(String station) {
        GLOBAL_LOCK.lock();
        try {
            return totalBytesLocked(station);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private long totalBytesLocked(String station) {
        long total = 0;
        for (int s = 0; s <= SERIES_PRESSURE; s++) {
            File f = fileFor(station, s);
            if (f.exists()) total += f.length();
        }
        return total;
    }

    /** ¿Hay alguna muestra en disco? Sin decodificar (v4.3). */
    public boolean hasSamples() {
        GLOBAL_LOCK.lock();
        try {
            return hasSamplesLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private boolean hasSamplesLocked() {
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

    public int totalSamples() {
        GLOBAL_LOCK.lock();
        try {
            return totalSamplesLocked();
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private int totalSamplesLocked() {
        long total = 0;
        for (String st : stations()) total += totalSamples(st);
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    public int totalSamples(String station) {
        GLOBAL_LOCK.lock();
        try {
            return totalSamplesLocked(station);
        } finally {
            GLOBAL_LOCK.unlock();
        }
    }

    private int totalSamplesLocked(String station) {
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
        if (s == null || s.n < 0 || s.n > MAX_SERIES_SAMPLES
                || s.n > s.tMin.length || s.n > s.a.length
                || s.n > s.b.length || s.n > s.hist.length) {
            throw new IllegalStateException(
                    "serie demasiado grande o incompleta");
        }
        // v4.6: validar TODO antes de producir un solo byte, con los
        // mismos criterios que decode: nunca escribir algo que al
        // releer se truncaria en silencio o que readBackup rechazaria.
        for (int i = 0; i < s.n; i++) {
            if (!plausible(series, s.a[i], s.b[i])) {
                throw new IllegalStateException(
                        "valor imposible en la serie " + series);
            }
            if (i == 0 && (s.tMin[0] < Integer.MIN_VALUE
                    || s.tMin[0] > Integer.MAX_VALUE)) {
                throw new IllegalStateException(
                        "primera marca fuera de rango en la serie "
                                + series);
            }
            if (i > 0) {
                long delta = s.tMin[i] - s.tMin[i - 1];
                if (delta <= 0 || delta > MAX_DELTA_MIN) {
                    throw new IllegalStateException(
                            "hueco entre muestras no representable ("
                                    + delta + " min) en la serie "
                                    + series);
                }
            }
        }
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
        if (out.size() > MAX_SERIES_BYTES) {
            throw new IllegalStateException(
                    "serie codificada demasiado grande");
        }
        s.lastCrc = crc;
        return out.toByteArray();
    }

    static Decoded decode(byte[] data, int series) {
        Decoded d = new Decoded();
        Series s = d.series;
        if (data == null || data.length > MAX_SERIES_BYTES) {
            d.problem = "serie demasiado grande";
            return d;
        }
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
                    if (deltaMin <= 0 || deltaMin > MAX_DELTA_MIN
                            || nt < Integer.MIN_VALUE
                            || nt > (long) Integer.MAX_VALUE + MAX_DELTA_MIN
                            || !plausible(series, na, nb)) {
                        d.discardedBytes = data.length - save;
                        d.problem = "registro " + s.n + " con valores imposibles";
                        break;
                    }
                    if (s.n >= MAX_SERIES_SAMPLES) {
                        d.discardedBytes = data.length - save;
                        d.problem = "serie con demasiadas muestras";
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
        return readAll(f, MAX_SERIES_BYTES);
    }

    /** Lectura acotada (M4): nunca entero sin limite en memoria. */
    private static byte[] readAll(File f, long maxBytes)
            throws Exception {
        if (f.length() > maxBytes) {
            throw new java.io.IOException("fichero demasiado "
                    + "grande (" + f.length() + " bytes, maximo "
                    + maxBytes + "): " + f.getName());
        }
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            long total = 0;
            int r;
            while ((r = in.read(buf)) > 0) {
                total += r;
                if (total > maxBytes) {
                    throw new java.io.IOException("fichero "
                            + "demasiado grande: " + f.getName());
                }
                out.write(buf, 0, r);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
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
        // v4.6: temporal unico: nunca pisar un temporal anterior
        // que pueda ser la unica copia de una escritura interrumpida.
        File tmp = new File(parent, f.getName() + ".tmp-"
                + System.currentTimeMillis() + "-"
                + TMP_COUNTER.incrementAndGet());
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
