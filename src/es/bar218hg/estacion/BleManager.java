package es.bar218hg.estacion;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Capa BLE robusta:
 * - Cola de operaciones GATT estrictamente serializada, una en vuelo,
 *   con timeout por operacion (la original se atascaba sin timeout).
 * - Suscripcion comprobando el descriptor CCCD 2902 (la original escribia
 *   en el primer descriptor sin comprobar su UUID).
 * - Reconexion automatica con espera progresiva y reescaneo si hace falta.
 * - Historico como la original: aislar COMMAND, reescribir su CCCD,
 *   esperar 2 s y escribir el comando; al terminar la cola se
 *   restauran las notificaciones en vivo.
 * - Incluye CH8-11 en la cola en vivo (la original lo dejaba fuera).
 */
@SuppressLint("MissingPermission")
public class BleManager {

    public interface Listener {
        void onLog(String msg);
        void onScanChanged();
        void onConnectionChanged(String status);
        void onFrame(UUID uuid, byte[] data);
        void onServicesDiscovered(String dump);
        /** Servicios descubiertos: si es la estacion BAR218HG
         *  (servicio propietario presente) ya se puede guardar como
         *  estacion conocida; si no, no se guarda nada. */
        void onStationValidated(String address, String name,
                                boolean isStation);
        void onHistoryFrame(byte[] data);
        void onWriteDone(String what, boolean ok);
        /** Comando de historico escrito (o no) en atMs (v4.6):
         *  los temporizadores y la ancla parten de la escritura,
         *  no de cuando se pidio. */
        void onHistoryWriteDone(int dataType, boolean ok, long atMs);
        /** No se pudo leer la configuracion actual de la estacion: la UI
         *  debe pedir confirmacion explicita antes de escribir con ceros. */
        void onSyncConfirmNeeded(String reason);
        /** Resultado final de sincronizar la hora, con verificacion
         *  posterior: resumen claro para la interfaz. nivel: 0 = hora
         *  escrita y ajustes verificados intactos, 1 = escrita pero
         *  sin verificar, 2 = problema (ajustes cambiados o fallo). */
        void onSyncResult(String summary, int nivel);
    }

    public static class Seen {
        public String name;
        public String address;
        public int rssi;
        public long lastSeen;
        public boolean isStation() {
            return name != null && name.contains("IDTW");
        }
        public boolean isPairing() {
            return isStation() && name.endsWith("P");
        }
    }

    private static final long OP_TIMEOUT_MS = 6000;
    private static final long SCAN_PERIOD_MS = 30000;
    // M3: cotas frente a un dispositivo ajeno que anuncie
    // miles de servicios/caracteristicas o encole sin fin.
    // La estacion real usa un puñado de cada cosa.
    private static final int MAX_SERVICES = 32;
    private static final int MAX_CHARS_PER_SERVICE = 64;
    private static final int MAX_CHARS_TOTAL = 256;
    private static final int MAX_DESCRIPTORS_SHOWN = 16;
    private static final int MAX_SUBSCRIBE = 24;
    private static final int MAX_READS = 8;
    private static final int MAX_QUEUE = 64;
    private static final int MAX_FRAME_BYTES = 512;
    private static final int MAX_DUMP_CHARS = 16384;

    /** Nombre anunciado acotado y sin controles (M3). */
    static String cleanName(String name) {
        if (name == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 64; i++) {
            char c = name.charAt(i);
            sb.append(c < 0x20 || c == 0x7F ? ' ' : c);
        }
        return sb.toString().trim();
    }

    private static String capLog(String msg) {
        if (msg == null) return "";
        return msg.length() > 2000
                ? msg.substring(0, 2000) + "…" : msg;
    }

    private final Context ctx;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BluetoothAdapter adapter;

    public final Map<String, Seen> seen = new LinkedHashMap<String, Seen>();
    /** Copia segura de los dispositivos vistos (v4.4). */
    public synchronized List<Seen> seenSnapshot() {
        return new ArrayList<Seen>(seen.values());
    }
    private BluetoothLeScanner scanner;
    private volatile boolean scanning = false;
    private final Runnable scanStop = new Runnable() {
        public void run() {
            stopScan();
            if (!wantConnected && !connected) {
                status("Búsqueda terminada; pulsa Buscar para "
                        + "repetirla");
            }
            // Si esperabamos reconocer la estacion por huella y no ha
            // anunciado, reintentar el escaneo tras una pausa.
            if (wantConnected && !connected && reconnectHash != null
                    && targetAddress == null
                    && (maxReconnectAttempts < 0
                        || hashScanRounds < maxReconnectAttempts)) {
                hashScanRounds++;
                log("La estacion aun no ha anunciado; nuevo escaneo en 10 s");
                handler.postDelayed(new Runnable() {
                    public void run() {
                        if (wantConnected && !connected && targetAddress == null) {
                            startScan();
                        }
                    }
                }, 10000);
            }
        }
    };

    private BluetoothGatt gatt;
    // v4.4: generacion de sesion. Cada conexion nueva y cada cierre
    // la incrementan; todo callback y toda trama entregada al hilo
    // principal comprueban que pertenecen a la sesion actual, para
    // no aceptar lecturas atrasadas de una sesion anterior tras
    // reconectar (ni cerrar la sesion nueva por un callback viejo).
    private volatile int sessionGeneration = 0;
    // v4.4: un solo lock para todo el estado BLE (UI, binder y
    // temporizadores). Los metodos de estado son synchronized y
    // los callbacks entran con synchronized (this) via el helper.
    /** v4.4: todo el estado BLE se toca solo en el hilo principal
     *  (callbacks binder se repostean) y bajo synchronized. */
    private boolean onMainThread() {
        return Looper.myLooper() == Looper.getMainLooper();
    }
    private boolean isCurrentSession(BluetoothGatt g) {
        return g != null && g == gatt;
    }
    private String targetAddress;
    private String targetName;
    // Reconexion sin guardar la MAC en claro: sal + huella SHA-256 de la
    // direccion; al escanear se compara la huella de cada dispositivo.
    private String reconnectSalt;
    private String reconnectHash;
    private volatile boolean wantConnected = false;
    private volatile boolean connected = false;
    private int reconnectAttempt = 0;
    // v4.7 (B2): identidad ajena pendiente de decision: ni
    // historico ni sincronizar hora hasta que el usuario decida.
    private volatile boolean identityBlocked = false;
    // v4.7 (B3): timeouts de conexion/descubrimiento.
    private static final long CONNECT_TIMEOUT_MS = 20000;
    private static final long DISCOVER_TIMEOUT_MS = 15000;
    private Runnable connectTimeout;
    // Ahorro de bateria (v2.7): limite de reintentos automaticos.
    // -1 = sin limite (modo «Mantener conectado»); en los modos de
    // ahorro la UI pone un limite pequeno para no quedarse escaneando
    // ni reconectando en segundo plano gastando bateria de la estacion.
    private int maxReconnectAttempts = -1;
    private int hashScanRounds = 0;
    private Runnable reconnectRunnable;

    private final Map<UUID, BluetoothGattCharacteristic> chars =
            new LinkedHashMap<UUID, BluetoothGattCharacteristic>();

    // Cola GATT serializada
    private static class Op {
        static final int READ = 1, WRITE = 2, DESCRIPTOR = 3;
        int kind;
        BluetoothGattCharacteristic chr;
        BluetoothGattDescriptor desc;
        byte[] value;
        String label;
        boolean syncRead;   // lectura previa a sincronizar la hora
        boolean syncWrite;  // escritura de la trama de hora
        boolean syncVerify; // relectura posterior de verificacion
        boolean syncSubscribe; // CCCD settings: al completar, esperar indicacion
        boolean historyPrepare; // CCCD command: al completar, esperar 2 s
        boolean historyWrite;   // escritura del comando de historico
        boolean historyFallbackTried;
        long historyToken = 0;
        long writeStartedAtMs = 0; // ancla B4: escritura del comando
        int historyDataType = -1;
        int writeTypeOverride = -1;
        long id;
        int generation; // sesion a la que pertenece (v4.4)
    }
    private long nextOpId = 1;
    // v3.12: traza GATT de bajo nivel de la ultima descarga, acotada
    // y sin direccion MAC ni datos personales.
    private final java.util.ArrayDeque<String> gattTrace =
            new java.util.ArrayDeque<String>();
    private long traceStartMs = 0;
    private long lastHistoryFrameTraceMs = 0;
    private final HistoryRequestLogic.Gate historyGate =
            new HistoryRequestLogic.Gate();
    private final Runnable historyWriteAfterPrepare = new Runnable() {
        public void run() { }
    };

    private void notifyHistoryWriteDone(final int dataType,
                                        final boolean ok) {
        notifyHistoryWriteDone(dataType, ok,
                System.currentTimeMillis());
    }

    private void notifyHistoryWriteDone(final int dataType,
                                        final boolean ok,
                                        final long atMs) {
        handler.post(new Runnable() {
            public void run() {
                if (!shutdown) {
                    listener.onHistoryWriteDone(dataType, ok, atMs);
                }
            }
        });
    }
    private volatile boolean syncInProgress = false;
    private volatile boolean shutdown = false;
    // v4.6: generacion de sincronizacion; cada intento emite
    // exactamente un resultado terminal (o confirmacion ceros).
    private int syncGeneration = 0;
    private boolean syncTerminalEmitted = true;
    private boolean syncWriteAcked = false;
    private boolean servicesReady = false;
    // Estado de la sincronizacion en curso para verificar despues:
    // trama anterior (leida o ceros confirmados), trama escrita y
    // descripcion de la hora escrita.
    private byte[] syncBefore;
    private byte[] syncWritten;
    private String syncTimeText;
    private boolean syncForcedZeros;
    // SETTINGS en la BAR218HG real es write+indicate, no legible: la
    // configuracion actual puede llegar por indicacion. Fases de espera:
    private static final int SYNC_IDLE = 0, SYNC_WAIT_BEFORE = 1,
            SYNC_WAIT_VERIFY = 2;
    private int syncPhase = SYNC_IDLE;
    private byte[] lastSettingsFrame; // ultima indicacion settings recibida
    private long lastSettingsAt = 0;
    // v3.11: RSSI de la conexion (no solo del escaneo), para poder
    // distinguir una descarga parcial por distancia de un hueco real.
    private int rssiLast = Integer.MIN_VALUE;
    private int rssiMin = Integer.MAX_VALUE;
    private int rssiMax = Integer.MIN_VALUE;
    private int rssiCount = 0;
    private long rssiLastRequestAt = 0;
    private final Runnable syncIndicationTimeout = new Runnable() {
        public void run() { onSyncIndicationTimeout(); }
    };
    private final LinkedList<Op> queue = new LinkedList<Op>();
    private Op currentOp;
    private Runnable opTimeoutFor(final Op op) {
        return new Runnable() {
            public void run() {
                if (currentOp != op) return;
                trace("timeout GATT op#" + op.id + " " + op.label
                        + " cola=" + queue.size());
                log("Timeout en operacion GATT: " + op.label + " (se cierra la sesion y se reconecta)");
                boolean wasSyncRead = op.syncRead;
                boolean wasSyncWrite = op.syncWrite;
                boolean wasSyncVerify = op.syncVerify;
                boolean wasSyncSubscribe = op.syncSubscribe;
                boolean wasHistoryPrepare = op.historyPrepare;
                currentOp = null;
                // v4.4: la op sigue pendiente en la pila Bluetooth;
                // seguir con la cola casaria callbacks con la op
                // equivocada. Unico estado seguro: cerrar la sesion
                // y reconectar si se queria estar conectado.
                boolean reconnect = wantConnected;
                connected = false;
                closeGatt();
                if (reconnect) scheduleReconnect();
                if (wasSyncSubscribe && syncPhase != SYNC_IDLE) {
                    log("Sincronizar hora: la suscripcion a indicaciones de "
                            + "settings no confirmo; se espera indicacion "
                            + "igualmente unos segundos");
                    armSyncIndicationWait();
                }
                if (wasSyncRead) {
                    syncInProgress = false;
                    syncConfirmNeeded("la lectura de la configuración actual "
                            + "de la estación no respondió (timeout)");
                } else if (wasSyncWrite) {
                    syncResult("Hora " + syncTimeText + " enviada, pero la "
                            + "estación no confirmó la escritura (timeout): "
                            + "no queda probada ni verificada.", 2);
                } else if (wasSyncVerify) {
                    syncResult("Hora " + syncTimeText + " escrita. No se "
                            + "pudo verificar después que los demás ajustes "
                            + "quedaran intactos (la relectura no respondió).", 1);
                }
                // Sin pump(): la sesion se cerro por el timeout.
            }
        };
    }
    private Runnable currentOpTimeout;

    public BleManager(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
    }

    public boolean hasAdapter() { return adapter != null; }
    public boolean isEnabled() { return adapter != null && adapter.isEnabled(); }
    public boolean isScanning() { return scanning; }
    public boolean isConnected() { return connected; }
    public boolean isWantConnected() { return wantConnected; }
    public boolean isSyncInProgress() { return syncInProgress; }

    /** Última trama SETTINGS recibida por indicación en esta conexión
     *  (se limpia al desconectar), o null si aún no llegó ninguna.
     *  La usa la protección v3.0: si la hora de la estación difiere
     *  más de 2 horas de la del móvil, no se importa histórico. */
    public byte[] lastSettingsFrame() {
        return lastSettingsFrame != null ? lastSettingsFrame.clone() : null;
    }
    public long lastSettingsAt() { return lastSettingsAt; }

    /** Pide el RSSI de la conexion actual (con freno de 2 s). */
    public void requestRssi() {
        if (!connected || gatt == null) return;
        long now = System.currentTimeMillis();
        if (now - rssiLastRequestAt < 2000) return;
        rssiLastRequestAt = now;
        trace("peticion RSSI (fuera de la rafaga de historico)");
        try { gatt.readRemoteRssi(); } catch (Exception ignored) {}
    }

    public void resetRssiStats() {
        rssiLast = Integer.MIN_VALUE;
        rssiMin = Integer.MAX_VALUE;
        rssiMax = Integer.MIN_VALUE;
        rssiCount = 0;
        rssiLastRequestAt = 0;
    }

    /** "ultimo -71 dBm, minimo -88, maximo -65, 4 lecturas" o aviso. */
    public String rssiText() {
        if (rssiCount == 0) return "sin lecturas de RSSI en conexión";
        return "último " + rssiLast + " dBm, mínimo " + rssiMin
                + " dBm, máximo " + rssiMax + " dBm, "
                + rssiCount + (rssiCount == 1 ? " lectura" : " lecturas");
    }

    public void beginHistoryTrace() {
        gattTrace.clear();
        traceStartMs = System.currentTimeMillis();
        lastHistoryFrameTraceMs = 0;
        trace("inicio traza descarga; conectado=" + connected
                + " cola=" + queue.size()
                + " enVuelo=" + (currentOp == null ? "-"
                        : currentOp.label));
    }

    public String historyTraceText() {
        StringBuilder sb = new StringBuilder();
        sb.append("Traza GATT de la descarga (sin MAC):\n");
        for (String line : gattTrace) sb.append(line).append("\n");
        return sb.toString();
    }

    private void trace(String msg) {
        long now = System.currentTimeMillis();
        if (traceStartMs == 0) traceStartMs = now;
        String line = "+" + (now - traceStartMs) + " ms "
                + capLog(msg);
        gattTrace.addLast(line);
        while (gattTrace.size() > 900) gattTrace.removeFirst();
    }

    /** Limite de reintentos automaticos; -1 = sin limite. */
    public void setMaxReconnectAttempts(int max) {
        maxReconnectAttempts = max;
    }
    public String targetAddress() { return targetAddress; }

    /** Bloquea historico/hora mientras se decide una ajena (B2). */
    public void setIdentityBlocked(boolean blocked) {
        identityBlocked = blocked;
    }

    public boolean isIdentityBlocked() { return identityBlocked; }

    /**
     * Olvida una estacion rechazada (v4.7, B2): antes quedaba como
     * targetAddress y «Reconectar» volvia a ella y descargaba en
     * el archivo de la conocida sin dialogo. La huella de la
     * conocida no se toca.
     */
    public synchronized void forgetTargetIf(String address) {
        if (address != null && address.equalsIgnoreCase(
                targetAddress == null ? "" : targetAddress)) {
            targetAddress = null;
            targetName = null;
            wantConnected = false;
            cancelReconnect();
            log("Estacion rechazada olvidada; no se reconectara "
                    + "a ella");
        }
        identityBlocked = false;
    }
    public String targetName() { return targetName; }

    /** ¿Hay una estacion conocida a la que reconectar sin buscar? */
    public boolean hasKnownStation() {
        return targetAddress != null
                || (reconnectSalt != null && reconnectHash != null);
    }

    private void log(final String msg) {
        if (shutdown) return;
        final String capped = capLog(msg);
        handler.post(new Runnable() {
            public void run() {
                if (!shutdown) listener.onLog(capped);
            }
        });
    }

    private void status(final String s) {
        if (shutdown) return;
        final String capped = capLog(s);
        handler.post(new Runnable() {
            public void run() {
                if (!shutdown) listener.onConnectionChanged(capped);
            }
        });
    }

    // ---------------- Escaneo ----------------

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(final int callbackType,
                                 final ScanResult result) {
            if (!onMainThread()) {
                handler.post(new Runnable() {
                    public void run() {
                        onScanResult(callbackType, result);
                    }
                });
                return;
            }
            BluetoothDevice d = result.getDevice();
            if (d == null) return;
            String name = null;
            try {
                if (result.getScanRecord() != null) name = result.getScanRecord().getDeviceName();
                if (name == null) name = d.getName();
            } catch (SecurityException ignored) {
            }
            Seen s = seen.get(d.getAddress());
            if (s == null) {
                s = new Seen();
                s.address = d.getAddress();
                seen.put(s.address, s);
                // v4.4: cota de memoria/direcciones retenidas.
                while (seen.size() > 200) {
                    String oldest = seen.keySet().iterator().next();
                    if (oldest.equals(s.address)) break;
                    seen.remove(oldest);
                }
                if (name != null && name.contains("IDTW")) {
                    log("Estacion detectada: \"" + name + "\" (direccion oculta)"
                            + " RSSI " + result.getRssi());
                }
            }
            if (name != null) s.name = cleanName(name);
            s.rssi = result.getRssi();
            s.lastSeen = System.currentTimeMillis();
            // Reconexion por reescaneo: si buscabamos la estacion, conectar ya
            if (wantConnected && !connected && targetAddress != null
                    && targetAddress.equalsIgnoreCase(s.address)) {
                stopScan();
                connectInternal(d);
                return;
            }
            // Reconexion por huella (MAC no guardada en claro)
            if (wantConnected && !connected && reconnectHash != null
                    && reconnectHash.equals(addressHash(reconnectSalt, s.address))) {
                targetAddress = s.address;
                if (s.name != null) targetName = s.name;
                log("Estacion reconocida por huella, reconectando");
                stopScan();
                connectInternal(d);
                return;
            }
            handler.post(new Runnable() {
                public void run() { listener.onScanChanged(); }
            });
        }

        @Override
        public void onScanFailed(final int errorCode) {
            if (!onMainThread()) {
                handler.post(new Runnable() {
                    public void run() { onScanFailed(errorCode); }
                });
                return;
            }
            scanning = false;
            handler.removeCallbacks(scanStop);
            log("Fallo de escaneo BLE, codigo " + errorCode);
            status("Escaneo detenido (error " + errorCode
                    + "); pulsa Buscar para reintentarlo");
            handler.post(new Runnable() {
                public void run() {
                    if (!shutdown) listener.onScanChanged();
                }
            });
        }
    };

    public synchronized void startScan() {
        if (shutdown) return;
        if (adapter == null) {
            log("Este movil no tiene Bluetooth");
            status("Sin Bluetooth en este móvil");
            return;
        }
        if (!adapter.isEnabled()) {
            log("Bluetooth apagado");
            status("Bluetooth apagado; actívalo y pulsa Buscar");
            return;
        }
        if (scanning) return;
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            log("Sin escaner BLE");
            status("Sin escáner BLE en este móvil");
            return;
        }
        // SCAN_MODE_BALANCED en vez de LOW_LATENCY: la estacion anuncia
        // a menudo y se detecta igual, gastando menos bateria del movil.
        // El escaneo se detiene en cuanto conecta (connect/scanCallback).
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                .build();
        try {
            scanner.startScan(null, settings, scanCallback);
            scanning = true;
            log("Escaneando dispositivos BLE cercanos (30 s)...");
            handler.removeCallbacks(scanStop);
            handler.postDelayed(scanStop, SCAN_PERIOD_MS);
        } catch (SecurityException e) {
            scanning = false;
            log("Sin permiso de escaneo: " + e.getMessage());
            status("Sin permiso Bluetooth; concédelo y pulsa Buscar");
        }
        if (!shutdown) listener.onScanChanged();
    }

    public synchronized void stopScan() {
        handler.removeCallbacks(scanStop);
        if (scanning && scanner != null) {
            try { scanner.stopScan(scanCallback); } catch (Exception ignored) {}
        }
        scanning = false;
        listener.onScanChanged();
    }

    // ---------------- Conexion ----------------

    public synchronized void connect(String address, String name) {
        if (address == null
                || !BluetoothAdapter.checkBluetoothAddress(address)) {
            log("Direccion Bluetooth no valida; no se conecta");
            return;
        }
        if (adapter == null) {
            wantConnected = false;
            log("Este movil no tiene Bluetooth");
            status("Sin Bluetooth en este móvil");
            return;
        }
        wantConnected = true;
        reconnectAttempt = 0;
        targetAddress = address;
        targetName = cleanName(name);
        stopScan();
        BluetoothDevice d;
        try {
            d = adapter.getRemoteDevice(address);
        } catch (Exception e) {
            log("No se pudo preparar la conexion: " + e.getMessage());
            return;
        }
        connectInternal(d);
    }

    private synchronized void connectInternal(BluetoothDevice d) {
        closeGatt();
        sessionGeneration++;
        status("Conectando a " + (targetName != null ? targetName
                : Protocol.maskedAddress(targetAddress)) + "...");
        log("Conectando a " + Protocol.maskedAddress(d.getAddress()));
        try {
            gatt = d.connectGatt(ctx, false, gattCallback,
                    BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException e) {
            log("Sin permiso Bluetooth para conectar");
            gatt = null;
            wantConnected = false;
            connected = false;
            status("Sin permiso Bluetooth; concédelo y pulsa "
                    + "Reconectar");
            return;
        }
        if (gatt == null) {
            log("connectGatt devolvio null");
            status("No se pudo iniciar la conexión; reintentando…");
            scheduleReconnect();
            return;
        }
        armConnectTimeout(sessionGeneration, CONNECT_TIMEOUT_MS,
                "conectar");
    }

    /** Timeout connect/discover (v4.7, B3): sin el, una sesion que
     *  nunca conecta ni descubre quedaba zombi y el limite de
     *  reconexiones nunca actuaba. */
    private void armConnectTimeout(final int generation,
                                   long delayMs,
                                   final String phase) {
        if (connectTimeout != null) {
            handler.removeCallbacks(connectTimeout);
        }
        connectTimeout = new Runnable() {
            public void run() {
                if (generation != sessionGeneration
                        || servicesReady || shutdown) return;
                log("Timeout al " + phase + " (" + delayMs
                        + " ms); se cierra y cuenta como intento");
                boolean reconnect = wantConnected;
                connected = false;
                closeGatt();
                if (reconnect) scheduleReconnect();
                else status("Desconectado");
            }
        };
        handler.postDelayed(connectTimeout, delayMs);
    }

    private void cancelConnectTimeout() {
        if (connectTimeout != null) {
            handler.removeCallbacks(connectTimeout);
            connectTimeout = null;
        }
    }

    /** Huella con sal de una direccion BLE, para no guardarla en claro. */
    public static String addressHash(String salt, String address) {
        if (!HistoryUi.validSalt(salt) || address == null) return "";
        try {
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((salt + "|" + address.toUpperCase(
                    java.util.Locale.ROOT)).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Reconectar reconociendo la estacion por su huella al escanear. */
    public synchronized void reconnectByHash(String salt, String hash, String name) {
        if (hash == null || hash.length() == 0) {
            log("Sin huella valida de la estacion; no se reconecta");
            return;
        }
        wantConnected = true;
        reconnectAttempt = 0;
        hashScanRounds = 0;
        reconnectSalt = salt;
        reconnectHash = hash;
        targetName = cleanName(name);
        status("Buscando la estación conocida...");
        startScan();
    }

    public void disconnect() {
        disconnectInternal("Desconectado");
    }

    /** v4.4: parada total al destruir la actividad. */
    public synchronized void shutdown() {
        shutdown = true;
        wantConnected = false;
        cancelReconnect();
        handler.removeCallbacksAndMessages(null);
        stopScan();
        if (gatt != null) {
            try { gatt.disconnect(); } catch (Exception ignored) {}
        }
        closeGatt();
        connected = false;
    }

    /**
     * Desconexion limpia por ahorro de bateria: se suelta la estacion
     * pero se conserva su identidad solo en memoria (nunca en disco en
     * claro) para poder reconectar sin volver a escanear.
     */
    public void disconnectForBattery() {
        disconnectInternal("Desconectado (ahorro de batería)");
    }

    private synchronized void disconnectInternal(String statusText) {
        wantConnected = false;
        cancelReconnect();
        stopScan();
        if (gatt != null) {
            try { gatt.disconnect(); } catch (Exception ignored) {}
        }
        closeGatt();
        connected = false;
        status(statusText);
    }

    /**
     * Reconectar con la estacion ya conocida en esta sesion, sin
     * escanear si su direccion sigue en memoria. Devuelve false si no
     * se conoce ninguna y hay que buscarla por huella.
     */
    public synchronized boolean reconnectKnown() {
        if (connected) return true;
        if (targetAddress != null && adapter != null) {
            wantConnected = true;
            reconnectAttempt = 0;
            stopScan();
            connectInternal(adapter.getRemoteDevice(targetAddress));
            return true;
        }
        if (reconnectSalt != null && reconnectHash != null) {
            reconnectByHash(reconnectSalt, reconnectHash, targetName);
            return true;
        }
        return false;
    }

    private synchronized void closeGatt() {
        cancelConnectTimeout();
        sessionGeneration++;
        connected = false;
        trace("cierre GATT; cola=" + queue.size()
                + " enVuelo=" + (currentOp == null ? "-"
                        : currentOp.label));
        queue.clear();
        currentOp = null;
        servicesReady = false;
        historyGate.reset();
        handler.removeCallbacks(historyWriteAfterPrepare);
        if (syncInProgress && !syncTerminalEmitted) {
            // v4.6: siempre resultado, tambien desconectar antes
            // de escribir. Dia sincronizado solo con escritura
            // probada (ack): nivel 1 = escrita sin verificar,
            // nivel 2 = no probada.
            syncResult(syncWriteAcked
                    ? "Hora escrita, pero la desconexión impidió "
                            + "verificar que los demás ajustes "
                            + "quedaran intactos."
                    : "Sincronización interrumpida por la "
                            + "desconexión antes de probar la "
                            + "escritura; la hora no queda ajustada.",
                    syncWriteAcked ? 1 : 2);
        }
        syncInProgress = false;
        syncPhase = SYNC_IDLE;
        lastSettingsFrame = null;
        // El RSSI se conserva tras desconectar para el diagnostico
        // de la ultima descarga; se reinicia al empezar otra cola.
        handler.removeCallbacks(syncIndicationTimeout);
        if (currentOpTimeout != null) handler.removeCallbacks(currentOpTimeout);
        chars.clear();
        if (gatt != null) {
            try { gatt.close(); } catch (Exception ignored) {}
            gatt = null;
        }
    }

    private synchronized void scheduleReconnect() {
        if (!wantConnected || targetAddress == null) return;
        cancelReconnect();
        if (maxReconnectAttempts >= 0
                && reconnectAttempt >= maxReconnectAttempts) {
            // Modo de ahorro: no quedarse reconectando solo. La
            // estacion guarda 7 dias de historico, asi que no se
            // pierde nada por esperar a que el usuario reconecte.
            wantConnected = false;
            status("Desconectado");
            log("Sin mas reintentos automaticos (ahorro de bateria); "
                    + "pulsa Reconectar cuando quieras");
            return;
        }
        reconnectAttempt++;
        long[] waits = {2000, 5000, 10000, 20000, 30000};
        long wait = waits[Math.min(reconnectAttempt - 1, waits.length - 1)];
        status("Reconectando en " + (wait / 1000) + " s (intento " + reconnectAttempt + ")...");
        log("Reconexion automatica en " + (wait / 1000) + " s, intento " + reconnectAttempt);
        reconnectRunnable = new Runnable() {
            public void run() {
                if (!wantConnected || connected) return;
                if (reconnectAttempt >= 3) {
                    // Reescaneo: conectar en cuanto la estacion anuncie
                    log("Reescaneando para localizar la estacion...");
                    startScan();
                    // Y si no aparece, reintentar conexion directa despues
                    handler.postDelayed(new Runnable() {
                        public void run() {
                            if (wantConnected && !connected && !scanning) {
                                scheduleReconnect();
                            }
                        }
                    }, SCAN_PERIOD_MS + 1000);
                } else if (adapter != null) {
                    connectInternal(adapter.getRemoteDevice(targetAddress));
                }
            }
        };
        handler.postDelayed(reconnectRunnable, wait);
    }

    private synchronized void cancelReconnect() {
        if (reconnectRunnable != null) {
            handler.removeCallbacks(reconnectRunnable);
            reconnectRunnable = null;
        }
    }

    // ---------------- Cola GATT ----------------

    private synchronized boolean enqueue(Op op) {
        op.id = nextOpId++;
        op.generation = sessionGeneration;
        // M3: cola acotada. Al rechazar, la op recibe el mismo
        // fin terminal que si no hubiera arrancado: nada queda
        // esperando un callback que nunca llegara.
        if (queue.size() >= MAX_QUEUE) {
            trace("cola GATT llena (" + MAX_QUEUE
                    + "); op rechazada: " + op.label);
            failOp(op, "cola GATT llena");
            return false;
        }
        queue.add(op);
        trace("encola op#" + op.id + " " + op.label
                + " cola=" + queue.size()
                + " enVuelo=" + (currentOp == null ? "-"
                        : currentOp.label));
        pump();
        return true;
    }

    /** Fin terminal de una op que no arranco (o no cupo). */
    private synchronized void failOp(Op op, String why) {
        log("No se pudo iniciar: " + op.label + " (" + why + ")");
        if (op.historyPrepare
                && historyGate.isCurrent(op.historyToken)) {
            scheduleHistoryWrite(op.historyToken);
        }
        if (op.historyWrite) {
            if (historyGate.writeFinished(op.historyToken,
                    false, op.historyFallbackTried)) {
                enqueueHistoryWrite(true, op.historyToken);
            } else if (historyGate.pendingToken() == 0) {
                notifyHistoryWriteDone(op.historyDataType, false,
                        op.writeStartedAtMs);
            }
        }
        if (op.syncRead) {
            syncInProgress = false;
            syncConfirmNeeded("no se pudo iniciar la lectura de la "
                    + "configuración actual de la estación");
        }
        if (op.syncWrite) {
            syncResult("No se pudo enviar la hora a la estación.", 2);
        }
        if (op.syncVerify) {
            syncResult("Hora " + syncTimeText + " escrita. No se "
                    + "pudo verificar después que los demás ajustes "
                    + "quedaran intactos (no se pudo iniciar la relectura).", 1);
        }
        if (op.syncSubscribe && syncPhase != SYNC_IDLE) {
            armSyncIndicationWait();
        }
    }

    private synchronized void pump() {
        if (currentOp != null || gatt == null) return;
        final Op op = queue.poll();
        if (op == null) return;
        if (op.generation != sessionGeneration) {
            trace("op de sesion anterior descartada: " + op.label);
            pump();
            return;
        }
        currentOp = op;
        if (op.historyWrite) {
            op.writeStartedAtMs = System.currentTimeMillis();
        }
        boolean started = false;
        String detail = "";
        try {
            if (op.kind == Op.READ) {
                detail = "read " + Protocol.shortUuid(op.chr.getUuid());
                started = gatt.readCharacteristic(op.chr);
            } else if (op.kind == Op.WRITE) {
                int props = op.chr.getProperties();
                int writeType = op.writeTypeOverride >= 0
                        ? op.writeTypeOverride
                        : (props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                        ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
                op.chr.setWriteType(writeType);
                detail = "write " + Protocol.shortUuid(op.chr.getUuid())
                        + " props=" + props + " tipo="
                        + (writeType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                                ? "con-respuesta" : "sin-respuesta")
                        + " bytes=" + Protocol.hexDiagnostic(
                                op.chr.getUuid(), op.value);
                started = gatt.writeCharacteristic(op.chr, op.value,
                        writeType) == BluetoothGatt.GATT_SUCCESS;
            } else if (op.kind == Op.DESCRIPTOR) {
                detail = "descriptor " + Protocol.shortUuid(op.desc.getUuid())
                        + " de " + Protocol.shortUuid(
                                op.desc.getCharacteristic().getUuid())
                        + " props=" + op.desc.getCharacteristic().getProperties()
                        + " bytes=" + Protocol.hexDiagnostic(
                                op.desc.getCharacteristic().getUuid(),
                                op.value);
                started = gatt.writeDescriptor(op.desc, op.value)
                        == BluetoothGatt.GATT_SUCCESS;
            }
        } catch (Exception e) {
            log("Excepcion en operacion " + op.label + ": " + e.getMessage());
            detail += " excepcion=" + e.getMessage();
        }
        trace("inicia op#" + op.id + " " + op.label + " " + detail
                + " arrancada=" + started + " cola=" + queue.size());
        if (!started) {
            currentOp = null;
            failOp(op, "la pila Bluetooth lo rechazo");
            pump();
            return;
        }
        if (currentOpTimeout != null) {
            handler.removeCallbacks(currentOpTimeout);
        }
        currentOpTimeout = opTimeoutFor(op);
        handler.postDelayed(currentOpTimeout, OP_TIMEOUT_MS);
        if (op.kind == Op.WRITE
                && op.chr.getWriteType()
                        == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) {
            handler.postDelayed(new Runnable() {
                public void run() {
                    if (currentOp != op) return;
                    boolean wasSyncWrite = op.syncWrite;
                    if (op.historyWrite
                            && historyGate.isCurrent(op.historyToken)) {
                        historyGate.writeFinished(op.historyToken,
                                true, true);
                        notifyHistoryWriteDone(op.historyDataType, true,
                                op.writeStartedAtMs);
                    }
                    finishOp(op, "sin respuesta");
                    if (wasSyncWrite) onSyncWriteDone(true, false);
                }
            }, 150);
        }
    }

    private synchronized boolean finishOp(Op expected, String how) {
        if (currentOp == null || currentOp != expected) {
            trace("callback tardio/ajeno ignorado (" + how + "); enVuelo="
                    + (currentOp == null ? "-" : currentOp.label));
            return false;
        }
        trace("fin op#" + expected.id + " " + expected.label
                + " (" + how + ") cola=" + queue.size());
        if (currentOpTimeout != null) {
            handler.removeCallbacks(currentOpTimeout);
        }
        currentOp = null;
        pump();
        return true;
    }

    private void enqueueRead(BluetoothGattCharacteristic c, String label) {
        Op op = new Op();
        op.kind = Op.READ;
        op.chr = c;
        op.label = label;
        enqueue(op);
    }



    private void enqueueDescriptor(BluetoothGattDescriptor d, byte[] value, String label) {
        Op op = new Op();
        op.kind = Op.DESCRIPTOR;
        op.desc = d;
        op.value = value;
        op.label = label;
        enqueue(op);
    }

    // ---------------- Activacion tras descubrir servicios ----------------

    private synchronized void onServicesReady(BluetoothGatt g) {
        // M1/M3: descubrimiento acotado y sin duplicados que
        // sobrescriban. Solo cuentan las caracteristicas dentro
        // de su servicio esperado; un UUID propietario en otro
        // servicio (clon parcial) se ignora. La estacion solo se
        // valida con el perfil completo (ver Protocol).
        StringBuilder dump = new StringBuilder();
        List<BluetoothGattCharacteristic> toSubscribe =
                new ArrayList<BluetoothGattCharacteristic>();
        List<BluetoothGattCharacteristic> toSubscribeExtra =
                new ArrayList<BluetoothGattCharacteristic>();
        List<BluetoothGattCharacteristic> toRead =
                new ArrayList<BluetoothGattCharacteristic>();
        java.util.Map<UUID, Integer> proprietaryCounts =
                new LinkedHashMap<UUID, Integer>();
        java.util.Set<UUID> seenUuids =
                new java.util.HashSet<UUID>();
        int duplicates = 0;
        int charsSeen = 0;
        boolean truncated = false;
        List<BluetoothGattService> services = g.getServices();
        if (services == null) services =
                new ArrayList<BluetoothGattService>();
        java.util.List<UUID> serviceUuids = new ArrayList<UUID>();
        int serviceCount = 0;
        for (BluetoothGattService svc : services) {
            if (++serviceCount > MAX_SERVICES) {
                truncated = true;
                break;
            }
            UUID svcUuid = svc.getUuid();
            serviceUuids.add(svcUuid);
            boolean proprietary = Protocol.SERVICE.equals(svcUuid);
            boolean dis = Protocol.DIS_SERVICE.equals(svcUuid);
            boolean batterySvc =
                    Protocol.BATTERY_SERVICE.equals(svcUuid);
            appendDump(dump, "Servicio "
                    + Protocol.shortUuid(svcUuid) + "\n");
            List<BluetoothGattCharacteristic> charsList =
                    svc.getCharacteristics();
            if (charsList == null) continue;
            int inService = 0;
            for (BluetoothGattCharacteristic c : charsList) {
                if (++inService > MAX_CHARS_PER_SERVICE
                        || ++charsSeen > MAX_CHARS_TOTAL) {
                    truncated = true;
                    break;
                }
                UUID uuid = c.getUuid();
                if (proprietary) {
                    Integer n = proprietaryCounts.get(uuid);
                    proprietaryCounts.put(uuid,
                            n == null ? 1 : n + 1);
                }
                int p = c.getProperties();
                StringBuilder line = new StringBuilder();
                line.append("  ").append(Protocol.shortUuid(uuid));
                String kn = Protocol.knownName(uuid);
                if (kn.length() > 0) {
                    line.append(" (").append(kn).append(')');
                }
                line.append(" props=").append(propsText(p));
                List<BluetoothGattDescriptor> descs =
                        c.getDescriptors();
                if (descs != null) {
                    int shown = 0;
                    for (BluetoothGattDescriptor d : descs) {
                        if (++shown > MAX_DESCRIPTORS_SHOWN) break;
                        line.append(" desc=")
                                .append(Protocol.shortUuid(
                                        d.getUuid()));
                    }
                }
                line.append('\n');
                appendDump(dump, line.toString());
                boolean inExpectedService = proprietary
                        || (batterySvc
                                && Protocol.BATTERY.equals(uuid))
                        || (dis && isDisChar(uuid));
                if (!inExpectedService) continue;
                if (!seenUuids.add(uuid)) {
                    // Duplicado: manda la primera; la segunda ni
                    // se guarda ni se suscribe ni se lee.
                    duplicates++;
                    continue;
                }
                chars.put(uuid, c);
                boolean notify = (p
                        & BluetoothGattCharacteristic
                                .PROPERTY_NOTIFY) != 0;
                boolean indicate = (p
                        & BluetoothGattCharacteristic
                                .PROPERTY_INDICATE) != 0;
                boolean read = (p
                        & BluetoothGattCharacteristic
                                .PROPERTY_READ) != 0;
                boolean hasCccd = c.getDescriptor(Protocol.CCCD)
                        != null;
                if ((notify || indicate) && hasCccd
                        && (proprietary
                                || Protocol.BATTERY.equals(uuid))) {
                    if (kn.length() > 0) toSubscribe.add(c);
                    else toSubscribeExtra.add(c);
                } else if (read && (dis
                        || Protocol.BATTERY.equals(uuid))) {
                    if (toRead.size() < MAX_READS) toRead.add(c);
                }
            }
            if (truncated && charsSeen > MAX_CHARS_TOTAL) break;
        }
        while (toSubscribe.size() < MAX_SUBSCRIBE
                && !toSubscribeExtra.isEmpty()) {
            toSubscribe.add(toSubscribeExtra.remove(0));
        }
        if (toSubscribe.size() > MAX_SUBSCRIBE) {
            toSubscribe = new ArrayList<BluetoothGattCharacteristic>(
                    toSubscribe.subList(0, MAX_SUBSCRIBE));
            truncated = true;
        }
        if (truncated) {
            appendDump(dump, "… (descubrimiento acotado)\n");
        }
        final String dumpText = dump.toString();
        final boolean isStation =
                Protocol.hasStationService(serviceUuids)
                        && Protocol.stationProfileOk(
                                proprietaryCounts);
        final String addr = targetAddress;
        final String name = targetName;
        final int generation = sessionGeneration;
        handler.post(new Runnable() {
            public void run() {
                if (generation != sessionGeneration || shutdown) return;
                listener.onServicesDiscovered(dumpText);
                listener.onStationValidated(addr, name, isStation);
            }
        });
        if (!isStation) {
            // v4.6/M1: sin perfil BAR218HG completo se
            // desconecta ya, sin suscripciones ni guardar
            // identidad ni consumir intento diario.
            log("El dispositivo no expone el perfil BAR218HG "
                    + "completo; desconectando sin guardar nada");
            wantConnected = false;
            connected = false;
            closeGatt();
            status("Ese dispositivo no es una BAR218HG; "
                    + "desconectado");
            return;
        }
        servicesReady = true;
        cancelConnectTimeout();
        reconnectAttempt = 0; // servicios BAR218HG validados (B3)
        hashScanRounds = 0;
        log("Servicios descubiertos: " + services.size()
                + ", suscripciones: " + toSubscribe.size()
                + ", lecturas: " + toRead.size()
                + (duplicates > 0
                        ? ", duplicados ignorados: " + duplicates
                        : ""));

        // 1) Lecturas DIS/bateria. 2) Suscripciones (incluye
        // CH8-11, command, settings y desconocidas del servicio
        // propietario, acotadas). Todo por la cola serializada.
        for (BluetoothGattCharacteristic c : toRead) {
            enqueueRead(c, "leer " + Protocol.shortUuid(c.getUuid()));
        }
        for (BluetoothGattCharacteristic c : toSubscribe) {
            subscribe(c);
        }
        status("Conectado a " + (targetName != null ? targetName
                : Protocol.maskedAddress(targetAddress))
                + " - recibiendo datos");
    }

    private static void appendDump(StringBuilder dump, String text) {
        if (dump.length() + text.length() <= MAX_DUMP_CHARS) {
            dump.append(text);
        }
    }

    private static boolean isDisChar(UUID uuid) {
        return Protocol.MODEL.equals(uuid)
                || Protocol.FIRMWARE.equals(uuid)
                || Protocol.HARDWARE.equals(uuid)
                || Protocol.MANUFACTURER.equals(uuid);
    }

    /** La caracteristica viene de su servicio esperado (M1):
     *  un UUID propietario en otro servicio no entrega tramas. */
    private static boolean fromExpectedService(
            BluetoothGattCharacteristic c) {
        if (c == null || c.getService() == null) return false;
        UUID svc = c.getService().getUuid();
        UUID uuid = c.getUuid();
        if (Protocol.isProprietary(uuid)) {
            return Protocol.SERVICE.equals(svc);
        }
        if (Protocol.BATTERY.equals(uuid)) {
            return Protocol.BATTERY_SERVICE.equals(svc);
        }
        if (isDisChar(uuid)) {
            return Protocol.DIS_SERVICE.equals(svc);
        }
        return false;
    }

    /** Callback de la op en vuelo: mismo UUID y mismo servicio. */
    private static boolean sameChar(BluetoothGattCharacteristic a,
                                    BluetoothGattCharacteristic b) {
        return a != null && b != null
                && a.getUuid().equals(b.getUuid())
                && a.getService() != null && b.getService() != null
                && a.getService().getUuid()
                        .equals(b.getService().getUuid());
    }

    private String propsText(int p) {
        StringBuilder sb = new StringBuilder();
        if ((p & BluetoothGattCharacteristic.PROPERTY_READ) != 0) sb.append("read ");
        if ((p & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) sb.append("write ");
        if ((p & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) sb.append("writeNoResp ");
        if ((p & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) sb.append("notify ");
        if ((p & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) sb.append("indicate ");
        return sb.toString().trim() + " (" + p + ")";
    }

    /** B3: sin permiso, setCharacteristicNotification lanza
     *  SecurityException; antes eso tumbaba el callback. */
    private boolean setNotification(BluetoothGattCharacteristic c,
                                    boolean on) {
        if (gatt == null || c == null) return false;
        try {
            return gatt.setCharacteristicNotification(c, on);
        } catch (SecurityException e) {
            log("Sin permiso Bluetooth para notificaciones de "
                    + Protocol.shortUuid(c.getUuid()));
            return false;
        } catch (Exception e) {
            log("Fallo al ajustar notificaciones de "
                    + Protocol.shortUuid(c.getUuid()) + ": "
                    + e.getMessage());
            return false;
        }
    }

    private void subscribe(BluetoothGattCharacteristic c) {
        if (gatt == null) return;
        boolean ok = setNotification(c, true);
        trace("notificacion local ON " + Protocol.shortUuid(c.getUuid())
                + " props=" + c.getProperties() + " ok=" + ok);
        BluetoothGattDescriptor cccd = c.getDescriptor(Protocol.CCCD);
        if (cccd == null) {
            log("Sin CCCD 2902 en " + Protocol.shortUuid(c.getUuid())
                    + " (notificacion local=" + ok + ")");
            return;
        }
        int p = c.getProperties();
        byte[] value = (p & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                && (p & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0
                ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
        enqueueDescriptor(cccd, value, "CCCD " + Protocol.shortUuid(c.getUuid()));
    }

    // ---------------- Comandos ----------------

    private void beginSyncAttempt() {
        syncGeneration++;
        syncTerminalEmitted = false;
        syncWriteAcked = false;
    }

    private void syncConfirmNeeded(final String reason) {
        if (syncTerminalEmitted) return;
        syncTerminalEmitted = true;
        syncInProgress = false;
        syncPhase = SYNC_IDLE;
        handler.removeCallbacks(syncIndicationTimeout);
        log("Sincronizar hora: NO se escribe a ciegas (" + reason + ")");
        final int gen = syncGeneration;
        handler.post(new Runnable() {
            public void run() {
                if (!shutdown && gen == syncGeneration) {
                    listener.onSyncConfirmNeeded(reason);
                }
            }
        });
    }

    /**
     * Sincronizacion segura: primero se lee la caracteristica SETTINGS y
     * se sustituyen solo los bytes de fecha/hora, preservando el resto de
     * la configuracion que tenga la estacion. Si no es legible, la lectura
     * falla o la trama no mide 20 bytes, no se escribe nada y la UI pide
     * confirmacion explicita para escribir con ceros (syncTimeForceZeros).
     */
    public synchronized boolean syncTime() {
        if (identityBlocked) {
            log("Sincronizar hora: identidad pendiente de "
                    + "decision; no se toca la estacion ajena");
            return false;
        }
        BluetoothGattCharacteristic c = chars.get(Protocol.SETTINGS);
        if (!connected || !servicesReady || c == null) {
            log("Sincronizar hora: sin conexion o sin caracteristica settings");
            return false;
        }
        if (syncInProgress) {
            log("Sincronizar hora: ya hay una sincronizacion en curso");
            return true;
        }
        if (!historyGate.syncAllowed(false)) {
            log("Sincronizar hora: espera a que termine el historico");
            return false;
        }
        int props = c.getProperties();
        beginSyncAttempt();
        syncInProgress = true;
        if ((props & BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
            log("Sincronizar hora: leyendo primero la configuracion actual...");
            Op op = new Op();
            op.kind = Op.READ;
            op.chr = c;
            op.label = "leer settings antes de sincronizar";
            op.syncRead = true;
            enqueue(op);
            return true;
        }
        if ((props & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                || (props & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            // BAR218HG real: write+indicate. Resuscribirse (como hacia la
            // original antes de escribir) y esperar a que la estacion
            // mande su configuracion actual por indicacion.
            syncPhase = SYNC_WAIT_BEFORE;
            log("Sincronizar hora: settings no es legible (propiedades "
                    + propsText(props) + "); suscribiendose a sus "
                    + "indicaciones y esperando la configuracion actual...");
            if (!enqueueSettingsSubscribe(c)) armSyncIndicationWait();
            return true;
        }
        syncInProgress = false;
        syncConfirmNeeded("la característica de configuración no es "
                + "legible ni notifica (propiedades " + propsText(props) + ")");
        return true;
    }

    /** Encola la (re)suscripcion CCCD de SETTINGS por la cola serializada.
     *  Devuelve false si no hay CCCD y hay que esperar sin mas. */
    private boolean enqueueSettingsSubscribe(BluetoothGattCharacteristic c) {
        if (gatt == null) return false;
        if (!setNotification(c, true)) return false;
        BluetoothGattDescriptor cccd = c.getDescriptor(Protocol.CCCD);
        if (cccd == null) {
            log("Sincronizar hora: settings sin descriptor CCCD 2902");
            return false;
        }
        int p = c.getProperties();
        byte[] value = (p & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                && (p & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0
                ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
        Op op = new Op();
        op.kind = Op.DESCRIPTOR;
        op.desc = cccd;
        op.value = value;
        op.label = "CCCD settings (sincronizar hora)";
        op.syncSubscribe = true;
        enqueue(op);
        return true;
    }

    private void armSyncIndicationWait() {
        handler.removeCallbacks(syncIndicationTimeout);
        handler.postDelayed(syncIndicationTimeout, 6000);
    }

    private void onSyncIndicationTimeout() {
        if (syncPhase == SYNC_WAIT_BEFORE) {
            syncPhase = SYNC_IDLE;
            if (lastSettingsFrame != null && lastSettingsFrame.length == 20
                    && System.currentTimeMillis() - lastSettingsAt
                            <= 60000) {
                log("Sincronizar hora: no llego indicacion nueva; se usa "
                        + "la ultima configuracion recibida por indicacion "
                        + "en esta conexion (hace "
                        + ((System.currentTimeMillis() - lastSettingsAt) / 1000)
                        + " s): " + Protocol.hexSettingsMasked(lastSettingsFrame));
                onSettingsRead(lastSettingsFrame.clone(),
                        BluetoothGatt.GATT_SUCCESS);
                return;
            }
            syncInProgress = false;
            syncConfirmNeeded("la estación no mandó su configuración "
                    + "actual por indicación en 6 s");
        } else if (syncPhase == SYNC_WAIT_VERIFY) {
            syncPhase = SYNC_IDLE;
            syncResult("Hora " + syncTimeText + " escrita. No se pudo "
                    + "verificar después que los demás ajustes quedaran "
                    + "intactos (la estación no mandó la configuración "
                    + "por indicación tras escribir).", 1);
        }
    }

    /** Indicacion de SETTINGS recibida: se registra siempre y, si la
     *  sincronizacion la estaba esperando, la continua. */
    private void onSettingsIndication(byte[] value) {
        lastSettingsFrame = value.clone();
        lastSettingsAt = System.currentTimeMillis();
        log("Indicacion settings recibida (" + value.length + " bytes): "
                + Protocol.hexSettingsMasked(value));
        if (syncPhase == SYNC_WAIT_BEFORE) {
            syncPhase = SYNC_IDLE;
            handler.removeCallbacks(syncIndicationTimeout);
            onSettingsRead(value.clone(), BluetoothGatt.GATT_SUCCESS);
        } else if (syncPhase == SYNC_WAIT_VERIFY) {
            syncPhase = SYNC_IDLE;
            handler.removeCallbacks(syncIndicationTimeout);
            onSettingsVerify(value.clone(), BluetoothGatt.GATT_SUCCESS);
        }
    }

    /** Escritura con el resto de campos a cero, como la app original.
     *  Solo tras confirmacion explicita del usuario en la UI. */
    public synchronized boolean syncTimeForceZeros() {
        if (identityBlocked) {
            log("Sincronizar hora: identidad pendiente; no se "
                    + "escribe en la estacion ajena");
            return false;
        }
        if (!historyGate.syncAllowed(syncInProgress)) {
            log("Sincronizar hora con ceros: ya hay otra operacion "
                    + "en curso");
            return false;
        }
        BluetoothGattCharacteristic c = chars.get(Protocol.SETTINGS);
        if (!connected || c == null) {
            log("Sincronizar hora: sin conexion o sin caracteristica settings");
            return false;
        }
        Calendar cal = Calendar.getInstance();
        byte[] b = Protocol.buildSettingsFrame(null, cal);
        log("Settings a escribir CON CEROS (confirmado por el usuario): "
                + Protocol.hexSettingsMasked(b));
        beginSyncAttempt();
        syncInProgress = true;
        syncBefore = new byte[20];
        syncWritten = b;
        syncForcedZeros = true;
        syncTimeText = timeText(cal);
        Op op = new Op();
        op.kind = Op.WRITE;
        op.chr = c;
        op.value = b;
        op.label = "sincronizar hora (con ceros)";
        op.syncWrite = true;
        enqueue(op);
        return true;
    }

    /** Continuacion tras leer SETTINGS: preservar y sustituir solo la hora. */
    private void onSettingsRead(byte[] value, int statusCode) {
        if (statusCode != BluetoothGatt.GATT_SUCCESS || value == null) {
            syncInProgress = false;
            syncConfirmNeeded("la lectura de la configuración actual falló "
                    + "(status " + statusCode + ")");
            return;
        }
        log("Settings leida de la estacion (" + value.length + " bytes): "
                + Protocol.hexSettingsMasked(value));
        if (value.length != 20) {
            syncInProgress = false;
            syncConfirmNeeded("la configuración leída mide " + value.length
                    + " bytes en vez de los 20 esperados");
            return;
        }
        BluetoothGattCharacteristic c = chars.get(Protocol.SETTINGS);
        if (!connected || c == null) {
            syncInProgress = false;
            log("Sincronizar hora: conexion perdida tras leer settings");
            return;
        }
        Calendar cal = Calendar.getInstance();
        byte[] b = Protocol.buildSettingsFrame(value, cal);
        log("Settings a escribir (solo fecha/hora sustituida): "
                + Protocol.hexSettingsMasked(b));
        syncBefore = value.clone();
        syncWritten = b;
        syncForcedZeros = false;
        syncTimeText = timeText(cal);
        Op op = new Op();
        op.kind = Op.WRITE;
        op.chr = c;
        op.value = b;
        op.label = "sincronizar hora (preservando configuracion)";
        op.syncWrite = true;
        enqueue(op);
    }

    private static String timeText(Calendar cal) {
        return String.format(java.util.Locale.ROOT, "%02d/%02d/%04d %02d:%02d:%02d",
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.YEAR), cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND));
    }

    private void syncResult(final String summary, final int nivel) {
        if (syncTerminalEmitted) return;
        syncTerminalEmitted = true;
        syncInProgress = false;
        syncPhase = SYNC_IDLE;
        handler.removeCallbacks(syncIndicationTimeout);
        syncBefore = null;
        syncWritten = null;
        log("Sincronizar hora: " + summary);
        final int gen = syncGeneration;
        handler.post(new Runnable() {
            public void run() {
                if (!shutdown && gen == syncGeneration) {
                    listener.onSyncResult(summary, nivel);
                }
            }
        });
    }

    /**
     * Tras escribir la hora, releer SETTINGS y comprobar que los bytes
     * distintos de fecha/hora coinciden con los de antes de escribir.
     * Si la caracteristica no es legible, se dice que no se pudo
     * verificar en vez de darlo por bueno.
     */
    private void onSyncWriteDone(boolean ok, boolean confirmed) {
        if (ok && confirmed) syncWriteAcked = true;
        if (!ok) {
            syncResult("La estación rechazó la escritura de la hora; "
                    + "no se ha cambiado nada que sepamos.", 2);
            return;
        }
        BluetoothGattCharacteristic c = chars.get(Protocol.SETTINGS);
        boolean readable = connected && c != null
                && (c.getProperties()
                    & BluetoothGattCharacteristic.PROPERTY_READ) != 0;
        if (readable) {
            log("Sincronizar hora: releyendo la configuración para verificar "
                    + "que el resto de ajustes quedó intacto...");
            Op op = new Op();
            op.kind = Op.READ;
            op.chr = c;
            op.label = "releer settings tras sincronizar";
            op.syncVerify = true;
            enqueue(op);
            return;
        }
        boolean indicatable = connected && c != null
                && ((c.getProperties()
                     & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                    || (c.getProperties()
                        & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0);
        if (indicatable) {
            syncPhase = SYNC_WAIT_VERIFY;
            log("Sincronizar hora: esperando la configuracion por "
                    + "indicacion para verificar que el resto de ajustes "
                    + "quedo intacto...");
            if (!enqueueSettingsSubscribe(c)) armSyncIndicationWait();
            return;
        }
        syncResult("Hora " + syncTimeText + " escrita"
                + (confirmed ? "" : " (sin confirmación de la estación)")
                + ". No se pudo verificar después que los demás ajustes "
                + "quedaran intactos: la configuración no es legible "
                + "ni notifica.", 1);
    }

    private void onSettingsVerify(byte[] value, int statusCode) {
        if (statusCode != BluetoothGatt.GATT_SUCCESS || value == null) {
            syncResult("Hora " + syncTimeText + " escrita. No se pudo "
                    + "verificar después que los demás ajustes quedaran "
                    + "intactos (la relectura falló, status "
                    + statusCode + ").", 1);
            return;
        }
        log("Settings releida tras sincronizar (" + value.length
                + " bytes): " + Protocol.hexSettingsMasked(value));
        if (syncBefore != null) {
            log("Settings antes de escribir: " + Protocol.hexSettingsMasked(syncBefore));
        }
        int[] diff = Protocol.settingsDiffOutsideTime(syncBefore, value);
        if (diff == null) {
            syncResult("Hora " + syncTimeText + " escrita. No se pudo "
                    + "verificar después que los demás ajustes quedaran "
                    + "intactos (la trama releída mide " + value.length
                    + " bytes en vez de 20).", 1);
            return;
        }
        if (diff.length == 0) {
            // v4.4: verificar tambien la hora: si la estacion
            // ignoro la escritura, el resto coincide pero el reloj
            // no se movio, y no debe darse por verificada.
            if (!Protocol.settingsTimeMatchesNow(value, 180000)) {
                syncResult("Hora " + syncTimeText + " enviada, pero al "
                        + "releer la configuración la hora de la "
                        + "estación no coincide con la del móvil: no "
                        + "se da por verificada.", 2);
                return;
            }
            syncResult("Hora " + syncTimeText + " escrita y verificada: "
                    + "el resto de ajustes quedó intacto"
                    + (syncForcedZeros
                       ? " respecto a la trama con ceros que confirmaste." : "."),
                    0);
            return;
        }
        StringBuilder idx = new StringBuilder();
        for (int i = 0; i < diff.length; i++) {
            if (i > 0) idx.append(", ");
            idx.append(diff[i]);
        }
        syncResult("¡Atención! Hora " + syncTimeText + " escrita, pero al "
                + "releer la configuración han cambiado los bytes " + idx
                + " fuera de la fecha/hora. Tramas antes/después en el "
                + "diagnóstico.", 2);
    }

    /**
     * Peticion de historico como la app original (accion 8):
     * desactivar localmente todas las notificaciones propietarias,
     * activar solo COMMAND, reescribir su CCCD y, tras el callback,
     * esperar 2 s antes de escribir [0x81, data_type, 0xFF] con
     * respuesta. Nuestra v3.3-v3.10 pedia con todo en vivo; funciono
     * ayer, pero la secuencia original es la referencia probada y
     * evita que indicaciones en vivo compitan con la rafaga.
     */
    public boolean isServicesReady() { return servicesReady; }

    public synchronized boolean requestHistory(int dataType) {
        if (identityBlocked) {
            log("Historico: identidad pendiente de decision; "
                    + "no se descarga de la estacion ajena");
            return false;
        }
        if (!servicesReady) {
            log("Historico: servicios aun no listos; se espera, "
                    + "no se marca el canal como fallido");
            return false;
        }
        if (syncInProgress) {
            log("Historico: espera a que termine la sincronizacion "
                    + "de hora");
            return false;
        }
        if (historyGate.pendingDataType() >= 0) {
            log("Historico: ya hay una peticion en curso");
            return false;
        }
        BluetoothGattCharacteristic c = chars.get(Protocol.COMMAND);
        if (!connected || c == null || gatt == null) {
            trace("historico data_type=" + dataType
                    + ": sin conexion o sin COMMAND");
            log("Historico: sin conexion o sin caracteristica command");
            return false;
        }
        long token = historyGate.beginToken(dataType, syncInProgress);
        if (token == 0) {
            log("Historico: ya hay una peticion en curso");
            return false;
        }
        final long historyToken = token;
        handler.removeCallbacks(historyWriteAfterPrepare);
        for (BluetoothGattCharacteristic ch : chars.values()) {
            String uuid = ch.getUuid().toString();
            if (!uuid.endsWith("-c6a4-11e2-b7a9-0002a5d5c51b")) continue;
            boolean on = ch.getUuid().equals(Protocol.COMMAND);
            boolean ok = setNotification(ch, on);
            trace("modo historico: notificacion local "
                    + (on ? "ON " : "OFF ")
                    + Protocol.shortUuid(ch.getUuid())
                    + " props=" + ch.getProperties() + " ok=" + ok);
        }
        BluetoothGattDescriptor cccd = c.getDescriptor(Protocol.CCCD);
        if (cccd == null) {
            trace("COMMAND sin CCCD 2902; espera 2 s y escribe igual");
            scheduleHistoryWrite(historyToken);
            return true;
        }
        int props = c.getProperties();
        byte[] value = (props & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                && (props & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0
                ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
        Op op = new Op();
        op.kind = Op.DESCRIPTOR;
        op.desc = cccd;
        op.value = value;
        op.label = "CCCD command (modo historico)";
        op.historyPrepare = true;
        op.historyToken = historyToken;
        op.historyDataType = dataType;
        enqueue(op);
        return true;
    }

    private void scheduleHistoryWrite(final long token) {
        handler.removeCallbacks(historyWriteAfterPrepare);
        trace("CCCD command terminado; espera 2000 ms como la original");
        handler.postDelayed(new Runnable() {
            public void run() {
                if (historyGate.isCurrent(token)) {
                    enqueueHistoryWrite(false, token);
                }
            }
        }, HistoryRequestLogic.WAIT_AFTER_CCCD_MS);
    }

    private void enqueueHistoryWrite(boolean fallbackNoResponse,
                                     long token) {
        BluetoothGattCharacteristic c = chars.get(Protocol.COMMAND);
        int pending = historyGate.pendingDataType();
        if (!historyGate.isCurrent(token)) {
            trace("escritura historico de token viejo cancelada");
            return;
        }
        if (!connected || c == null || pending < 0) {
            trace("escritura historico cancelada: sin conexion/COMMAND");
            historyGate.writeFinished(token, false, true);
            notifyHistoryWriteDone(pending, false);
            return;
        }
        byte[] b = HistoryRequestLogic.command(pending);
        log("Pidiendo historico 168 h, data_type="
                + pending + ": " + Protocol.hex(b));
        Op op = new Op();
        op.kind = Op.WRITE;
        op.chr = c;
        op.value = b;
        op.label = "historico data_type=" + pending
                + (fallbackNoResponse ? " (respaldo sin respuesta)" : "");
        op.historyWrite = true;
        op.historyToken = token;
        op.historyDataType = pending;
        op.historyFallbackTried = fallbackNoResponse;
        op.writeTypeOverride = fallbackNoResponse
                ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        enqueue(op);
    }

    /** Restaura en vivo tras la cola de historico (CCCD ya escritos). */
    public synchronized void restoreLiveNotifications() {
        if (!historyGate.modeActive()) return;
        // v4.6: invalida la op en vuelo: su callback tardio no
        // libera una peticion nueva ni reintenta.
        historyGate.invalidatePending();
        historyGate.reset();
        // v4.4: ninguna op de historico encolada sobrevive a la
        // restauracion (su rafaga entraria en la siguiente cola).
        java.util.Iterator<Op> it = queue.iterator();
        while (it.hasNext()) {
            Op queued = it.next();
            if (queued.historyPrepare || queued.historyWrite) {
                it.remove();
            }
        }
        handler.removeCallbacks(historyWriteAfterPrepare);
        if (gatt == null || !connected) {
            trace("restaurar en vivo: sin conexion");
            return;
        }
        for (BluetoothGattCharacteristic ch : chars.values()) {
            UUID u = ch.getUuid();
            boolean on = u.equals(Protocol.DEVICE_INFO)
                    || u.equals(Protocol.TH_INDOOR_CH1_3)
                    || u.equals(Protocol.TH_CH4_7)
                    || u.equals(Protocol.TH_CH8_11)
                    || u.equals(Protocol.PRESSURE)
                    || u.equals(Protocol.SETTINGS)
                    || u.equals(Protocol.COMMAND)
                    || u.equals(Protocol.BATTERY);
            boolean ok = setNotification(ch, on);
            trace("restaurar en vivo: notificacion local "
                    + (on ? "ON " : "OFF ")
                    + Protocol.shortUuid(u) + " ok=" + ok);
        }
    }

    // ---------------- Callback GATT ----------------

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(final BluetoothGatt g,
                final int statusCode, final int newState) {
            if (!onMainThread()) {
                handler.post(new Runnable() {
                    public void run() {
                        onConnectionStateChange(g, statusCode, newState);
                    }
                });
                return;
            }
            if (!isCurrentSession(g)) {
                trace("callback de conexion de sesion anterior ignorado");
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true;
                // v4.7 (B3): NO resetear el contador al conectar:
                // conectar y fallar al descubrir en bucle derrotaba
                // el limite. Se resetea con servicios validados.
                cancelReconnect();
                log("Conectado (status " + statusCode + "), descubriendo servicios...");
                status("Conectado, descubriendo servicios...");
                // Sin CONNECTION_PRIORITY_HIGH (v2.7): el intervalo de
                // conexion equilibrado gasta menos bateria de la
                // estacion y sobra para datos cada minuto e historico.
                try { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED); }
                catch (Exception ignored) {}
                armConnectTimeout(sessionGeneration,
                        DISCOVER_TIMEOUT_MS, "descubrir servicios");
                boolean discovering = false;
                try { discovering = g.discoverServices(); }
                catch (Exception ignored) {}
                if (!discovering) {
                    log("discoverServices no arranco; se cierra y "
                            + "cuenta como intento");
                    boolean reconnect = wantConnected;
                    connected = false;
                    closeGatt();
                    if (reconnect) scheduleReconnect();
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                boolean wasConnected = connected;
                connected = false;
                log("Desconectado (status " + statusCode + ")");
                closeGatt();
                if (wantConnected) {
                    status(wasConnected ? "Conexion perdida" : "No se pudo conectar");
                    scheduleReconnect();
                } else {
                    status("Desconectado");
                }
            }
        }

        @Override
        public void onReadRemoteRssi(final BluetoothGatt g,
                final int rssi, final int statusCode) {
            if (!onMainThread()) {
                handler.post(new Runnable() {
                    public void run() {
                        onReadRemoteRssi(g, rssi, statusCode);
                    }
                });
                return;
            }
            if (!isCurrentSession(g)) return;
            trace("RSSI=" + rssi + " status=" + statusCode);
            if (statusCode != BluetoothGatt.GATT_SUCCESS) return;
            rssiLast = rssi;
            if (rssi < rssiMin) rssiMin = rssi;
            if (rssi > rssiMax) rssiMax = rssi;
            rssiCount++;
        }

        @Override
        public void onServicesDiscovered(final BluetoothGatt g,
                final int statusCode) {
            if (!onMainThread()) {
                handler.post(new Runnable() {
                    public void run() {
                        onServicesDiscovered(g, statusCode);
                    }
                });
                return;
            }
            if (!isCurrentSession(g) || !connected) {
                trace("servicios de sesion anterior ignorados");
                return;
            }
            if (statusCode == BluetoothGatt.GATT_SUCCESS) {
                onServicesReady(g);
            } else {
                // v4.6: sesion zombi no: cerrar y reconectar o
                // estado terminal claro.
                log("Fallo al descubrir servicios, status " + statusCode);
                boolean reconnect = wantConnected;
                connected = false;
                closeGatt();
                if (reconnect) {
                    status("Fallo al descubrir servicios; "
                            + "reconectando…");
                    scheduleReconnect();
                } else {
                    status("Fallo al descubrir servicios; "
                            + "desconectado");
                }
            }
        }

        @Override
        public void onCharacteristicRead(final BluetoothGatt g,
                final BluetoothGattCharacteristic c,
                final byte[] value, final int statusCode) {
            if (!onMainThread()) {
                handler.post(new Runnable() {
                    public void run() {
                        onCharacteristicRead(g, c, value, statusCode);
                    }
                });
                return;
            }
            if (!isCurrentSession(g)) {
                trace("callback de sesion anterior ignorado");
                return;
            }
            Op op = currentOp;
            boolean matches = op != null && op.kind == Op.READ
                    && sameChar(op.chr, c);
            boolean wasSyncRead = matches && op.syncRead;
            boolean wasSyncVerify = matches && op.syncVerify;
            trace("callback lectura " + Protocol.shortUuid(c.getUuid())
                    + " status=" + statusCode + " bytes="
                    + (value == null ? 0 : value.length)
                    + " coincide=" + matches);
            if (statusCode == BluetoothGatt.GATT_SUCCESS && value != null
                    && fromExpectedService(c)) {
                deliver(c.getUuid(), value);
            } else {
                log("Lectura fallida " + Protocol.shortUuid(c.getUuid()) + " status " + statusCode);
            }
            if (matches) finishOp(op, "read");
            if (wasSyncRead) onSettingsRead(value, statusCode);
            if (wasSyncVerify) onSettingsVerify(value, statusCode);
        }

        @Override
        public void onCharacteristicChanged(final BluetoothGatt g,
                final BluetoothGattCharacteristic c,
                final byte[] value) {
            if (!onMainThread()) {
                handler.post(new Runnable() {
                    public void run() {
                        onCharacteristicChanged(g, c, value);
                    }
                });
                return;
            }
            if (!isCurrentSession(g) || !connected) {
                trace("trama de sesion anterior ignorada");
                return;
            }
            if (value != null && fromExpectedService(c)) {
                deliver(c.getUuid(), value);
            }
        }

        @Override
        public void onCharacteristicWrite(final BluetoothGatt g,
                final BluetoothGattCharacteristic c,
                final int statusCode) {
            if (!onMainThread()) {
                handler.post(new Runnable() {
                    public void run() {
                        onCharacteristicWrite(g, c, statusCode);
                    }
                });
                return;
            }
            if (!isCurrentSession(g)) {
                trace("callback de sesion anterior ignorado");
                return;
            }
            Op op = currentOp;
            boolean matches = op != null && op.kind == Op.WRITE
                    && sameChar(op.chr, c);
            final String label = matches ? op.label : "escritura ajena";
            boolean wasSyncWrite = matches && op.syncWrite;
            boolean wasHistoryWrite = matches && op.historyWrite;
            boolean historyFallbackTried = matches
                    && op.historyFallbackTried;
            final boolean ok = statusCode == BluetoothGatt.GATT_SUCCESS;
            trace("callback escritura " + Protocol.shortUuid(c.getUuid())
                    + " status=" + statusCode + " coincide=" + matches
                    + " etiqueta=" + label);
            log("Escritura " + label + ": " + (ok ? "OK" : "fallo status " + statusCode));
            long histToken = matches ? op.historyToken : 0;
            int histDataType = matches ? op.historyDataType : -1;
            long histWriteAt = matches ? op.writeStartedAtMs : 0;
            if (matches) finishOp(op, "write");
            if (wasHistoryWrite
                    && historyGate.writeFinished(histToken, ok,
                            historyFallbackTried)) {
                trace("historico con respuesta rechazado; respaldo sin respuesta");
                enqueueHistoryWrite(true, histToken);
            } else {
                if (wasHistoryWrite
                        && historyGate.pendingToken() == 0) {
                    notifyHistoryWriteDone(histDataType, ok,
                            histWriteAt);
                }
                handler.post(new Runnable() {
                    public void run() {
                        if (!shutdown) listener.onWriteDone(label, ok);
                    }
                });
            }
            if (wasSyncWrite) onSyncWriteDone(ok, true);
        }

        @Override
        public void onDescriptorWrite(final BluetoothGatt g,
                final BluetoothGattDescriptor d,
                final int statusCode) {
            if (!onMainThread()) {
                handler.post(new Runnable() {
                    public void run() {
                        onDescriptorWrite(g, d, statusCode);
                    }
                });
                return;
            }
            if (!isCurrentSession(g)) {
                trace("callback de sesion anterior ignorado");
                return;
            }
            Op op = currentOp;
            boolean matches = op != null && op.kind == Op.DESCRIPTOR
                    && op.desc != null
                    && sameChar(op.desc.getCharacteristic(),
                            d.getCharacteristic())
                    && op.desc.getUuid().equals(d.getUuid());
            boolean wasSyncSubscribe = matches && op.syncSubscribe;
            boolean wasHistoryPrepare = matches && op.historyPrepare
                    && historyGate.isCurrent(op.historyToken);
            long histToken = matches ? op.historyToken : 0;
            trace("callback descriptor "
                    + Protocol.shortUuid(d.getCharacteristic().getUuid())
                    + "/" + Protocol.shortUuid(d.getUuid())
                    + " status=" + statusCode + " coincide=" + matches);
            if (statusCode != BluetoothGatt.GATT_SUCCESS) {
                log("Fallo CCCD " + Protocol.shortUuid(d.getCharacteristic().getUuid())
                        + " status " + statusCode);
            }
            if (matches) finishOp(op, "descriptor");
            if (wasHistoryPrepare) scheduleHistoryWrite(histToken);
            if (wasSyncSubscribe && syncPhase != SYNC_IDLE) {
                log("Sincronizar hora: suscrito a indicaciones de settings, "
                        + "esperando la configuracion actual (6 s)...");
                armSyncIndicationWait();
            }
        }
    };

    private synchronized void deliver(final UUID uuid, final byte[] value) {
        if (value == null || value.length > MAX_FRAME_BYTES) {
            trace("trama descartada por tamano: "
                    + (value == null ? -1 : value.length));
            return;
        }
        final int generation = sessionGeneration;
        final byte[] copy = value.clone();
        if (uuid.equals(Protocol.COMMAND) || uuid.equals(Protocol.LOGGER)) {
            long now = System.currentTimeMillis();
            long delta = lastHistoryFrameTraceMs == 0 ? -1
                    : now - lastHistoryFrameTraceMs;
            lastHistoryFrameTraceMs = now;
            int dataType = copy.length > 0 ? copy[0] & 0xFF : -1;
            int startHour = copy.length > 1 ? copy[1] & 0xFF : -1;
            int sequence = copy.length == 18 ? copy[17] & 0xFF
                    : copy.length == 19 ? copy[18] & 0xFF : -1;
            trace("trama historico " + Protocol.shortUuid(uuid)
                    + " len=" + copy.length + " data_type=" + dataType
                    + " start_hour=" + startHour
                    + " sequence=" + sequence
                    + " deltaMs=" + delta
                    + " hex=" + Protocol.hex(copy));
        } else if (historyGate.modeActive()) {
            trace("trama no historico durante descarga "
                    + Protocol.shortUuid(uuid) + " len=" + copy.length);
        }
        handler.post(new Runnable() {
            public void run() {
                // v4.4: si entre el callback y este hilo hubo
                // desconexion/reconexion, la trama es de la sesion
                // anterior: no se entrega como lectura actual.
                if (shutdown || generation != sessionGeneration
                        || !connected) {
                    trace("trama atrasada de sesion anterior "
                            + "descartada al entregar");
                    return;
                }
                if (uuid.equals(Protocol.SETTINGS)) onSettingsIndication(copy);
                listener.onFrame(uuid, copy);
                if (uuid.equals(Protocol.COMMAND) || uuid.equals(Protocol.LOGGER)) {
                    listener.onHistoryFrame(copy);
                }
            }
        });
    }

    public static String asString(byte[] b) {
        if (b == null) return null;
        try {
            // Modelo/firmware/fabricante: texto corto y sin
            // controles; un dispositivo ajeno no infla la UI.
            String text = new String(b, 0,
                    Math.min(b.length, 128),
                    Charset.forName("UTF-8"));
            return cleanName(text);
        } catch (Exception e) {
            return Protocol.hex(b);
        }
    }
}
