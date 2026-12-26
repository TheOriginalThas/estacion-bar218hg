package es.bar218hg.estacion;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.bluetooth.BluetoothAdapter;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.widget.EditText;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.io.File;

public class MainActivity extends Activity implements BleManager.Listener {

    private static final int REQ_PERMS = 1;
    private static final int REQ_EXPORT = 2;
    private static final int REQ_BACKUP_EXPORT = 3;
    private static final int REQ_BACKUP_IMPORT = 4;
    private static final String PREFS = "estacion";
    private static final String KEY_ADDR = "direccion"; // v<=2.0, se migra
    private static final String KEY_SALT = "sal_direccion";
    private static final String KEY_ADDR_HASH = "huella_direccion";
    private static final String KEY_NAME = "nombre";
    private static final String KEY_LAST_DAILY_SYNC =
            "ultimo_ajuste_diario_hora"; // yyyy-MM-dd local
    // v3.4: primer minuto epoch importable del historico tras un
    // cambio de pilas; las posiciones anteriores se grabaron o se
    // indexaron con el reloj perdido y no se importan nunca. No es
    // una pausa: lo posterior al ajuste entra con normalidad.
    private static final String KEY_HISTORY_CUTOFF =
            "historico_no_antes_de_min";

    private BleManager ble;
    private final StationState state = new StationState();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    private TextView statusView;
    // v3.8: aviso rojo en la parte superior mientras baja el
    // histórico, con lo que queda por bajar.
    private LinearLayout downloadBannerView;
    private TextView downloadBannerTitle;
    private ProgressBar downloadBannerProgress;
    private TextView downloadBannerDetail;
    private LinearLayout devicesBox;
    private IconView forecastIcon;
    private TextView forecastPhrase;
    private TextView forecastSub;
    private TextView forecastConfidence;
    private final TextView[] forecastReasons = new TextView[3];
    private LinearLayout iceAlertBanner;
    private TextView iceAlertReason;
    private boolean iceAlertOn = false;
    private boolean iceAlertBlinking = false;
    private ForecastModel.Learning forecastLearning;
    private String forecastLearningStation = null;
    private long forecastTrainedThrough = -1;
    // v4.8: previsión estable entre refrescos (histéresis) y
    // suavizado del dato en vivo que entra en la previsión.
    private ForecastStabilizer forecastStabilizer;
    private String forecastStabilizerStation = null;
    private final ForecastStabilizer.LiveSmoother liveSmoother =
            new ForecastStabilizer.LiveSmoother();
    // v4.9: al terminar de bajar el histórico (con datos
    // guardados) la previsión se recalcula sin la histéresis
    // de estabilidad; el dato en vivo sigue suavizado.
    private boolean forecastForceAfterHistory = false;
    // v4.8: mensaje verde de estado con caducidad 30 min / al
    // reabrir la app. La sesión es del proceso: al reabrir con
    // proceso nuevo no hay mensaje que resucitar (no se guarda).
    private static final long APP_SESSION =
            System.currentTimeMillis();
    private final StatusExpiry greenStatus = new StatusExpiry();
    private final StatusExpiry editorGreen = new StatusExpiry();
    private final Runnable hideGreenStatus = new Runnable() {
        public void run() {
            long now = System.currentTimeMillis();
            if (greenStatus.visible(now, APP_SESSION)) {
                handler.postDelayed(this,
                        greenStatus.remainingMs(now, APP_SESSION));
                return;
            }
            String msg = greenStatus.text();
            greenStatus.clear();
            if (batteryFixView != null && msg != null
                    && msg.equals(batteryFixView.getText().toString())) {
                batteryFixView.setVisibility(View.GONE);
                batteryFixView.setText("");
            }
            if (syncResultView != null && msg != null
                    && msg.equals(syncResultView.getText().toString())) {
                syncResultView.setText("");
            }
        }
    };
    private final Runnable hideEditorGreen = new Runnable() {
        public void run() {
            long now = System.currentTimeMillis();
            if (editorGreen.visible(now, APP_SESSION)) {
                handler.postDelayed(this,
                        editorGreen.remainingMs(now, APP_SESSION));
                return;
            }
            String msg = editorGreen.text();
            editorGreen.clear();
            if (editorStatusView != null && msg != null
                    && msg.equals(editorStatusView.getText().toString())) {
                editorStatusView.setText("");
            }
        }
    };
    private LinearLayout liveBox;
    // v4.11: ultimo valor mostrado por sensor. Al desconectar o
    // al reconectar (state.reset antes de las tramas) la tarjeta
    // no desaparece ni sale con guiones: queda el ultimo valor
    // con su edad. Solo pantalla; nunca entra en prevision ni
    // en archivo como dato fresco.
    private final StationState.Slot[] lastShown =
            new StationState.Slot[12];
    private final boolean[] lastRegistered = new boolean[12];
    private final boolean[] lastBatteryLow = new boolean[12];
    private final boolean[] lastBatteryKnown = new boolean[12];
    private long lastDeviceInfoAt = 0;
    private final String[] lastMinMaxSaved = new String[12];
    private String lastShownStation = null;
    private PressureSparkView pressureSpark;
    private TextView historyInfo;
    private ProgressBar historyProgress;
    private TextView lastDownloadView;      // en En vivo
    private TextView lastDownloadHistView;  // en Histórico
    private final List<Button> historyChipButtons = new ArrayList<Button>();
    private final List<Integer> historyChipChannels =
            new ArrayList<Integer>();
    private LinearLayout historyChipsBox;
    private String historyChipsSignature = "";
    private ChartView chart;
    private LinearLayout viewerCard;
    private FrameLayout chartFullscreenOverlay;
    private TextView chartFullscreenStatsText;
    private ScrollView chartFullscreenStatsPanel;
    private boolean chartFullscreenStatsVisible = true;
    private int[] lastChartSeriesColors = new int[0];
    private boolean chartFullscreen = false;
    private int orientationBeforeFullscreen = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    private TextView statsView;
    private String lastStatsRaw = "";
    private TextView archiveInfo;
    private Archive archive;
    // v4.6: un solo Archive por proceso (exclusion entre
    // instancias) y Activity destruida sin posts tardios.
    private static Archive processArchive;
    private boolean archiveReady = false;
    private volatile boolean destroyed = false;
    private final List<AlertDialog> openDialogs =
            new ArrayList<AlertDialog>();
    // Cache de la serie de prevision (v4.6): nada O(archivo) por
    // trama BLE en el hilo principal.
    private ForecastModel.SeriesData forecastCache;
    private String forecastCacheKey = "";
    private long forecastCacheGen = -1;
    // Cache spark presion 24 h (L3): solo ventana, por generacion.
    private long[] sparkT;
    private float[] sparkV;
    private int sparkN = 0;
    private String sparkKey = "";
    private boolean refreshLiveQueued = false;
    private boolean refreshDiagQueued = false;
    private boolean scanRefreshQueued = false;
    private String scanSignature = "";
    private AlertDialog foreignStationDialog;
    private boolean zerosDialogOpen = false;
    private String pendingForeignAddr;
    private String pendingForeignName;
    private long pendingManualSinceMs = 0;
    private boolean queueCountsForDaily = false;
    private boolean queueDeviceInfoSeen = false;
    private final java.util.Set<Integer> queueExpectedChannels =
            new java.util.HashSet<Integer>();
    private boolean historyWriteProven = false;
    // v4.7 (B1): reintentos sin escritura probada / esperas de
    // cola acotados; antes cola eterna sin aviso.
    private int unprovenRetries = 0;
    private int queueWaits = 0;
    // v4.7 (B5): muestras fusionadas en esta conexion, para
    // revalidarlas si SETTINGS tardia revela reloj perdido.
    private final java.util.List<long[]> mergedThisConnection =
            new ArrayList<long[]>(); // serie,tMin,a,b
    private long historyWriteAtMs = 0;
    private boolean replacePreservingRecovery = false;
    // Visor: parametro 0 temperatura, 1 humedad, 2 presion
    private int viewerParam = 0;
    private final boolean[] viewerChannels = new boolean[12];
    private final List<Button> paramButtons = new ArrayList<Button>();
    // v3.8: sensores a comparar, estación y rango en desplegables
    // de una fila fija, sin scroll lateral que corte los nombres.
    private Button sensorsDropdownButton;
    // v3.28: selector de presión (solo con el parámetro Presión,
    // en el sitio de la fila de sensores).
    private LinearLayout pressureModeRow;
    private final List<Button> pressureModeButtons =
            new ArrayList<Button>();
    private TextView pressureNotice;
    private int pressureMode = HistoryUi.PRESSURE_BOTH;
    private PopupWindow sensorsPopup;
    private final java.util.Map<Integer, Button> sensorPopupItems =
            new java.util.HashMap<Integer, Button>();
    private Button rangeDropdownButton;
    private PopupWindow rangePopup;
    private int viewerRange = 1; // indice en RANGES
    private static final double[] RANGES = {1440, 10080, 43200, 525600, -1};
    private static final String[] RANGE_NAMES = {"Día", "Semana", "Mes", "Año", "Todo"};
    // La primera serie (interior) va en azul aciano #6495ED
    private static final int[] PALETTE = {
            IconView.CORNFLOWER, Color.rgb(255, 112, 112), Color.rgb(105, 220, 160),
            Color.rgb(255, 183, 77), Color.rgb(206, 147, 216), Color.rgb(77, 208, 225),
            Color.rgb(240, 150, 180), Color.rgb(190, 200, 215), Color.rgb(174, 213, 129),
            Color.rgb(159, 168, 255), Color.rgb(255, 213, 79), Color.rgb(244, 143, 177)};
    // Tema oscuro elegante, azul aciano protagonista
    private static final int BG = Color.rgb(13, 20, 36);
    private static final int CARD = Color.rgb(24, 35, 58);
    private static final int CARD2 = Color.rgb(30, 44, 72);
    private static final int INK = Color.rgb(238, 244, 255);
    private static final int MUTED = Color.rgb(165, 182, 210);
    private static final int FAINT = Color.rgb(120, 140, 175);
    private TextView syncResultView;
    private Button stationDropdownButton;
    private PopupWindow stationPopup;
    private String viewerStation = Archive.UNKNOWN_STATION;
    private final java.util.Map<String, String> stationNames =
            new java.util.HashMap<String, String>();
    private Archive.Backup pendingBackup;
    private Button linkImportedButton;
    private Button pendingBackupButton;
    // v4.3: exportar/importar/vincular fuera del hilo principal,
    // con progreso y cancelacion en la exportacion.
    private boolean archiveWorkActive = false;
    // v4.7 (M3): registro global de proceso: recrear la Activity
    // no duplica el trabajo de archivo ni pierde la cancelacion.
    private static final java.util.concurrent.atomic.AtomicBoolean
            PROCESS_ARCHIVE_WORK =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final java.util.concurrent.atomic.AtomicBoolean
            archiveWorkCancelled =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private AlertDialog archiveWorkDialog;
    // v4.4: flujo de exportacion en curso, para que Cancelar lo
    // cierre y desbloquee una escritura atascada en el proveedor
    // de archivos (antes Cancelar solo ponia una bandera que una
    // escritura bloqueada nunca llegaba a comprobar).
    private volatile java.io.OutputStream archiveWorkStream;
    private ProgressBar archiveWorkProgress;
    private TextView archiveWorkText;
    private TextView diagView;
    private Button scanButton;
    private Button historyButton;
    private LinearLayout devicesSection;
    private Button devicesToggle;
    private Button settingsButton;   // v3.18: Ajustes abajo
    private Button altitudeButton;   // v3.28: texto al día
    private boolean devicesVisible = true;
    private final java.util.Map<Integer, String> sensorNames =
            new java.util.HashMap<Integer, String>();
    private int altitudeApp = Integer.MIN_VALUE; // altitud introducida por el usuario
    private final List<Button> tabButtons = new ArrayList<Button>();
    private final List<View> tabPages = new ArrayList<View>();
    private int currentTab = 0;

    // ---- Ahorro de bateria de la estacion (v2.7) ----
    // 0 solo al abrir (defecto), 1 mientras la app esta abierta,
    // 2 mantener conectado. La estacion guarda 7 dias de historico,
    // asi que no hace falta conexion permanente para no perder datos.
    private static final int MODE_OPEN = 0;
    private static final int MODE_FOREGROUND = 1;
    private static final int MODE_ALWAYS = 2;
    private int batteryMode = MODE_OPEN;
    private boolean userDisconnected = false;
    private boolean keepThisSession = false;
    // v3.19: esta conexion vino del boton Reconectar (60 s).
    private boolean reconnectButtonOrigin = false;
    private boolean externalActivity = false; // selector de ficheros, permisos
    private boolean permissionsReady = false;
    private boolean wasConnected = false;
    private long lastConnectionAt = 0;
    private long connectedAtMs = 0;
    private TextView batteryBannerText;
    private Button batteryBannerButton;
    // ---- Hora de la estación (v3.1) ----
    // Si al conectar la hora de la estación difiere más de 2 horas de
    // la del móvil (cambio de pilas), se anota en diagnóstico, pero
    // ya NO se pausa la importación de histórico como en la v3.0:
    // la pausa de 8 días podía hacer perder datos si no se entraba
    // justo a tiempo. La protección es muestra a muestra en la
    // fusión: un valor histórico nunca pisa otro diferente ya
    // guardado (ver Archive.merge).
    private boolean clockLogged = false; // hora anotada en esta conexión
    private boolean clockTimeoutLogged = false;
    private final Runnable clockLogTimeout = new Runnable() {
        public void run() { logStationClock(); }
    };
    // Corrección automática tras cambio de pilas (v3.1): al detectar
    // desfase >2 h la app mantiene la conexión, sincroniza la hora de
    // forma segura y descarga el histórico sin que el usuario pulse nada.
    private boolean batteryFixActive = false;
    private boolean batteryFixSyncPending = false; // tras el histórico
    private boolean batteryFixSyncStarted = false;
    private boolean batteryFixSyncResolved = false;
    private boolean batteryFixWaitingDecision = false;
    private boolean batteryFixDeferHistory = false;
    private String batteryFixOffsetText = "";
    private String autoFixTitle = "Cambio de pilas";
    private boolean autoFixIsDaily = false;
    private boolean dailyAttemptedThisConnection = false;
    private boolean deferHistoryForClock = false;
    private String batteryFixSyncText = "";
    private int batteryFixSyncLevel = 1;
    private TextView batteryFixView;
    // Totales de histórico de esta conexión, para el resumen.
    private int connHistoryNew = 0;
    private int connHistoryConflicts = 0;
    private int connHistoryCompleted = 0;
    private final List<Button> modeButtons = new ArrayList<Button>();
    // Descarga del historico canal a canal (v3.3: cola unica para la
    // automatica al conectar, la manual de «Todos» y la de un canal,
    // con progreso y resultado visibles en la tarjeta).
    private boolean autoSyncActive = false;
    private boolean autoSyncDone = false;
    private boolean historyIsAuto = false;
    // v3.15: historico automatico solo en la primera conexion del
    // dia natural local por estacion. Despues, solo boton manual;
    // ese boton reconecta si hace falta y descarga sin otro toque.
    // Excepcion: cambio de pilas/reloj perdido sigue ajustando la
    // hora y descargando automaticamente aunque ya hubiera intento.
    private boolean autoHistorySkippedToday = false;
    private boolean batteryHistoryForced = false;
    private boolean pendingManualHistory = false;
    private int pendingManualSelection = HistoryUi.ALL;
    private int queueOrigin = DailyHistoryPolicy.ORIGIN_AUTO_DAILY;
    private String queueStationKey = null;
    private String queueAttemptDate = null;
    private final Runnable pendingManualTimeout = new Runnable() {
        public void run() { pendingManualTimedOut(); }
    };
    private final java.util.ArrayDeque<Integer> downloadQueue =
            new java.util.ArrayDeque<Integer>();
    private boolean queueActive = false;
    // v4.19: servicio en primer plano mientras baja el
    // histórico, para que minimizar no corte la descarga.
    private boolean downloadServiceRunning = false;
    private boolean queueIsAuto = false;
    private int queueTotal = 0;
    private int queueIndex = 0; // canal en curso, 1..queueTotal
    private int queueNew = 0;
    private int queueAlready = 0;
    private int queueConflicts = 0;
    private int queueCutoffDiscarded = 0; // v3.4: antes del corte
    // v3.11: una descarga parcial (distancia/perdidas) ya no se da
    // por buena al vencer el timeout: se reintenta el canal
    // conservando el acumulador y, si aun falta, se avisa y no se
    // desconecta por ahorro como si hubiera terminado bien.
    private int historyAttempt = 1;
    private boolean historyRetrying = false;
    private long historyRequestAtMs = 0;
    private long queueReferenceMs = 0; // ancla temporal de la cola
    private long historyLastFrameAtMs = 0;
    private final List<String> queueIncomplete = new ArrayList<String>();
    // v4.3: recibido pero no guardado (fallo de almacenamiento).
    private final List<String> queueUnsaved = new ArrayList<String>();
    private final StringBuilder queueDiagnostics = new StringBuilder();
    // M2: diagnostico de descarga con cota dura; una rafaga de
    // tramas tardias/duplicadas no lo hace crecer sin fin ni
    // dispara un onLog+refresco por trama.
    private static final int MAX_QUEUE_DIAG_CHARS = 60000;
    private int lateDrainFrames = 0;
    private int outsideFrames = 0;

    private StringBuilder qdiagAppend(Object text) {
        return HistoryUi.appendCapped(queueDiagnostics,
                String.valueOf(text), MAX_QUEUE_DIAG_CHARS)
                ? queueDiagnostics : new StringBuilder();
    }
    private String lastDownloadDetail = null;
    private String clockDiagnosticText = "reloj de la estación: sin comprobar en esta conexión";
    private final Runnable historyRetry = new Runnable() {
        public void run() { retryHistory(); }
    };
    // v3.4: drenaje entre canales. Al terminar un canal se espera a
    // que dejen de llegar tramas tardias antes de pedir el
    // siguiente; las que lleguen en el drenaje se descartan.
    private boolean historyDraining = false;
    private long historyDrainDeadline = 0;
    private final Runnable historyDrainEnd = new Runnable() {
        public void run() {
            historyDraining = false;
            if (queueActive) nextInQueue();
        }
    };
    private final List<String> queueNames = new ArrayList<String>();
    private final List<String> queueFailed = new ArrayList<String>();
    private String lastDownloadSummary = null;
    private final Runnable autoSyncStart = new Runnable() {
        public void run() { startAutoSync(); }
    };
    private final Runnable autoDisconnect = new Runnable() {
        public void run() { doAutoDisconnect(); }
    };

    private String servicesDump = "(sin conectar)";
    private final List<String> rawFrames = new ArrayList<String>();
    private final List<String> logLines = new ArrayList<String>();

    // Historico: seleccion del usuario (-1 = Todos, defecto v3.3)
    // y canal que se esta descargando ahora mismo.
    private int historySelection = HistoryUi.ALL;
    private int historyChannel = 0;
    private History.Assembler assembler;
    private boolean historyActive = false;
    private final Runnable historyTimeout = new Runnable() {
        public void run() { finishHistory("timeout"); }
    };
    private final Runnable historyIdle = new Runnable() {
        public void run() { finishHistory("sin tramas nuevas"); }
    };

    // Editor de puntos (v3.3): cambiar o borrar UNA muestra guardada.
    // No hay borrado de todo el historico.
    // v3.5: barra de desplazamiento permanente en la lista y
    // navegación Anterior/Siguiente punto a punto, con la ventana
    // de 48 muestras desplazándose al salir de ella.
    private int editorSeries = 0;
    // v4.7 (M4): estacion capturada al abrir el editor; si el
    // visor cambia detras, titulo y edicion siguen en la misma.
    private String editorStation = Archive.UNKNOWN_STATION;
    private long editorSelectedTMin = Long.MIN_VALUE;
    private int editorWindowFrom = -1; // -1: ultimas muestras
    // v3.7: la serie se elige en un desplegable de una sola fila
    // fija arriba (la rejilla de 13 botones ocupaba media
    // pantalla y obligaba a bajar arrastrando todo el editor).
    private Button editorSeriesButton;
    private PopupWindow editorSeriesPopup;
    private LinearLayout editorListBox;
    private ScrollView editorListScroll;
    private Button editorSelectedRow;
    private Button editorPrevButton;
    private Button editorNextButton;
    private TextView editorPositionView;
    private TextView editorSelectedView;
    private TextView editorStatusView;
    private EditText editorDateInput;
    private EditText editorTempInput;
    private EditText editorHumInput;
    private LinearLayout editorHumRow;
    private TextView editorTempLabel;
    private TextView editorHumLabel;
    // v3.6: el editor abre su propia ventana a pantalla completa,
    // para que la barra de la lista no resbale sobre el scroll de
    // la pestaña Histórico que queda detrás.
    private LinearLayout editorOverlay;
    private boolean editorOpen = false;
    private boolean editorEdited = false; // refrescar gráfica al cerrar

    @Override
    protected void onCreate(final Bundle saved) {
        super.onCreate(saved);
        ble = new BleManager(this, this);
        viewerChannels[0] = true;
        loadStationNames();
        loadSensorPrefs();
        SharedPreferences prefsMode = getSharedPreferences(PREFS, MODE_PRIVATE);
        batteryMode = HistoryUi.indexOrDefault(
                prefInt(prefsMode, "modo_bateria", MODE_OPEN),
                3, MODE_OPEN);
        lastConnectionAt = prefLong(prefsMode,
                "ultima_conexion", 0);
        if (lastConnectionAt < 0
                || lastConnectionAt > System.currentTimeMillis()
                        + 86400000L) {
            lastConnectionAt = 0;
        }
        lastDownloadSummary = prefString(prefsMode,
                "ultima_descarga_historico", null, 500);
        lastDownloadDetail = prefString(prefsMode,
                "ultima_descarga_detalle", null, 20000);
        prefsMode.edit().remove("historico_pausado_hasta").apply();
        ble.setMaxReconnectAttempts(batteryMode == MODE_ALWAYS ? -1 : 2);
        SharedPreferences prefs0 = getSharedPreferences(PREFS, MODE_PRIVATE);
        String knownHash = prefString(prefs0, KEY_ADDR_HASH,
                null, 128);
        if (HistoryUi.validHash(knownHash)) {
            viewerStation = Archive.stationKeyFromHash(knownHash);
        }
        if (processArchive != null) {
            // Recreacion: archivo ya recuperado en este proceso.
            archive = processArchive;
            archive.setCurrentStation(viewerStation);
            migrateDailyHistoryAttempt(archive.currentStation());
            archiveReady = true;
            buildUi();
            restoreUiState(saved);
            refreshViewer();
            refreshLive();
            refreshLastDownload();
            refreshHistoryChips();
            setHistoryStatus(readyHistoryText(), false);
            refreshEditor(true);
            refreshDiag();
            offerPendingRestore();
            ensurePermissions();
            return;
        }
        // v4.7 (M7): arranque en frio fuera del hilo principal.
        // Recuperar/migrar/verificar un archivo grande en onCreate
        // (y bajo el monitor de la clase) podia dar ANR. Pantalla
        // de espera breve y trabajo en segundo plano; la UI y los
        // permisos llegan cuando el archivo esta listo.
        TextView loading = new TextView(this);
        loading.setText("Cargando el archivo…");
        loading.setTextSize(18);
        loading.setTextColor(INK);
        loading.setBackgroundColor(BG);
        loading.setGravity(Gravity.CENTER);
        setContentView(loading);
        final String stationAtStart = viewerStation;
        new Thread(new Runnable() {
            public void run() {
                Archive created;
                synchronized (MainActivity.class) {
                    if (processArchive == null) {
                        processArchive = new Archive(
                                getApplicationContext()
                                        .getFilesDir());
                    }
                    created = processArchive;
                }
                created.setCurrentStation(stationAtStart);
                archive = created;
                migrateDailyHistoryAttempt(
                        created.currentStation());
                created.migrateLegacy(stationAtStart);
                final java.util.List<String> integrity =
                        created.verifyAll();
                migrateV1Csv();
                handler.post(new Runnable() {
                    public void run() {
                        if (destroyed) return;
                        archiveReady = true;
                        buildUi();
                        restoreUiState(saved);
                        for (String line : integrity) {
                            onLog("Archivo: " + line);
                        }
                        refreshViewer();
                        refreshLive();
                        refreshLastDownload();
                        refreshHistoryChips();
                        setHistoryStatus(readyHistoryText(), false);
                        refreshEditor(true);
                        refreshDiag();
                        offerPendingRestore();
                        ensurePermissions();
                    }
                });
            }
        }, "cargar-archivo").start();
    }

    // ---------------- UI ----------------

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    /**
     * v3.5: barra de desplazamiento permanente y visible, no solo
     * al arrastrar. Pulgar en azul aciano sobre carril tenue, con
     * ancho suficiente para verla y agarrarla, para que se sepa que
     * hay más contenido y en qué punto de la lista se está. Se usa
     * en la lista del editor, en las páginas (En vivo, Histórico y
     * Ajustes, donde van dispositivos y diagnóstico) y en las
     * filas horizontales de chips.
     */
    private void makeScrollBarVisible(View v, boolean vertical,
                                      float sizeDp) {
        if (vertical) {
            v.setVerticalScrollBarEnabled(true);
            v.setVerticalScrollbarThumbDrawable(
                    rounded(IconView.CORNFLOWER, 0, sizeDp / 2));
            v.setVerticalScrollbarTrackDrawable(
                    rounded(Color.argb(55, 100, 149, 237), 0, sizeDp / 2));
        } else {
            v.setHorizontalScrollBarEnabled(true);
            v.setHorizontalScrollbarThumbDrawable(
                    rounded(IconView.CORNFLOWER, 0, sizeDp / 2));
            v.setHorizontalScrollbarTrackDrawable(
                    rounded(Color.argb(55, 100, 149, 237), 0, sizeDp / 2));
        }
        v.setScrollbarFadingEnabled(false);
        v.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        v.setScrollBarSize(dp(sizeDp));
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(INK);
        t.setLineSpacing(dp(2), 1f);
        // v3.9: que ninguna palabra se parta ni se corte por la
        // derecha; el salto cae entre palabras, donde debe.
        t.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        t.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        t.setEllipsize(null);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /**
     * Ajusta el bloque de estadísticas al ancho real ya
     * maquetado (sin rellenos; el hueco de la barra lateral ya
     * está fuera porque la página reserva 26 dp a la derecha).
     * Mide cada línea con el Paint del propio TextView, encoge
     * la letra y acorta el formato por niveles si hace falta,
     * para que los datos ocupen una línea sin partir palabras.
     */
    private void fitStatsView() {
        if (statsView == null || lastStatsRaw.length() == 0) return;
        android.util.DisplayMetrics dm =
                getResources().getDisplayMetrics();
        float available = statsView.getWidth()
                - statsView.getPaddingLeft()
                - statsView.getPaddingRight();
        if (available <= 0) {
            // Antes del primer maquetado: estimación con los
            // rellenos conocidos (raíz 32 + página 42 + tarjeta
            // 36 + bloque 4 = 114 dp). Al maquetar, el listener
            // de ancho lo deja exacto.
            available = dm.widthPixels - dp(114);
        }
        final android.graphics.Paint paint =
                new android.graphics.Paint(statsView.getPaint());
        HistoryUi.StatsFit fit = HistoryUi.fitViewerStats(
                lastStatsRaw, available, dm.density, dm.scaledDensity,
                new HistoryUi.TextMeasurer() {
            public float measure(String text, float textPx) {
                paint.setTextSize(textPx);
                return paint.measureText(text);
            }
        });
        if (!fit.text.equals(statsView.getText().toString())) {
            statsView.setText(fit.text);
        }
        statsView.setTextSize(TypedValue.COMPLEX_UNIT_PX, fit.textPx);
    }

    private TextView section(String s) {
        TextView t = text(s, 19, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), dp(22), dp(2), dp(8));
        t.setLayoutParams(lp);
        return t;
    }

    private TextView hint(String s) {
        TextView t = text(s, 13, false);
        t.setTextColor(MUTED);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), dp(2), dp(2), dp(8));
        t.setLayoutParams(lp);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        c.setBackground(rounded(CARD, Color.argb(70, 100, 149, 237), 18));
        c.setElevation(dp(3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        c.setLayoutParams(lp);
        return c;
    }

    private void styleChip(Button b, boolean on, int accent) {
        b.setBackground(rounded(on ? IconView.CORNFLOWER : CARD2,
                Color.argb(90, 100, 149, 237), 20));
        b.setTextColor(on ? Color.WHITE : MUTED);
        b.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        if (on && accent != 0 && accent != IconView.CORNFLOWER) {
            b.setBackground(rounded(accent, accent, 20));
            b.setTextColor(Color.rgb(10, 16, 30));
        }
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(Color.WHITE);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(rounded(IconView.CORNFLOWER, 0, 14));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setMinHeight(dp(46));
        b.setMinWidth(0);
        // v3.10: ninguna etiqueta se corta con «…»; si no cabe
        // en una línea, envuelve entre palabras.
        b.setSingleLine(false);
        b.setEllipsize(null);
        b.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        b.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), dp(8), dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    private Button ghostButton(String label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setBackground(rounded(CARD2, Color.argb(110, 100, 149, 237), 14));
        b.setTextColor(INK);
        return b;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    /**
     * Boton que reparte el ancho, texto en una linea. v2.7: mas alto
     * (54 dp) y con separacion generosa entre controles tactiles, para
     * no pulsar el de al lado por error.
     */
    private Button headerButton(String label, boolean ghost,
                                View.OnClickListener l) {
        Button b = ghost ? ghostButton(label, l) : button(label, l);
        // Etiqueta larga o letra grande: envuelve, no se corta.
        b.setSingleLine(false);
        b.setEllipsize(null);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(14);
        b.setMinHeight(dp(54));
        b.setPadding(dp(6), dp(12), dp(6), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(5), dp(6), dp(5), dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * v3.8: desplegable de una sola fila fija a todo el ancho, como
     * el de serie del editor (v3.7). Sustituye a las filas de chips
     * con scroll lateral, que cortaban los nombres («Dormitorio»).
     */
    private Button dropdownButton(View.OnClickListener l) {
        Button b = ghostButton("", l);
        b.setMinHeight(dp(52));
        // 15 sp para que «Sensores: Interior, Exterior, Dormitorio ▾»
        // quepa en una línea a lo ancho, sin cortar el ▾.
        b.setTextSize(15);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        // v4.11: etiqueta entera; envuelve entre palabras antes
        // que cortarse o resumirse.
        b.setSingleLine(false);
        b.setEllipsize(null);
        b.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        b.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(5), dp(6), dp(5), dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * Popup flotante de un desplegable: flota bajo su fila sin
     * empujar el resto de la pantalla, con su propio scroll
     * vertical y barra permanente si hay muchas opciones.
     */
    private PopupWindow dropdownPopup(Button anchor, LinearLayout box,
                                      int rowCount) {
        ScrollView scroll = new ScrollView(this);
        makeScrollBarVisible(scroll, true, 8);
        scroll.addView(box);
        int heightDp = Math.round(
                getResources().getDisplayMetrics().heightPixels
                        / getResources().getDisplayMetrics().density);
        int visibleRows = Math.min(rowCount,
                HistoryUi.editorDropdownRows(heightDp));
        int width = anchor.getWidth();
        if (width <= 0) width = dp(320);
        PopupWindow popup = new PopupWindow(scroll, width,
                dp(visibleRows * 54 + 12), true);
        popup.setBackgroundDrawable(
                rounded(CARD2, Color.argb(120, 100, 149, 237), 14));
        popup.setElevation(dp(10));
        popup.setOutsideTouchable(true);
        popup.showAsDropDown(anchor, 0, dp(4));
        return popup;
    }

    /** Caja de opciones de un desplegable, con hueco para la barra. */
    private LinearLayout dropdownBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(6), dp(6), dp(18), dp(6));
        return box;
    }

    /** Una opción de desplegable: fila completa, ✓ si está elegida. */
    private Button dropdownItem(String label, boolean selected,
                                View.OnClickListener l) {
        Button item = ghostButton(label, l);
        item.setMinHeight(dp(48));
        item.setTextSize(15);
        item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        item.setPadding(dp(14), dp(6), dp(10), dp(6));
        // Nombre largo: que envuelva a otra línea, no que se corte.
        item.setSingleLine(false);
        item.setEllipsize(null);
        styleChip(item, selected, 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), dp(3), dp(2), dp(3));
        item.setLayoutParams(lp);
        return item;
    }

    private boolean dismissPopup(PopupWindow popup) {
        if (popup != null && popup.isShowing()) {
            popup.dismiss();
            return true;
        }
        return false;
    }

    /**
     * Botón compacto superpuesto sobre el gráfico completo:
     * altura táctil suficiente, pero sin franja propia que robe
     * pantalla al gráfico.
     */
    private Button chartOverlayButton(String label, boolean primary,
                                      View.OnClickListener l) {
        Button b = primary ? button(label, l) : ghostButton(label, l);
        b.setTextSize(14);
        b.setSingleLine(true);
        b.setEllipsize(null);
        b.setAutoSizeTextTypeUniformWithConfiguration(
                10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        b.setMinHeight(dp(48));
        b.setMinWidth(dp(92));
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        b.setElevation(dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        lp.setMargins(dp(8), 0, 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * Estadísticas del gráfico completo (v3.14): rango y una
     * línea por serie, en letra pequeña, superpuestas abajo a
     * la izquierda sobre el gráfico. Panel oscuro semitransparente
     * y texto claro para que se lea sobre cualquier línea; el
     * nombre de cada serie va en su color.
     */
    private void updateChartFullscreenStats() {
        if (chartFullscreenStatsText == null
                || lastStatsRaw.length() == 0) return;
        android.util.DisplayMetrics dm =
                getResources().getDisplayMetrics();
        // La pantalla completa fuerza horizontal: el ancho útil es
        // el lado largo aunque aún no haya girado al entrar.
        int landscapeWidth = Math.max(dm.widthPixels, dm.heightPixels);
        int landscapeHeight = Math.min(dm.widthPixels, dm.heightPixels);
        // Margen izquierdo 72 dp (fuera las etiquetas Y), derecho
        // de seguridad 24 dp y relleno del panel 20 dp.
        float available = Math.min(dp(540),
                landscapeWidth - dp(72 + 24 + 20));
        final android.graphics.Paint paint =
                new android.graphics.Paint(
                        chartFullscreenStatsText.getPaint());
        HistoryUi.StatsFit fit = HistoryUi.fitCompactViewerStats(
                lastStatsRaw, available, dm.density, dm.scaledDensity,
                new HistoryUi.TextMeasurer() {
            public float measure(String text, float textPx) {
                paint.setTextSize(textPx);
                return paint.measureText(text);
            }
        });
        SpannableStringBuilder styled =
                new SpannableStringBuilder(fit.text);
        String[] lines = fit.text.split("\n", -1);
        int offset = 0;
        for (int i = 0; i < lines.length; i++) {
            int lineEnd = offset + lines[i].length();
            if (i == 0) {
                styled.setSpan(new ForegroundColorSpan(MUTED),
                        offset, lineEnd,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                int colon = lines[i].indexOf(':');
                int seriesIndex = i - 1;
                if (colon > 0 && seriesIndex >= 0
                        && seriesIndex < lastChartSeriesColors.length) {
                    styled.setSpan(new ForegroundColorSpan(
                            lastChartSeriesColors[seriesIndex]),
                            offset, offset + colon + 1,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    styled.setSpan(new StyleSpan(Typeface.BOLD),
                            offset, offset + colon + 1,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            offset = lineEnd + 1;
        }
        chartFullscreenStatsText.setText(styled);
        chartFullscreenStatsText.setTextSize(
                TypedValue.COMPLEX_UNIT_PX, fit.textPx);
        if (chartFullscreenStatsPanel != null) {
            // Con muchas series el panel no se come el gráfico:
            // se acota y se desplaza dentro de su zona.
            int desired = dp(14) + (int) Math.ceil(lines.length
                    * (fit.textPx * 1.3f + dp(1)));
            int cap = Math.min(dp(260),
                    (int) (landscapeHeight * 0.46f));
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams)
                            chartFullscreenStatsPanel.getLayoutParams();
            if (lp != null) {
                int height = desired > cap ? cap
                        : ViewGroup.LayoutParams.WRAP_CONTENT;
                if (lp.height != height) {
                    lp.height = height;
                    chartFullscreenStatsPanel.setLayoutParams(lp);
                }
            }
        }
    }

    /**
     * v2.9/v3.13/v3.14: grafico en horizontal a pantalla completa sin
     * girar el movil a mano. Se fuerza landscape (funciona aunque
     * la rotacion automatica este bloqueada), se mueve el mismo
     * ChartView a una capa que cubre la ventana y se ocultan las
     * barras del sistema. Como la actividad no se recrea
     * (configChanges), se conservan series comparadas, parametro,
     * rango y zoom.
     *
     * v3.13: el grafico manda, sin titulo ni bloque robando
     * altura. v3.14: al usuario le gustaba el texto en apaisado,
     * asi que rango y estadisticas vuelven por defecto, en
     * letra pequena superpuesta abajo a la izquierda sobre el
     * grafico; «Ocultar»/«Datos» lo esconde o lo muestra.
     */
    private void enterChartFullscreen() {
        if (chartFullscreen || chart == null) return;
        chartFullscreen = true;
        chartFullscreenStatsVisible = true;
        orientationBeforeFullscreen = getRequestedOrientation();
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);

        chartFullscreenOverlay = new FrameLayout(this);
        chartFullscreenOverlay.setBackgroundColor(BG);
        chartFullscreenOverlay.setPadding(dp(6), dp(4), dp(6), dp(4));

        if (chart.getParent() instanceof ViewGroup) {
            ((ViewGroup) chart.getParent()).removeView(chart);
        }
        chart.setFillHeight(true);
        chart.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        chartFullscreenOverlay.addView(chart);

        // Panel de estadísticas superpuesto abajo a la izquierda,
        // visible al entrar (v3.14), sin robar altura al gráfico.
        // Margen izquierdo fuera de las etiquetas Y y margen
        // inferior fuera de las etiquetas X.
        chartFullscreenStatsText = text("", 12, false);
        chartFullscreenStatsText.setTextColor(INK);
        chartFullscreenStatsText.setLineSpacing(dp(1), 1f);
        chartFullscreenStatsText.setPadding(dp(10), dp(7), dp(10), dp(7));
        chartFullscreenStatsText.setMaxWidth(dp(560));
        ScrollView statsPanel = new ScrollView(this);
        chartFullscreenStatsPanel = statsPanel;
        statsPanel.setBackground(rounded(
                Color.argb(208, 10, 17, 32),
                Color.argb(175, 100, 149, 237), 12));
        statsPanel.setElevation(dp(7));
        statsPanel.setVerticalScrollBarEnabled(true);
        statsPanel.addView(chartFullscreenStatsText,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams statsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        statsLp.setMargins(dp(72), dp(10), dp(10), dp(42));
        statsPanel.setLayoutParams(statsLp);
        statsPanel.setVisibility(View.VISIBLE);
        chartFullscreenOverlay.addView(statsPanel);
        updateChartFullscreenStats();

        LinearLayout controls = row();
        controls.setGravity(Gravity.CENTER_VERTICAL);
        Button data = chartOverlayButton("Ocultar", false,
                new View.OnClickListener() {
            public void onClick(View v) {
                chartFullscreenStatsVisible =
                        !chartFullscreenStatsVisible;
                statsPanel.setVisibility(chartFullscreenStatsVisible
                        ? View.VISIBLE : View.GONE);
                ((Button) v).setText(chartFullscreenStatsVisible
                        ? "Ocultar" : "Datos");
                if (chartFullscreenStatsVisible) {
                    updateChartFullscreenStats();
                }
            }
        });
        controls.addView(data);
        Button close = chartOverlayButton("Cerrar", true,
                new View.OnClickListener() {
            public void onClick(View v) { exitChartFullscreen(); }
        });
        controls.addView(close);
        FrameLayout.LayoutParams controlsLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.END);
        controlsLp.setMargins(dp(10), dp(8), dp(10), dp(8));
        controls.setLayoutParams(controlsLp);
        chartFullscreenOverlay.addView(controls);

        ViewGroup decor = (ViewGroup) getWindow().getDecorView();
        decor.addView(chartFullscreenOverlay,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        if (getWindow().getInsetsController() != null) {
            getWindow().getInsetsController().setSystemBarsBehavior(
                    android.view.WindowInsetsController
                            .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            getWindow().getInsetsController().hide(
                    WindowInsets.Type.systemBars());
        }
        chart.requestLayout();
    }

    private void exitChartFullscreen() {
        if (!chartFullscreen) return;
        chartFullscreen = false;
        chartFullscreenStatsVisible = true;
        chartFullscreenStatsText = null;
        chartFullscreenStatsPanel = null;
        if (chartFullscreenOverlay != null
                && chartFullscreenOverlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) chartFullscreenOverlay.getParent())
                    .removeView(chartFullscreenOverlay);
        }
        chartFullscreenOverlay = null;
        if (chart != null) {
            if (chart.getParent() instanceof ViewGroup) {
                ((ViewGroup) chart.getParent()).removeView(chart);
            }
            chart.setFillHeight(false);
            chart.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            if (viewerCard != null) {
                // De vuelta justo antes de las estadísticas, como
                // estaba; estas ya no se mueven a pantalla completa.
                int statsIndex = statsView == null ? -1
                        : viewerCard.indexOfChild(statsView);
                if (statsIndex >= 0) viewerCard.addView(chart, statsIndex);
                else viewerCard.addView(chart);
            }
        }
        if (getWindow().getInsetsController() != null) {
            getWindow().getInsetsController().show(
                    WindowInsets.Type.systemBars());
        }
        setRequestedOrientation(orientationBeforeFullscreen);
        if (chart != null) chart.requestLayout();
    }

    @Override
    public void onBackPressed() {
        if (dismissPopup(editorSeriesPopup)
                || dismissPopup(sensorsPopup)
                || dismissPopup(stationPopup)
                || dismissPopup(rangePopup)) {
            return;
        }
        if (editorOpen) {
            closeEditor();
            return;
        }
        if (chartFullscreen) {
            exitChartFullscreen();
            return;
        }
        super.onBackPressed();
    }

    private void switchTab(int tab) {
        currentTab = tab;
        for (int i = 0; i < tabPages.size(); i++) {
            tabPages.get(i).setVisibility(i == tab ? View.VISIBLE : View.GONE);
        }
        // v3.18: arriba solo En vivo e Histórico; Ajustes es el
        // botón de abajo a la derecha.
        for (int i = 0; i < tabButtons.size(); i++) {
            styleChip(tabButtons.get(i), i == tab, 0);
        }
        if (settingsButton != null) {
            styleChip(settingsButton, tab == 2, 0);
        }
        // v3.28: al entrar en cada pestaña, textos al día. El
        // botón de altitud enseñaba el valor antiguo tras
        // guardarlo y la línea de última descarga envejecía si
        // la app seguía abierta al cambiar el día.
        if (tab == 0) {
            refreshBatteryBanner();
            refreshLive(); // reajusta previsión al volver (M6)
        } else if (tab == 1 && chart != null) {
            refreshViewer();
            refreshLastDownload();
        } else if (tab == 2) {
            refreshAltitudeButton();
            refreshModeButtons();
            refreshDiag();
        }
    }

    /** Texto del botón de altitud según el valor guardado. */
    private void refreshAltitudeButton() {
        if (altitudeButton != null) {
            altitudeButton.setText(
                    HistoryUi.altitudeButtonLabel(altitudeApp));
        }
    }

    /** Aviso visible breve; nada importante solo en diagnóstico. */
    private void toast(String msg) {
        if (destroyed || isFinishing()) return;
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    /** Aviso visible que hay que leer y confirmar. */
    private void showMessage(String title, String msg) {
        if (destroyed || isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("Entendido", null)
                .show();
    }

    /**
     * Tocar un sensor abre su historico, como la app original, dejando
     * solo ese sensor seleccionado (lo mas claro: se ve su serie sin
     * ruido). Para comparar, en Historico se anaden mas sensores
     * en el desplegable «Sensores».
     */
    private void openHistoryFor(int channel, int param) {
        viewerParam = param;
        for (int i = 0; i < viewerChannels.length; i++) {
            viewerChannels[i] = i == channel;
        }
        switchTab(1);
        chart.setRange(RANGES[viewerRange]);
        refreshViewer();
    }

    private LinearLayout page() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        // Hueco a la derecha para la barra permanente: que
        // nunca tape texto ni quede pegada a las tarjetas.
        page.setPadding(dp(5), dp(6), dp(13), dp(36));
        return page;
    }

    private ScrollView pageScroll(LinearLayout page) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        // Barra permanente: dispositivos y diagnóstico viven en
        // estas páginas y antes no se veía que hubiera más abajo.
        makeScrollBarVisible(scroll, true, 8);
        scroll.addView(page);
        return scroll;
    }

    private void buildUi() {
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(14), dp(16), 0);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                v.setPadding(dp(16) + insets.getSystemWindowInsetLeft(),
                        dp(14) + insets.getSystemWindowInsetTop(),
                        dp(16) + insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        setContentView(root);

        TextView title = text("Estación BAR218HG", 25, true);
        title.setTextColor(IconView.CORNFLOWER);
        // v4.20: título centrado, a petición del usuario.
        title.setGravity(Gravity.CENTER);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(title);
        statusView = text("Sin conectar", 14, false);
        statusView.setTextColor(MUTED);
        // Estado largo: envuelve entero, sin puntos suspensivos.
        statusView.setPadding(dp(2), dp(2), dp(2), dp(6));
        // v3.18: arriba nada de avisos bajo el título; el estado
        // se resume en la línea corta de abajo en En vivo.

        // Indicador de descarga (v3.8): en el flujo, entre el
        // estado y las pestañas, para que no tape título ni
        // pestañas. Rojo bien visible, con lo que queda por bajar;
        // oculto en cuanto termina o se interrumpe la descarga.
        // v4.20 (propuesta C): título centrado, barra de
        // progreso roja y detalle centrado en letra menor.
        downloadBannerView = new LinearLayout(this);
        downloadBannerView.setOrientation(LinearLayout.VERTICAL);
        downloadBannerView.setBackground(rounded(
                Color.argb(46, 229, 57, 53),
                Color.argb(160, 229, 57, 53), 12));
        downloadBannerView.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dbLp.setMargins(0, dp(2), 0, dp(8));
        downloadBannerView.setLayoutParams(dbLp);
        downloadBannerView.setVisibility(View.GONE);
        int bannerRed = Color.rgb(255, 92, 92);
        downloadBannerTitle = text("", 14, true);
        downloadBannerTitle.setTextColor(bannerRed);
        downloadBannerTitle.setGravity(Gravity.CENTER);
        // Sin límite de líneas ni elipsis: un nombre de sensor
        // largo envuelve centrado, nunca queda cortado.
        downloadBannerTitle.setLayoutParams(
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        downloadBannerView.addView(downloadBannerTitle);
        downloadBannerProgress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        downloadBannerProgress.setMax(1000);
        downloadBannerProgress.setProgress(0);
        downloadBannerProgress.setProgressTintList(
                ColorStateList.valueOf(bannerRed));
        downloadBannerProgress.setProgressBackgroundTintList(
                ColorStateList.valueOf(
                        Color.argb(90, 229, 57, 53)));
        LinearLayout.LayoutParams dbpLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        dbpLp.setMargins(dp(6), dp(8), dp(6), dp(8));
        downloadBannerProgress.setLayoutParams(dbpLp);
        downloadBannerView.addView(downloadBannerProgress);
        downloadBannerDetail = text("", 13, true);
        downloadBannerDetail.setTextColor(bannerRed);
        downloadBannerDetail.setGravity(Gravity.CENTER);
        downloadBannerDetail.setSingleLine(true);
        downloadBannerDetail.setEllipsize(null);
        downloadBannerDetail.setLayoutParams(
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        downloadBannerView.addView(downloadBannerDetail);
        root.addView(downloadBannerView);

        // v2.7: arriba solo titulo, estado y pestanas. Buscar /
        // Desconectar / Dispositivos van abajo del todo (se usan poco
        // y arriba se pulsaban por error al estar tan juntos).

        // Pestanas
        LinearLayout tabBar = row();
        String[] tabNames = {"En vivo", "Histórico"};  // v3.18
        for (int i = 0; i < tabNames.length; i++) {
            final int ti = i;
            Button b = headerButton(tabNames[i], true,
                    new View.OnClickListener() {
                        public void onClick(View v) { switchTab(ti); }
                    });
            b.setTextSize(16);
            tabButtons.add(b);
            tabBar.addView(b);
        }
        root.addView(tabBar);

        android.widget.FrameLayout pages = new android.widget.FrameLayout(this);
        LinearLayout.LayoutParams pagesLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        pages.setLayoutParams(pagesLp);
        root.addView(pages);
        LinearLayout live = page();
        LinearLayout hist = page();
        LinearLayout settings = page();
        tabPages.add(pageScroll(live));
        tabPages.add(pageScroll(hist));
        tabPages.add(pageScroll(settings));
        for (View pv : tabPages) pages.addView(pv);

        // Fila inferior: Buscar / Desconectar / Dispositivos, abajo del
        // todo y bien separados entre si.
        View divider = new View(this);
        divider.setBackgroundColor(Color.argb(70, 100, 149, 237));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        divLp.setMargins(0, dp(4), 0, dp(2));
        divider.setLayoutParams(divLp);
        root.addView(divider);
        LinearLayout bottomBar = row();
        bottomBar.setPadding(0, dp(2), 0, dp(8));
        scanButton = headerButton("Buscar", false, new View.OnClickListener() {
            public void onClick(View v) {
                if (ble.isScanning()) ble.stopScan();
                else if (!permissionsReady) {
                    // v4.6: Buscar re-pide permisos parciales/denegados.
                    ensurePermissions();
                } else if (!ble.isEnabled()) {
                    externalActivity = true;
                    try {
                        startActivity(new Intent(BluetoothAdapter
                                .ACTION_REQUEST_ENABLE));
                    } catch (Exception e) {
                        externalActivity = false;
                        toast("Activa el Bluetooth primero.");
                    }
                } else {
                    userDisconnected = false;
                    setDevicesVisible(true);
                    startScanFlow();
                }
                refreshButtons();
                refreshBatteryBanner();
            }
        });
        bottomBar.addView(scanButton);
        bottomBar.addView(headerButton("Desconectar", true,
                new View.OnClickListener() {
            public void onClick(View v) {
                userDisconnected = true;
                keepThisSession = false;
                handler.removeCallbacks(autoDisconnect);
                handler.removeCallbacks(autoSyncStart);
                autoSyncActive = false;
                clearPendingManualHistory();
                cancelDownloadQueue("has pulsado Desconectar");
                ble.disconnect();
                refreshButtons();
                refreshBatteryBanner();
            }
        }));
        devicesToggle = headerButton("Dispositivos", true,
                new View.OnClickListener() {
            public void onClick(View v) {
                switchTab(0);
                setDevicesVisible(!devicesVisible);
            }
        });
        bottomBar.addView(devicesToggle);
        settingsButton = headerButton("Ajustes", true,
                new View.OnClickListener() {
            public void onClick(View v) { switchTab(2); }
        });
        bottomBar.addView(settingsButton);
        // v3.18: cuatro botones abajo, legibles en una línea.
        for (int i = 0; i < bottomBar.getChildCount(); i++) {
            Button bb = (Button) bottomBar.getChildAt(i);
            bb.setSingleLine(true);
            bb.setEllipsize(null);
            bb.setPadding(dp(4), dp(12), dp(4), dp(12));
            bb.setAutoSizeTextTypeUniformWithConfiguration(
                    9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            // v3.21: mismo tamaño en los cuatro (antes autosize
            // independiente: Buscar grande, Desconectar pequeño).
            bb.setTextSize(13);
        }
        root.addView(bottomBar);

        // ---------- Pestana En vivo ----------
        devicesSection = new LinearLayout(this);
        devicesSection.setOrientation(LinearLayout.VERTICAL);
        devicesSection.addView(section("Dispositivos cercanos"));
        devicesSection.addView(hint("Tu estación anuncia «IDTW218H» "
                + "(«IDTW218P» en modo emparejamiento). Tócala para conectar."));
        devicesBox = new LinearLayout(this);
        devicesBox.setOrientation(LinearLayout.VERTICAL);
        devicesSection.addView(devicesBox);
        // v3.18: se añade al final de En vivo; la previsión va
        // primera, justo bajo las pestañas.

        // Banner de conexion/bateria: explica si los datos son en vivo
        // o de la ultima conexion, y permite reconectar o mantener.
        LinearLayout banner = card();
        batteryBannerText = text("", 16, true);
        batteryBannerText.setGravity(Gravity.CENTER);
        batteryBannerText.setSingleLine(true);
        batteryBannerText.setEllipsize(null);
        // v3.20: ancho acotado a la tarjeta; sin esto el TextView
        // era WRAP_CONTENT, el auto-ajuste no tenia limite contra
        // el que encoger y la linea desbordaba centrada por ambos
        // lados («esconectado ... 40 datc» en el móvil de referencia).
        batteryBannerText.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // v3.21: margen claro a ambos lados (12 dp propios, ademas
        // de los 18 dp de la tarjeta) para que la linea no quede
        // pegada a los bordes en el móvil de referencia.
        batteryBannerText.setPadding(dp(12), 0, dp(12), 0);
        batteryBannerText.setAutoSizeTextTypeUniformWithConfiguration(
                9, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        banner.addView(batteryBannerText);
        batteryBannerButton = button("Reconectar ahora",
                new View.OnClickListener() {
            public void onClick(View v) { onBatteryBannerButton(); }
        });
        LinearLayout.LayoutParams bbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bbLp.setMargins(0, dp(8), 0, dp(2));
        batteryBannerButton.setLayoutParams(bbLp);
        batteryBannerButton.setMinHeight(dp(54));
        banner.addView(batteryBannerButton);
        // v2.9: el aviso se anade al final de En vivo, debajo de los
        // datos (pronostico/presion y tarjetas), que es mas visual.

        // Cabecera: pronostico + presion + grafica 24 h, en una tarjeta
        LinearLayout head = card();
        head.setBackground(rounded(Color.rgb(27, 42, 78),
                Color.argb(140, 100, 149, 237), 20));
        head.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openHistoryFor(0, 2); }
        });
        // v3.17: solo cambia esta tarjeta. Previsión calculada por
        // la app (12 h, presión + Exterior), no el icono de la
        // estación. Todo justificado a los mismos márgenes.
        TextView forecastLabel = text("PRÓXIMAS 12 HORAS", 13, true);
        forecastLabel.setTextColor(IconView.CORNFLOWER);
        head.addView(forecastLabel);
        LinearLayout forecastCard = row();
        forecastCard.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        fcLp.setMargins(0, dp(4), 0, 0);
        forecastCard.setLayoutParams(fcLp);
        forecastIcon = new IconView(this, IconView.FORECAST, 88);
        forecastCard.addView(forecastIcon);
        LinearLayout forecastTexts = new LinearLayout(this);
        forecastTexts.setOrientation(LinearLayout.VERTICAL);
        forecastTexts.setPadding(dp(14), 0, 0, 0);
        forecastTexts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        forecastPhrase = text("Esperando datos...", 22, true);
        forecastPhrase.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        forecastTexts.addView(forecastPhrase);
        forecastSub = text("", 18, true);
        forecastSub.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        forecastTexts.addView(forecastSub);
        forecastConfidence = text("", 16, true);
        forecastConfidence.setTextColor(Color.rgb(255, 196, 64));
        LinearLayout.LayoutParams confLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        confLp.setMargins(0, dp(4), 0, 0);
        forecastConfidence.setLayoutParams(confLp);
        // v4.16: si el ancho real llega despues del primer
        // ajuste (o cambia), reajustar: la linea amarilla no
        // debe envolver ni tapar el subtitulo.
        forecastConfidence.addOnLayoutChangeListener(
                new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t,
                    int right, int b, int ol, int ot,
                    int oright, int ob) {
                if (right - l != oright - ol && right > l) {
                    fitForecastLine(forecastConfidence, 16f, 10f);
                }
            }
        });
        forecastTexts.addView(forecastConfidence);
        forecastCard.addView(forecastTexts);
        head.addView(forecastCard);
        // v3.27: alerta de hielo parpadeante, equivalente al
        // ICE ALERT de la estación. Oculta sin condiciones.
        iceAlertBanner = row();
        iceAlertBanner.setGravity(Gravity.CENTER_VERTICAL);
        iceAlertBanner.setBackground(rounded(Color.rgb(16, 58, 84),
                Color.argb(200, 165, 220, 250), 16));
        iceAlertBanner.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams iceLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        iceLp.setMargins(0, dp(10), 0, 0);
        iceAlertBanner.setLayoutParams(iceLp);
        iceAlertBanner.addView(new IconView(this,
                IconView.SNOWFLAKE, 36));
        LinearLayout iceTexts = new LinearLayout(this);
        iceTexts.setOrientation(LinearLayout.VERTICAL);
        iceTexts.setPadding(dp(12), 0, 0, 0);
        iceTexts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView iceTitle = text("Alerta de hielo", 18, true);
        iceTitle.setTextColor(Color.rgb(165, 220, 250));
        iceTexts.addView(iceTitle);
        iceAlertReason = text("", 13, false);
        iceTexts.addView(iceAlertReason);
        iceAlertBanner.addView(iceTexts);
        iceAlertBanner.setVisibility(View.GONE);
        head.addView(iceAlertBanner);
        View forecastDivider = new View(this);
        forecastDivider.setBackgroundColor(
                Color.argb(110, 100, 149, 237));
        LinearLayout.LayoutParams fDivLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        fDivLp.setMargins(0, dp(10), 0, dp(8));
        forecastDivider.setLayoutParams(fDivLp);
        head.addView(forecastDivider);
        for (int i = 0; i < forecastReasons.length; i++) {
            forecastReasons[i] = text("", 14, false);
            forecastReasons[i].setTextColor(i == 2 ? MUTED : INK);
            // Ancho completo de la tarjeta, justificado a los
            // mismos márgenes que divisor y gráfica. Sin línea
            // única forzada: el auto-ajuste encoge la letra y,
            // solo con fuentes enormes, envuelve entre palabras
            // antes que cortarse por la derecha.
            forecastReasons[i].setLayoutParams(
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            forecastReasons[i].setSingleLine(false);
            head.addView(forecastReasons[i]);
        }
        pressureSpark = new PressureSparkView(this);
        LinearLayout.LayoutParams sparkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sparkLp.setMargins(0, dp(10), 0, dp(2));
        pressureSpark.setLayoutParams(sparkLp);
        head.addView(pressureSpark);
        live.addView(head);

        // Resumen de la corrección automática tras cambio de pilas.
        batteryFixView = text("", 15, true);
        batteryFixView.setPadding(dp(4), dp(8), dp(4), dp(8));
        batteryFixView.setVisibility(View.GONE);
        live.addView(batteryFixView);

        // Ultima descarga del historico (v3.3): que se sepa que ya
        // esta hecho sin pulsar nada.
        // v3.18: sin aviso de última descarga arriba; va resumido
        // en la única línea corta de abajo. El detalle completo
        // sigue en Histórico.

        liveBox = new LinearLayout(this);
        liveBox.setOrientation(LinearLayout.VERTICAL);
        live.addView(liveBox);
        // v3.18: abajo solo la línea corta + Reconectar; sin
        // párrafos de instrucciones ni avisos duplicados.
        live.addView(banner);
        live.addView(devicesSection);

        // ---------- Pestana Historico ----------
        // v3.8: sin párrafo de instrucciones (está en Ajustes →
        // «Cómo funciona el histórico»); solo una línea corta con
        // muestras y tamaño.
        hist.addView(section("Archivo y visor"));
        archiveInfo = text("", 13, false);
        archiveInfo.setTextColor(MUTED);
        archiveInfo.setPadding(dp(2), 0, dp(2), dp(6));
        hist.addView(archiveInfo);

        viewerCard = card();
        // Estación en desplegable de una fila, sin scroll lateral.
        stationDropdownButton = dropdownButton(new View.OnClickListener() {
            public void onClick(View v) { showStationDropdown(); }
        });
        viewerCard.addView(stationDropdownButton);

        LinearLayout paramRow = row();
        String[] params = {"Temperatura", "Humedad", "Presión"};
        for (int i = 0; i < params.length; i++) {
            final int pi = i;
            Button b = headerButton(params[i], true, new View.OnClickListener() {
                public void onClick(View v) {
                    viewerParam = pi;
                    refreshViewer();
                }
            });
            // v3.12: «Temperatura» no se parte «Temperatur/a»:
            // una linea, letra autoajustada 10-14 sp y poco relleno.
            b.setSingleLine(true);
            b.setEllipsize(null);
            b.setPadding(dp(4), dp(12), dp(4), dp(12));
            b.setAutoSizeTextTypeUniformWithConfiguration(
                    10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            b.setTextSize(13); // uniforme en la fila (v3.21)
            paramButtons.add(b);
            paramRow.addView(b);
        }
        viewerCard.addView(paramRow);

        // Sensores a comparar en desplegable multiselección de una
        // fila (v3.8): la fila de chips se desplazaba hacia los
        // lados y cortaba «Dormitorio».
        sensorsDropdownButton = dropdownButton(new View.OnClickListener() {
            public void onClick(View v) { showSensorsDropdown(); }
        });
        viewerCard.addView(sensorsDropdownButton);

        // v3.28: con «Presión» la fila de sensores no sirve; en su
        // sitio, tres botones iguales Estación / Nivel del mar /
        // Las dos, sin añadir altura. Solo visibles en Presión.
        pressureModeRow = row();
        String[] pressureModes = {"Estación", "Nivel del mar", "Las dos"};
        for (int i = 0; i < pressureModes.length; i++) {
            final int mi = i;
            Button b = headerButton(pressureModes[i], true,
                    new View.OnClickListener() {
                public void onClick(View v) {
                    pressureMode = mi;
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putInt("visor_presion_modo", mi).apply();
                    refreshViewer();
                }
            });
            b.setSingleLine(true);
            b.setEllipsize(null);
            b.setPadding(dp(4), dp(12), dp(4), dp(12));
            b.setTextSize(13); // uniforme con la fila de parámetros
            // «Nivel del mar» es la etiqueta larga: autoajuste
            // acotado para que nunca se corte en vertical.
            b.setAutoSizeTextTypeUniformWithConfiguration(
                    10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            pressureModeButtons.add(b);
            pressureModeRow.addView(b);
        }
        pressureModeRow.setVisibility(View.GONE);
        viewerCard.addView(pressureModeRow);

        // Aviso solo si se pide nivel del mar y no se puede
        // calcular por falta de altitud (v3.28): no se inventa.
        pressureNotice = text("", 13, false);
        pressureNotice.setTextColor(Color.rgb(255, 183, 77));
        pressureNotice.setPadding(dp(7), dp(2), dp(7), dp(6));
        pressureNotice.setVisibility(View.GONE);
        viewerCard.addView(pressureNotice);

        // Rango también en desplegable: en fila de cinco, «Semana»
        // salía cortado («Sem...») en vertical.
        rangeDropdownButton = dropdownButton(new View.OnClickListener() {
            public void onClick(View v) { showRangeDropdown(); }
        });
        viewerCard.addView(rangeDropdownButton);

        Button fullscreenButton = ghostButton(
                "Pantalla completa (horizontal)",
                new View.OnClickListener() {
                    public void onClick(View v) { enterChartFullscreen(); }
                });
        LinearLayout.LayoutParams fsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        // v3.16: mismo margen lateral (5 dp) que los desplegables
        // de arriba; con 0 sobresalía un poco por cada lado y a
        // el usuario le daba toc.
        fsLp.setMargins(dp(5), dp(8), dp(5), dp(4));
        fullscreenButton.setLayoutParams(fsLp);
        fullscreenButton.setSingleLine(false);
        fullscreenButton.setEllipsize(null);
        fullscreenButton.setMinHeight(dp(54));
        viewerCard.addView(fullscreenButton);

        chart = new ChartView(this);
        chart.setListener(new ChartView.Listener() {
            public void onViewChanged(String stats) {
                lastStatsRaw = stats == null ? "" : stats;
                fitStatsView();
                updateChartFullscreenStats();
            }
        });
        viewerCard.addView(chart);
        statsView = text("", 13, false);
        statsView.setTextColor(MUTED);
        // v3.10: nada de autoSize (con alto libre envuelve antes
        // de encoger y «muestras» quedaba suelto). Ancho fijo a
        // todo lo disponible y ajuste medido en fitStatsView()
        // con el Paint real; al cambiar el ancho (girar,
        // pantalla completa) se reajusta solo.
        statsView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        statsView.setPadding(dp(2), dp(8), dp(2), dp(2));
        statsView.addOnLayoutChangeListener(
                new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int left, int top,
                    int right, int bottom, int oldLeft, int oldTop,
                    int oldRight, int oldBottom) {
                if (right - left != oldRight - oldLeft) {
                    fitStatsView();
                }
            }
        });
        viewerCard.addView(statsView);
        hist.addView(viewerCard);

        hist.addView(section("Descargar histórico"));
        LinearLayout histCard = card();
        histCard.addView(hint("Guarda un valor por hora de los últimos "
                + "7 días que la estación tiene en memoria. Se descarga "
                + "solo en la primera conexión del día; después, este "
                + "botón lo fuerza y, si estás desconectado, reconecta "
                + "y descarga sin otro toque."));
        lastDownloadHistView = text("", 14, true);
        lastDownloadHistView.setTextColor(IconView.CORNFLOWER);
        lastDownloadHistView.setPadding(dp(2), dp(2), dp(2), dp(8));
        histCard.addView(lastDownloadHistView);
        TextView hcLabel = text("¿Qué quieres descargar?", 15, true);
        hcLabel.setTextColor(MUTED);
        histCard.addView(hcLabel);
        // Chips grandes en rejilla de 2 columnas, sin scroll lateral:
        // «Todos» a todo el ancho y despues interior y canales con
        // sensor/datos (v3.16: los canales sin datos no se muestran).
        // El seleccionado va en azul aciano con ✓. La rejilla se
        // reconstruye sola si aparece un canal nuevo con datos.
        historyChipsBox = new LinearLayout(this);
        historyChipsBox.setOrientation(LinearLayout.VERTICAL);
        histCard.addView(historyChipsBox);
        rebuildHistoryChips();
        historyButton = button(HistoryUi.buttonLabel(HistoryUi.ALL, null),
                new View.OnClickListener() {
            public void onClick(View v) { startHistory(); }
        });
        historyButton.setMinHeight(dp(58));
        historyButton.setSingleLine(false);
        historyButton.setEllipsize(null);
        historyButton.setTextSize(16);
        LinearLayout.LayoutParams hbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        // v3.16: mismo ancho útil que «Todos» y los chips (4 dp).
        hbLp.setMargins(dp(4), dp(10), dp(4), dp(4));
        historyButton.setLayoutParams(hbLp);
        histCard.addView(historyButton);
        historyProgress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        historyProgress.setMax(History.HOURS);
        historyProgress.setProgress(0);
        historyProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams hpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        hpLp.setMargins(dp(2), dp(6), dp(2), dp(2));
        historyProgress.setLayoutParams(hpLp);
        histCard.addView(historyProgress);
        // Estado y resultado, en el mismo sitio donde se pulsa.
        historyInfo = text("", 15, true);
        historyInfo.setTextColor(INK);
        historyInfo.setBackground(rounded(CARD2,
                Color.argb(90, 100, 149, 237), 12));
        historyInfo.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams hiLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hiLp.setMargins(0, dp(8), 0, dp(2));
        historyInfo.setLayoutParams(hiLp);
        histCard.addView(historyInfo);
        hist.addView(histCard);

        // Editor de puntos (v3.6): en Histórico solo el botón; el
        // editor abre su propia ventana a pantalla completa.
        buildEditorEntry(hist);

        // ---------- Pestana Ajustes ----------
        String versionName = "4.6";
        try {
            versionName = getPackageManager().getPackageInfo(
                    getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        TextView versionView = text("Versión " + versionName, 16, true);
        versionView.setTextColor(IconView.CORNFLOWER);
        versionView.setPadding(dp(2), dp(10), dp(2), dp(2));
        settings.addView(versionView);
        settings.addView(section("Batería de la estación"));
        settings.addView(hint("La estación guarda 7 días de histórico, así "
                + "que no hace falta estar siempre conectado para no perder "
                + "datos: el histórico se descarga automáticamente solo "
                + "en la primera conexión de cada día y se rellenan los "
                + "huecos con una muestra por hora. Después solo se "
                + "descarga si lo fuerzas con el botón de Histórico, que "
                + "reconecta si hace falta. El "
                + "archivo guarda solo ese valor horario de la memoria "
                + "de la estación; las medidas instantáneas de la "
                + "pantalla En vivo se muestran pero no se archivan. "
                + "Elige cómo se conecta la app:"));
        String[][] modes = {
            {"Solo al abrir la app (recomendado, el que menos gasta)",
             "Al abrirla (o volver a ella tras un rato) conecta y muestra "
             + "los datos en vivo y se desconecta solo: a los 30 s si no "
             + "descarga histórico, o 30 s después de descargarlo. "
             + "El histórico de 7 días se descarga automáticamente solo "
             + "en la primera conexión del día; en las demás, solo si "
             + "lo fuerzas con el botón. Entre aperturas no hay "
             + "conexión. Si abres la app al menos una vez por semana "
             + "no se pierde nada; si pasan más de 7 días sin abrirla, "
             + "el tramo anterior quedará como hueco."},
            {"Mientras la app está abierta",
             "Conectado en primer plano mostrando los datos en vivo; "
             + "al salir de la app se desconecta y al volver reconecta. "
             + "El histórico automático es solo en la primera conexión "
             + "del día; después, botón manual. Gasta más que el "
             + "anterior y menos que el permanente."},
            {"Mantener conectado",
             "Conexión permanente con reconexión automática mientras la "
             + "app siga viva. Ojo: si Android cierra la app en segundo "
             + "plano, la conexión se pierde y no se recupera hasta que "
             + "la vuelvas a abrir; el único servicio en segundo "
             + "plano es el de la descarga de histórico mientras "
             + "dura. "
             + "Ves los datos en vivo siempre que la app esté abierta, "
             + "pero es el "
             + "que más batería gasta de la estación. El archivo sigue "
             + "guardando solo un valor por hora, el de la memoria de "
             + "la estación; abriendo la app al menos una vez por "
             + "semana ese histórico horario queda completo."}};
        for (int i = 0; i < modes.length; i++) {
            final int mode = i;
            Button b = ghostButton(modes[i][0] + "\n" + modes[i][1],
                    new View.OnClickListener() {
                public void onClick(View v) { setBatteryMode(mode); }
            });
            b.setSingleLine(false);
            b.setEllipsize(null);
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setTextSize(14);
            b.setMinHeight(dp(64));
            b.setPadding(dp(16), dp(12), dp(16), dp(12));
            LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            modeLp.setMargins(0, dp(6), 0, dp(6));
            b.setLayoutParams(modeLp);
            modeButtons.add(b);
            settings.addView(b);
        }
        settings.addView(hint("No hay opción de reconectar cada X horas en "
                + "segundo plano: exigiría un servicio o trabajo en segundo "
                + "plano permanente, Android limita el escaneo Bluetooth en "
                + "segundo plano y rompería el modelo de permisos de la app "
                + "(solo Bluetooth; el único servicio es el de la "
                + "descarga de histórico mientras dura). Con el "
                + "histórico de 7 "
                + "días no hace falta. La app nunca usa wakelocks ni mantiene "
                + "la pantalla encendida, y el escaneo se detiene en cuanto "
                + "conecta."));

        settings.addView(section("Estación"));
        Button syncButton = button("Sincronizar hora", new View.OnClickListener() {
            public void onClick(View v) {
                handler.removeCallbacks(autoDisconnect);
                refreshBatteryBanner();
                if (!ble.syncTime()) {
                    syncResultView.setText("Primero reconecta con la "
                            + "estación (botón «Reconectar ahora» en En vivo).");
                    syncResultView.setTextColor(Color.rgb(255, 183, 77));
                    onLog("Sincronizar hora: primero conecta con la estación");
                }
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.setMargins(0, dp(4), 0, dp(4));
        syncButton.setLayoutParams(sbLp);
        settings.addView(syncButton);
        syncResultView = text("", 15, true);
        syncResultView.setPadding(dp(2), dp(4), dp(2), dp(4));
        settings.addView(syncResultView);
        settings.addView(hint("La hora se ajusta sola en la primera "
                + "conexión de cada día y siempre que se detecte un "
                + "cambio de pilas (desfase mayor de 2 horas), manteniendo "
                + "la conexión lo necesario. La configuración de la "
                + "estación no se puede leer directamente: la app se "
                + "suscribe a sus indicaciones y espera a que mande su "
                + "configuración actual antes de escribir, para preservar "
                + "el resto de ajustes y verificar después. Nunca escribe "
                + "a ciegas con ceros sin tu confirmación."));

        altitudeButton = ghostButton(
                HistoryUi.altitudeButtonLabel(altitudeApp),
                new View.OnClickListener() {
            public void onClick(View v) { editAltitude(); }
        });
        altitudeButton.setMinHeight(dp(54));
        LinearLayout.LayoutParams altLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        altLp.setMargins(0, dp(4), 0, dp(4));
        altitudeButton.setLayoutParams(altLp);
        settings.addView(altitudeButton);
        settings.addView(hint("Altitud de tu casa para calcular la "
                + "presión a nivel del mar si la estación no la "
                + "corrige ella misma."));
        settings.addView(section("Archivo"));
        LinearLayout exportRow = row();
        exportRow.addView(headerButton("Exportar CSV", true,
                new View.OnClickListener() {
            public void onClick(View v) {
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("text/csv");
                intent.putExtra(Intent.EXTRA_TITLE, "estacion_bar218hg.csv");
                launchFilePicker(intent, REQ_EXPORT);
            }
        }));
        exportRow.addView(headerButton("Exportar copia", true,
                new View.OnClickListener() {
            public void onClick(View v) {
                // v4.2: con el historico vacio no se ofrece guardar:
                // el ZIP resultante no se podria reabrir.
                if (!archive.hasSamples()) {
                    showMessage("Histórico vacío",
                            "Todavía no hay muestras archivadas; "
                            + "no hay nada que exportar.");
                    return;
                }
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/zip");
                intent.putExtra(Intent.EXTRA_TITLE, "estacion_bar218hg_copia.zip");
                launchFilePicker(intent, REQ_BACKUP_EXPORT);
            }
        }));
        exportRow.addView(headerButton("Importar copia", true,
                new View.OnClickListener() {
            public void onClick(View v) {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                launchFilePicker(intent, REQ_BACKUP_IMPORT);
            }
        }));
        settings.addView(exportRow);
        settings.addView(hint("La copia incluye el archivo completo de todas "
                + "las estaciones, para guardarla antes de actualizar y "
                + "restaurarla después. Al importar puedes fusionar sin "
                + "duplicar o sustituir (el archivo actual se aparta antes). "
                + "La copia no va cifrada: guárdala en un sitio seguro."));
        linkImportedButton = ghostButton("Vincular histórico importado",
                new View.OnClickListener() {
            public void onClick(View v) { showLinkImported(); }
        });
        linkImportedButton.setMinHeight(dp(54));
        LinearLayout.LayoutParams linkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        linkLp.setMargins(0, dp(4), 0, dp(4));
        linkImportedButton.setLayoutParams(linkLp);
        settings.addView(linkImportedButton);
        settings.addView(hint("Al cambiar de móvil: une el histórico "
                + "importado a la estación actual, sin compartir su "
                + "dirección Bluetooth. Las lecturas nuevas seguirán "
                + "en la misma serie."));
        pendingBackupButton = ghostButton("Respaldo anterior pendiente",
                new View.OnClickListener() {
            public void onClick(View v) { offerPendingRestore(); }
        });
        pendingBackupButton.setMinHeight(dp(54));
        LinearLayout.LayoutParams pendLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pendLp.setMargins(0, dp(4), 0, dp(4));
        pendingBackupButton.setLayoutParams(pendLp);
        settings.addView(pendingBackupButton);
        settings.addView(hint("Solo activo si una sustitución no pudo "
                + "verificarse: restaurarlo o descartarlo con "
                + "confirmación."));
        refreshPendingBackupButton();

        settings.addView(section("Cómo funciona el histórico"));
        settings.addView(hint("En el visor de Histórico, los sensores a "
                + "comparar se eligen en el desplegable «Sensores» "
                + "(puedes marcar varios). Pellizca la gráfica para "
                + "zoom, arrastra para desplazar y doble toque para "
                + "volver al rango."));
        settings.addView(hint("El archivo guarda solo un valor por hora, "
                + "el que la estación tiene en su memoria de 7 días; las "
                + "medidas instantáneas de En vivo se muestran pero no se "
                + "archivan. Todo queda guardado para siempre en el móvil, "
                + "en formato binario compacto y hora UTC, separado por "
                + "estación. Sin conexión quedan huecos: la línea se "
                + "interrumpe, no se inventan datos."));
        settings.addView(hint("Si un valor histórico coincide en minuto "
                + "con otro diferente ya guardado, se respeta el guardado "
                + "y el histórico se descarta; los huecos sí se rellenan. "
                + "Así, tras un cambio de pilas, el histórico mal fechado "
                + "no ensucia el archivo."));
        settings.addView(hint("Nota sobre los cambios de hora: la estación "
                + "guarda las horas en hora local sin zona. Si la ventana "
                + "de 7 días cruza un cambio de hora y su firmware indexa "
                + "por hora de reloj, las lecturas anteriores al cambio "
                + "podrían quedar desplazadas como máximo 1 hora. Nunca "
                + "más, y no afecta a las posteriores."));

        settings.addView(section("Diagnóstico"));
        settings.addView(hint("Nombre anunciado, servicios y características "
                + "con sus propiedades, últimas tramas crudas en hexadecimal "
                + "y detalle de la última descarga de histórico (tramas, "
                + "horas, conflictos, corte, reloj y RSSI)."));
        LinearLayout diagCard = card();
        diagCard.addView(button("Copiar diagnóstico", new View.OnClickListener() {
            public void onClick(View v) { copyDiagnostic(); }
        }));
        diagView = text("", 12, false);
        diagView.setTextColor(MUTED);
        diagView.setTypeface(Typeface.MONOSPACE);
        diagView.setTextIsSelectable(true);
        diagView.setPadding(0, 0, dp(6), 0);
        diagCard.addView(diagView);
        settings.addView(diagCard);

        switchTab(0);
        refreshBatteryBanner();
    }

    /**
     * Abre el selector de ficheros. Si no se puede, aviso
     * visible y externalActivity vuelve a false: antes el
     * fallo solo iba al diagnóstico y la app se quedaba
     * creyendo que había una actividad externa abierta.
     */
    private void launchFilePicker(Intent intent, int request) {
        if (archiveWorkBusy()) return;
        externalActivity = true;
        try {
            startActivityForResult(intent, request);
        } catch (Exception e) {
            externalActivity = false;
            onLog("No se pudo abrir el selector de ficheros: "
                    + e.getMessage());
            showMessage("No se pudo abrir el selector de ficheros",
                    "No se ha exportado ni importado nada. Motivo: "
                            + e.getMessage());
        }
    }

    private void setDevicesVisible(boolean visible) {
        devicesVisible = visible;
        if (devicesSection != null) {
            devicesSection.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (devicesToggle != null) {
            devicesToggle.setText(visible ? "Ocultar" : "Dispositivos");
        }
    }

    // B5: preferencias con tipo cambiado o corruptas no
    // tumban la app con ClassCastException; se usa el valor
    // por defecto y los textos se acotan al cargar.
    private static String prefString(SharedPreferences p,
                                     String key, String def,
                                     int maxChars) {
        try {
            String v = p.getString(key, def);
            if (v != null && v.length() > maxChars) {
                v = v.substring(0, maxChars);
            }
            return v;
        } catch (ClassCastException e) {
            return def;
        }
    }

    private static int prefInt(SharedPreferences p, String key,
                               int def) {
        try {
            return p.getInt(key, def);
        } catch (ClassCastException e) {
            return def;
        }
    }

    private static long prefLong(SharedPreferences p, String key,
                                 long def) {
        try {
            return p.getLong(key, def);
        } catch (ClassCastException e) {
            return def;
        }
    }

    private void loadSensorPrefs() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        for (int ch = 0; ch <= 11; ch++) {
            String n = prefString(p, "sensor_" + ch, null, 40);
            if (n != null && n.trim().length() > 0) {
                sensorNames.put(ch, n.trim());
            }
        }
        // B2: altitud cargada validada, no solo la escrita.
        altitudeApp = HistoryUi.altitudeOrNone(prefInt(p,
                "altitud_app", Integer.MIN_VALUE));
        pressureMode = HistoryUi.pressureModeOrDefault(
                prefInt(p, "visor_presion_modo",
                        HistoryUi.PRESSURE_BOTH));
        // Aprendizaje por estación, estado mínimo (<2 KB).
        forecastLearning = null;
        forecastLearningStation = null;
    }

    private void renameSensor(final int ch) {
        final EditText input = new EditText(this);
        input.setText(sensorNames.containsKey(ch) ? sensorNames.get(ch) : "");
        input.setHint(ch == 0 ? "Interior" : "Canal " + ch);
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("Nombre del sensor")
                .setMessage("Cómo quieres llamar a "
                        + (ch == 0 ? "la estación interior" : "el canal " + ch)
                        + ". Vacío para volver al nombre por defecto.")
                .setView(input)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Guardar", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String n = input.getText().toString().trim();
                        if (n.length() > 40) {
                            n = n.substring(0, 40).trim();
                            toast("Nombre recortado a 40 caracteres.");
                        }
                        int extBefore = exteriorChannel();
                        SharedPreferences.Editor ed =
                                getSharedPreferences(PREFS, MODE_PRIVATE).edit();
                        if (n.length() == 0) {
                            sensorNames.remove(ch);
                            ed.remove("sensor_" + ch);
                        } else {
                            sensorNames.put(ch, n);
                            ed.putString("sensor_" + ch, n);
                        }
                        ed.commit();
                        if (exteriorChannel() != extBefore) {
                            invalidateForecastLearning(
                                    "canal Exterior cambiado");
                        }
                        refreshLive();
                        refreshViewer();
                        refreshHistoryChips();
                        refreshEditor(true);
                        refreshBatteryBanner();
                    }
                })
                .show();
    }

    private void editAltitude() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_SIGNED
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        if (altitudeApp != Integer.MIN_VALUE) {
            input.setText(String.valueOf(altitudeApp));
        }
        input.setHint("Altitud en metros, p. ej. 120");
        input.setSingleLine(true);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Altitud para corregir la presión")
                .setMessage("Tu estación no envía presión corregida (llega a "
                        + "0,0 hPa y altitud 0 m). Si introduces la altitud de "
                        + "tu casa, la app calcula la presión a nivel del mar "
                        + "con la fórmula barométrica estándar y la etiqueta "
                        + "como calculada por la app. Vacío para quitarla.")
                .setView(input)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Guardar", null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            public void onShow(DialogInterface d) {
                // Guardar sin cerrar si el valor no vale: antes el
                // diálogo se cerraba igual y el único aviso iba al
                // diagnóstico, invisible en Ajustes.
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        String t = input.getText().toString().trim();
                        int h = HistoryUi.parseAltitude(t);
                        if (h == HistoryUi.ALTITUDE_INVALID) {
                            input.setError("Altitud no válida: escribe "
                                    + "un número entre -500 y 6000 m, "
                                    + "o déjalo vacío para quitarla.");
                            input.requestFocus();
                            onLog("Altitud no válida: " + t);
                            return;
                        }
                        double parsed = HistoryUi.parseDecimal(t);
                        if (h != HistoryUi.ALTITUDE_NONE
                                && !Double.isNaN(parsed)
                                && Math.abs(parsed - h) > 0.001) {
                            toast("Altitud redondeada a " + h + " m.");
                            onLog("Altitud redondeada de " + t
                                    + " a " + h + " m");
                        }
                        boolean altChanged = altitudeApp != h;
                        altitudeApp = h;
                        SharedPreferences.Editor ed =
                                getSharedPreferences(PREFS, MODE_PRIVATE).edit();
                        if (h == HistoryUi.ALTITUDE_NONE) {
                            ed.remove("altitud_app");
                        } else {
                            ed.putInt("altitud_app", h);
                        }
                        ed.commit();
                        if (altChanged) {
                            invalidateForecastLearning(
                                    "altitud cambiada");
                        }
                        refreshAltitudeButton();
                        refreshLive();
                        refreshViewer();
                        dialog.dismiss();
                    }
                });
            }
        });
        dialog.show();
    }

    /** Presion a nivel del mar calculada por la app (formula barometrica). */
    private float seaLevel(float p, float tempC) {
        return HistoryUi.seaLevelPressure(p, altitudeApp, tempC);
    }

    private String channelName(int ch) {
        String n = sensorNames.get(ch);
        if (n != null) return n;
        return ch == 0 ? "Interior" : "Canal " + ch;
    }

    // ---------------- Tarjeta de descarga (v3.3) ----------------

    /** ¿Ese canal tiene sensor registrado, nombre o datos guardados? */
    private boolean channelHasSensor(int ch) {
        if (ch == 0) return true;
        if (sensorNames.containsKey(ch)) return true;
        if (state.sensorRegistered(ch)) return true;
        if (state.slots[ch].hasData()) return true;
        // v4.6: UI no bloquea esperando el cerrojo Archive.
        if (archiveWorkActive) return false;
        return archive != null
                && archive.view(archive.currentStation(), ch).n > 0;
    }

    private Button historyChip(final int ch) {
        Button b = ghostButton("", new View.OnClickListener() {
            public void onClick(View v) {
                historySelection = ch;
                refreshHistoryChips();
                if (ch != HistoryUi.ALL && !channelHasSensor(ch)) {
                    setHistoryStatus("El canal " + ch + " no tiene sensor "
                            + "registrado: si descargas, probablemente no "
                            + "vendrán datos. «Todos» descarga interior, "
                            + "presión y los sensores registrados.", false);
                } else if (!queueActive && !historyActive) {
                    setHistoryStatus(readyHistoryText(), false);
                }
                onLog("Descarga elegida: " + (ch == HistoryUi.ALL
                        ? "todos" : channelName(ch)));
            }
        });
        b.setMinHeight(dp(54));
        b.setTextSize(15);
        b.setSingleLine(false);
        b.setEllipsize(null);
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        if (ch != HistoryUi.ALL) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(4), dp(5), dp(4), dp(5));
            b.setLayoutParams(lp);
        }
        historyChipButtons.add(b);
        historyChipChannels.add(ch);
        return b;
    }

    /** Firma de los canales visibles en el selector de descarga. */
    private String historyChipsSignature() {
        StringBuilder sb = new StringBuilder();
        for (int ch = 0; ch <= 10; ch++) {
            sb.append(channelHasSensor(ch) ? '1' : '0');
        }
        return sb.toString();
    }

    /**
     * Reconstruye la rejilla del selector de descarga (v3.16):
     * «Todos» y solo interior + canales con sensor/nombre/datos.
     * Si el número de opciones es impar, un hueco invisible de la
     * misma anchura evita que la última opción se estire a todo el
     * ancho. Si la selección era un canal ya no visible, vuelve a
     * «Todos».
     */
    private void rebuildHistoryChips() {
        if (historyChipsBox == null) return;
        historyChipsSignature = historyChipsSignature();
        boolean[] has = new boolean[11];
        for (int ch = 0; ch <= 10; ch++) has[ch] = channelHasSensor(ch);
        int[] visible = HistoryUi.visibleDownloadChannels(has);
        boolean selectionVisible = historySelection == HistoryUi.ALL;
        for (int i = 0; i < visible.length; i++) {
            if (visible[i] == historySelection) selectionVisible = true;
        }
        if (!selectionVisible) historySelection = HistoryUi.ALL;
        historyChipsBox.removeAllViews();
        historyChipButtons.clear();
        historyChipChannels.clear();
        Button allChip = historyChip(HistoryUi.ALL);
        LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        allLp.setMargins(dp(4), dp(5), dp(4), dp(5));
        allChip.setLayoutParams(allLp);
        historyChipsBox.addView(allChip);
        for (int i = 0; i < visible.length; i += 2) {
            LinearLayout chipRow = row();
            chipRow.addView(historyChip(visible[i]));
            if (i + 1 < visible.length) {
                chipRow.addView(historyChip(visible[i + 1]));
            } else {
                View spacer = new View(this);
                LinearLayout.LayoutParams spLp =
                        new LinearLayout.LayoutParams(
                                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                spLp.setMargins(dp(4), dp(5), dp(4), dp(5));
                spacer.setLayoutParams(spLp);
                chipRow.addView(spacer);
            }
            historyChipsBox.addView(chipRow);
        }
    }

    /** Repinta chips, botón y disponibilidad según selección/estado. */
    private void refreshHistoryChips() {
        // v3.16: si aparece (o desaparece) un canal con datos, la
        // rejilla se rehace sola; los canales sin datos no salen.
        if (historyChipsBox != null
                && !historyChipsSignature().equals(historyChipsSignature)) {
            rebuildHistoryChips();
        }
        boolean busy = queueActive || historyActive
                || pendingManualHistory;
        for (int i = 0; i < historyChipButtons.size(); i++) {
            int ch = historyChipChannels.get(i);
            Button b = historyChipButtons.get(i);
            boolean selected = ch == historySelection;
            boolean has = ch == HistoryUi.ALL || channelHasSensor(ch);
            b.setText(HistoryUi.chipLabel(sensorNames.get(ch), ch, has,
                    selected));
            styleChip(b, selected, 0);
            b.setEnabled(!busy);
            b.setAlpha(busy ? 0.5f : has ? 1f : 0.55f);
        }
        if (historyButton != null) {
            historyButton.setEnabled(!busy);
            historyButton.setText(pendingManualHistory
                    && !queueActive && !historyActive
                    ? (ble.isConnected()
                        ? "Esperando para descargar…" : "Reconectando…")
                    : busy ? "Descargando…"
                    : HistoryUi.buttonLabel(historySelection,
                            sensorNames.get(historySelection)));
            historyButton.setBackground(rounded(
                    busy ? Color.rgb(70, 90, 130) : IconView.CORNFLOWER,
                    0, 14));
            historyButton.setAlpha(busy ? 0.75f : 1f);
        }
        if (historyProgress != null) {
            historyProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
            if (!busy) historyProgress.setProgress(0);
        }
    }

    private String readyHistoryText() {
        if (pendingManualHistory) {
            return ble.isConnected()
                    ? "Conectado. Comprobando la hora y los datos "
                      + "necesarios; el histórico forzado se descargará "
                      + "sin otro toque."
                    : "Reconectando con la estación conocida… Al "
                      + "conectar se descargará el histórico forzado "
                      + "sin otro toque.";
        }
        if (!ble.isConnected()) {
            return "Sin conexión ahora. Pulsa el botón y reconectará "
                    + "con la estación conocida para descargar el "
                    + "histórico sin otro toque. "
                    + dailyHistoryStatusText();
        }
        return "Listo. " + dailyHistoryStatusText()
                + " Pulsa el botón solo si quieres forzarlo ahora.";
    }

    /**
     * Aviso rojo superior sin progreso (reconectar, esperar,
     * reintentar): solo el mensaje, centrado (v4.20).
     */
    private void showDownloadBanner(String msg) {
        if (downloadBannerView == null) return;
        downloadBannerTitle.setText(msg);
        downloadBannerProgress.setVisibility(View.GONE);
        downloadBannerDetail.setVisibility(View.GONE);
        downloadBannerView.setVisibility(View.VISIBLE);
    }

    /**
     * Banda roja de descarga v4.20: título centrado, barra con
     * el avance real de la serie en curso y detalle centrado.
     * Sin detalle (entre canales) la barra va llena.
     */
    private void showDownloadBanner(String title, String detail,
                                    int permille) {
        if (downloadBannerView == null) return;
        downloadBannerTitle.setText(title);
        downloadBannerProgress.setProgress(
                Math.max(0, Math.min(1000, permille)));
        downloadBannerProgress.setVisibility(View.VISIBLE);
        if (detail == null || detail.isEmpty()) {
            downloadBannerDetail.setVisibility(View.GONE);
        } else {
            downloadBannerDetail.setText(detail);
            downloadBannerDetail.setVisibility(View.VISIBLE);
        }
        downloadBannerView.setVisibility(View.VISIBLE);
    }

    /**
     * v4.19: arranca el servicio en primer plano de la descarga.
     * Si Android lo rechaza, se anota y la descarga sigue igual
     * en primer plano; nunca falla por el servicio.
     */
    private void startDownloadService() {
        if (downloadServiceRunning) return;
        try {
            Intent intent = new Intent(this, DownloadService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
            downloadServiceRunning = true;
        } catch (Exception e) {
            onLog("No se pudo iniciar el servicio de descarga ("
                    + e.getClass().getSimpleName()
                    + "); la descarga sigue en primer plano");
        }
    }

    /** Al terminar o cancelarse la cola, el servicio se para. */
    private void stopDownloadService() {
        if (!downloadServiceRunning) return;
        downloadServiceRunning = false;
        try {
            stopService(new Intent(this, DownloadService.class));
        } catch (Exception ignored) {
        }
    }

    /** Al terminar o interrumpirse, el aviso desaparece. */
    private void hideDownloadBanner() {
        if (downloadBannerView == null) return;
        downloadBannerView.setVisibility(View.GONE);
        downloadBannerTitle.setText("");
        downloadBannerDetail.setText("");
        downloadBannerProgress.setProgress(0);
    }

    private void setHistoryStatus(String msg, boolean error) {
        if (historyInfo == null) return;
        historyInfo.setText(msg);
        historyInfo.setTextColor(error
                ? Color.rgb(255, 183, 77) : INK);
    }

    private void refreshLastDownload() {
        String msg = (lastDownloadSummary != null ? lastDownloadSummary
                : "Todavía no se ha descargado el histórico en esta "
                  + "instalación.")
                + "\n" + dailyHistoryStatusText();
        if (lastDownloadView != null) lastDownloadView.setText(msg);
        if (lastDownloadHistView != null) {
            lastDownloadHistView.setText(msg);
        }
    }

    private void recordLastDownload(List<String> names, int newData) {
        recordLastDownload(names, newData, null);
    }

    private void recordLastDownload(List<String> names, int newData,
                                    String incompleteNames) {
        String when = new SimpleDateFormat("dd/MM HH:mm",
                new Locale("es", "ES")).format(new Date());
        lastDownloadSummary = HistoryUi.lastDownloadText(when,
                HistoryUi.joinNames(names), newData, incompleteNames);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("ultima_descarga_historico",
                        lastDownloadSummary).apply();
        refreshLastDownload();
    }

    private String fmtMinute(long epochMinute) {
        return new SimpleDateFormat("dd/MM/yyyy HH:mm",
                new Locale("es", "ES")).format(new Date(epochMinute * 60000L));
    }

    /** Detalle exportable de la ultima descarga (v3.11). */
    private void recordDownloadDetail(String detail) {
        // M5: detalle acotado tambien en preferencias.
        lastDownloadDetail = HistoryUi.capText(detail, 20000);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("ultima_descarga_detalle",
                        lastDownloadDetail).apply();
        refreshDiag();
    }

    // ---- Descarga automatica una vez al dia (v3.15) ----

    private String dailyHistoryAttemptDate(String stationKey) {
        return prefString(getSharedPreferences(PREFS, MODE_PRIVATE),
                DailyHistoryPolicy.attemptKey(stationKey), null, 32);
    }

    private String dailyHistoryAttemptState(String stationKey) {
        return prefString(getSharedPreferences(PREFS, MODE_PRIVATE),
                DailyHistoryPolicy.stateKey(stationKey), null, 32);
    }

    private boolean dailyHistoryAttemptedToday() {
        return DailyHistoryPolicy.attemptedToday(
                dailyHistoryAttemptDate(archive.currentStation()),
                todayLocal());
    }

    /**
     * Al actualizar, si el resumen/diagnostico ya constan de hoy,
     * marcar el intento de la estacion conocida para no repetir la
     * automatica. No se aplica a otra estacion que se conecte
     * despues: su primera conexion del dia sigue descargando.
     */
    private void migrateDailyHistoryAttempt(String stationKey) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (p.contains(DailyHistoryPolicy.attemptKey(stationKey))) return;
        String state = DailyHistoryPolicy.migratedStateForToday(
                lastDownloadSummary, lastDownloadDetail, todayLocal());
        if (state == null) return;
        p.edit()
                .putString(DailyHistoryPolicy.attemptKey(stationKey),
                        todayLocal())
                .putString(DailyHistoryPolicy.stateKey(stationKey), state)
                .commit();
        onLog("Histórico: ya constaba una descarga de hoy; no se "
                + "repetirá automáticamente tras actualizar");
    }

    /**
     * Persistir el intento ANTES de pedir tramas, con commit: si la
     * app se cierra o la descarga se corta, hoy ya no hay otro
     * intento automatico. Los reintentos internos son esta misma
     * cola y no vuelven a marcar.
     */
    private void markDailyHistoryAttempt(int origin) {
        queueOrigin = origin;
        queueStationKey = archive.currentStation();
        queueAttemptDate = todayLocal();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(DailyHistoryPolicy.attemptKey(queueStationKey),
                        queueAttemptDate)
                .putString(DailyHistoryPolicy.stateKey(queueStationKey),
                        DailyHistoryPolicy.STATE_RUNNING)
                .commit();
        refreshLastDownload();
    }

    private void updateDailyHistoryAttemptState(String state) {
        if (queueStationKey == null) return;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(DailyHistoryPolicy.stateKey(queueStationKey),
                        state)
                .commit();
        refreshLastDownload();
    }

    /** Estado diario en lenguaje llano para En vivo e Historico. */
    private String dailyHistoryStatusText() {
        if (pendingManualHistory) {
            return ble.isConnected()
                    ? "Descarga forzada en espera de comprobar la hora "
                      + "y los datos; empezará sin otro toque."
                    : "Descarga forzada pendiente: reconectando con la "
                      + "estación conocida; al conectar descargará sin "
                      + "otro toque.";
        }
        String station = archive.currentStation();
        if (!DailyHistoryPolicy.attemptedToday(
                dailyHistoryAttemptDate(station), todayLocal())) {
            return "Hoy aún no consta descarga del histórico: la "
                    + "primera conexión del día la hará automáticamente.";
        }
        String state = dailyHistoryAttemptState(station);
        if (DailyHistoryPolicy.needsManualRetryWarning(state)) {
            return "Hoy ya se intentó descargar el histórico y quedó "
                    + "incompleto o interrumpido; no se reintentará "
                    + "solo hoy. Pulsa el botón para forzarlo.";
        }
        return "Hoy ya consta la descarga del histórico; no se "
                + "repetirá automáticamente. Otra vez, solo con el "
                + "botón.";
    }

    private void clearPendingManualHistory() {
        if (!pendingManualHistory) return;
        pendingManualHistory = false;
        handler.removeCallbacks(pendingManualTimeout);
        if (!queueActive && !historyActive) hideDownloadBanner();
        refreshHistoryChips();
        refreshLastDownload();
        refreshBatteryBanner();
    }

    private void pendingManualTimedOut() {
        if (!pendingManualHistory) return;
        // v4.6: si ya puede arrancar, arranca; no se queda colgada
        // tras el ajuste diario ni reposteando para siempre.
        if (ble.isConnected() && !queueActive && !historyActive
                && !batteryFixActive && !deferHistoryForClock
                && !batteryFixDeferHistory
                && pendingForeignAddr == null) {
            startPendingManualHistory();
            return;
        }
        if (pendingForeignAddr != null) {
            // B2: ni arrancar ni desconectar la conocida por un
            // timeout mientras se decide la ajena; esperar acotado.
            if (System.currentTimeMillis() - pendingManualSinceMs
                    < 5 * 60000L) {
                handler.postDelayed(pendingManualTimeout, 15000);
            } else {
                clearPendingManualHistory();
                setHistoryStatus("Descarga forzada cancelada: "
                        + "sigue sin decidirse la estación ajena.",
                        true);
            }
            return;
        }
        long waited = System.currentTimeMillis()
                - pendingManualSinceMs;
        if ((ble.isConnected() || queueActive || historyActive
                || batteryFixActive || deferHistoryForClock)
                && waited < 5 * 60000L) {
            handler.postDelayed(pendingManualTimeout, 15000);
            return;
        }
        if (ble.isConnected() && waited >= 5 * 60000L) {
            clearPendingManualHistory();
            setHistoryStatus("La descarga forzada no pudo empezar "
                    + "tras 5 minutos esperando la hora/los datos; "
                    + "no se da por hecha. Vuelve a pulsar el botón.",
                    true);
            onLog("Histórico forzado: espera agotada conectado");
            refreshButtons();
            refreshBatteryBanner();
            return;
        }
        clearPendingManualHistory();
        ble.disconnect();
        setHistoryStatus("No apareció la estación conocida y no se "
                + "pudo descargar el histórico. Acércate a la estación "
                + "y vuelve a pulsar el botón; reconectará y "
                + "descargará sin otro toque.", true);
        onLog("Histórico forzado: la estación conocida no apareció; "
                + "descarga no realizada");
        refreshButtons();
        refreshBatteryBanner();
    }


    // ---------------- Editor de puntos (v3.3) ----------------
    // Cambiar o borrar UNA muestra guardada, con confirmacion. No
    // hay boton de borrar todo el historico: eso sigue prohibido.

    private String editorSeriesName(int series) {
        if (series == Archive.SERIES_PRESSURE) return "Presión";
        return channelName(series);
    }

    /** En Histórico solo queda el botón que abre la ventana. */
    private void buildEditorEntry(LinearLayout hist) {
        hist.addView(section("Editor de puntos"));
        LinearLayout card = card();
        card.addView(hint("Corregir un punto concreto del archivo "
                + "en su propia ventana."));
        Button open = button("Editar puntos del histórico",
                new View.OnClickListener() {
            public void onClick(View v) { openEditor(); }
        });
        open.setMinHeight(dp(58));
        open.setTextSize(16);
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        openLp.setMargins(0, dp(6), 0, dp(4));
        open.setLayoutParams(openLp);
        card.addView(open);
        hist.addView(card);
    }

    /**
     * Ventana propia del editor (v3.6): capa a pantalla completa
     * sobre la actividad, como el gráfico horizontal. Al no vivir
     * dentro del scroll de Histórico, la barra lateral de la lista
     * de puntos ya no compite ni resbala sobre el fondo. Cerrar o
     * atrás vuelve a Histórico tal cual estaba (pestaña, sensor,
     * parámetro, rango y zoom se conservan porque la actividad no
     * se recrea); si se editaron puntos, la gráfica se refresca.
     */
    private void openEditor() {
        if (editorOpen) return;
        if (queueActive || historyActive || archiveWorkActive) {
            toast("Espera a que termine la descarga/trabajo de "
                    + "archivo para editar; así no resucitan puntos "
                    + "borrados.");
            return;
        }
        editorOpen = true;
        editorEdited = false;
        editorStation = viewerStation;
        editorOverlay = new LinearLayout(this);
        editorOverlay.setOrientation(LinearLayout.VERTICAL);
        editorOverlay.setBackgroundColor(BG);
        editorOverlay.setPadding(dp(16), dp(10), dp(16), 0);
        editorOverlay.setOnApplyWindowInsetsListener(
                new View.OnApplyWindowInsetsListener() {
            public WindowInsets onApplyWindowInsets(View v,
                    WindowInsets insets) {
                v.setPadding(dp(16) + insets.getSystemWindowInsetLeft(),
                        dp(10) + insets.getSystemWindowInsetTop(),
                        dp(16) + insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        // Que ningún toque atraviese a la página de detrás.
        editorOverlay.setClickable(true);
        editorOverlay.setFocusable(true);

        LinearLayout bar = row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Editor de puntos · "
                + stationLabel(editorStation), 20, true);
        title.setTextColor(IconView.CORNFLOWER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        title.setLayoutParams(titleLp);
        bar.addView(title);
        Button close = button("Cerrar", new View.OnClickListener() {
            public void onClick(View v) { closeEditor(); }
        });
        close.setMinHeight(dp(54));
        bar.addView(close);
        editorOverlay.addView(bar);

        // v3.7: sin scroll de página. Cabecera, desplegable de
        // serie y acciones quedan fijos; lo único que se desplaza
        // es la lista de muestras, que se estira o encoge con el
        // alto disponible. Así el editor cabe sin bajar
        // arrastrando todo.
        // v4.6: scroll de pagina en horizontal/fuente grande;
        // la lista conserva su propio scroll dentro.
        ScrollView editorPageScroll = new ScrollView(this);
        LinearLayout editorPage = new LinearLayout(this);
        editorPage.setOrientation(LinearLayout.VERTICAL);
        buildEditorCard(editorPage);
        editorPageScroll.addView(editorPage);
        editorOverlay.addView(editorPageScroll,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        ViewGroup decor = (ViewGroup) getWindow().getDecorView();
        decor.addView(editorOverlay,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        editorOverlay.requestApplyInsets();
        refreshEditor(true);
    }

    private void closeEditor() {
        if (!editorOpen) return;
        editorOpen = false;
        if (editorOverlay != null
                && editorOverlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) editorOverlay.getParent())
                    .removeView(editorOverlay);
        }
        editorOverlay = null;
        if (editorSeriesPopup != null) {
            editorSeriesPopup.dismiss();
            editorSeriesPopup = null;
        }
        // Soltar las vistas de la ventana: refreshEditor no debe
        // repintar nada mientras el editor está cerrado. La serie,
        // el punto elegido y la ventana se conservan para reabrir
        // donde se estaba.
        editorSeriesButton = null;
        editorListBox = null;
        editorListScroll = null;
        editorSelectedRow = null;
        editorPrevButton = null;
        editorNextButton = null;
        editorPositionView = null;
        editorSelectedView = null;
        editorStatusView = null;
        editorDateInput = null;
        editorTempInput = null;
        editorHumInput = null;
        editorHumRow = null;
        editorTempLabel = null;
        editorHumLabel = null;
        if (editorEdited) {
            editorEdited = false;
            refreshViewer();
            refreshLive();
        }
    }

    /**
     * Contenido de la ventana del editor (v3.7, compacto): serie en
     * un desplegable de una sola fila fija arriba, lista de
     * muestras flexible con su barra permanente, y debajo, fijos,
     * Anterior/Siguiente, búsqueda por fecha, punto elegido,
     * campos y Cambiar/Borrar. Sin scroll de página: el editor
     * cabe en la pantalla y solo se desplaza la lista.
     */
    private void buildEditorCard(LinearLayout parent) {
        LinearLayout card = card();
        card.setPadding(dp(14), dp(10), dp(14), dp(8));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        cardLp.setMargins(0, dp(6), 0, dp(10));
        card.setLayoutParams(cardLp);

        // Desplegable de serie: una fila fija, no la rejilla enorme.
        editorSeriesButton = ghostButton("", new View.OnClickListener() {
            public void onClick(View v) { showEditorSeriesDropdown(); }
        });
        editorSeriesButton.setMinHeight(dp(52));
        editorSeriesButton.setTextSize(16);
        editorSeriesButton.setGravity(Gravity.START
                | Gravity.CENTER_VERTICAL);
        editorSeriesButton.setSingleLine(false);
        editorSeriesButton.setEllipsize(null);
        editorSeriesButton.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout.LayoutParams dropLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dropLp.setMargins(0, 0, 0, dp(4));
        editorSeriesButton.setLayoutParams(dropLp);
        card.addView(editorSeriesButton);

        // Posición en la lista, en una línea sobre las muestras.
        editorPositionView = text("", 14, true);
        editorPositionView.setTextColor(IconView.CORNFLOWER);
        editorPositionView.setGravity(Gravity.CENTER);
        // Posición y fecha enteras: envuelve si no cabe.
        editorPositionView.setPadding(dp(2), dp(2), dp(2), dp(2));
        card.addView(editorPositionView);

        editorListBox = new LinearLayout(this);
        editorListBox.setOrientation(LinearLayout.VERTICAL);
        // Hueco a la derecha para que la barra no tape el texto.
        editorListBox.setPadding(0, 0, dp(14), 0);
        editorListScroll = new ScrollView(this);
        editorListScroll.setBackground(rounded(CARD2,
                Color.argb(70, 100, 149, 237), 12));
        // Barra permanente en azul aciano, visible y agarrable: se
        // ve que hay más puntos y en qué parte de la lista se está.
        makeScrollBarVisible(editorListScroll, true, 10);
        editorListScroll.addView(editorListBox);
        // La lista se queda con todo el alto que sobre: en
        // vertical se ven muchas filas completas y en horizontal
        // se encoge, sin empujar las acciones fuera de pantalla.
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lsLp.setMargins(0, dp(2), 0, dp(4));
        editorListScroll.setLayoutParams(lsLp);
        card.addView(editorListScroll);

        // Navegación punto a punto (v3.5), en una sola línea.
        LinearLayout navRow = row();
        editorPrevButton = ghostButton("◀ Anterior",
                new View.OnClickListener() {
            public void onClick(View v) { editorMove(-1); }
        });
        editorNextButton = ghostButton("Siguiente ▶",
                new View.OnClickListener() {
            public void onClick(View v) { editorMove(1); }
        });
        editorPrevButton.setContentDescription("Anterior, más antiguo");
        editorNextButton.setContentDescription(
                "Siguiente, más reciente");
        for (Button nav : new Button[]{editorPrevButton,
                editorNextButton}) {
            nav.setMinHeight(dp(48));
            nav.setTextSize(15);
            nav.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams navLp =
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            navLp.setMargins(dp(4), dp(2), dp(4), dp(2));
            nav.setLayoutParams(navLp);
            navRow.addView(nav);
        }
        card.addView(navRow);

        LinearLayout dateRow = row();
        dateRow.setGravity(Gravity.CENTER_VERTICAL);
        editorDateInput = new EditText(this);
        editorDateInput.setHint("01/01/2026 18:00");
        editorDateInput.setSingleLine(true);
        editorDateInput.setTextColor(INK);
        editorDateInput.setHintTextColor(FAINT);
        LinearLayout.LayoutParams diLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        diLp.setMargins(dp(4), dp(2), dp(4), dp(2));
        editorDateInput.setLayoutParams(diLp);
        dateRow.addView(editorDateInput);
        Button find = ghostButton("Buscar esa hora",
                new View.OnClickListener() {
            public void onClick(View v) { editorFindByDate(); }
        });
        find.setMinHeight(dp(48));
        dateRow.addView(find);
        card.addView(dateRow);

        editorSelectedView = text("", 15, true);
        editorSelectedView.setPadding(dp(2), dp(4), dp(2), dp(2));
        card.addView(editorSelectedView);

        // Temperatura y humedad lado a lado, en una sola fila.
        LinearLayout inputRow = row();
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout tempGroup = row();
        tempGroup.setGravity(Gravity.CENTER_VERTICAL);
        editorTempLabel = text("Temp. °C:", 14, true);
        editorTempLabel.setTextColor(MUTED);
        tempGroup.addView(editorTempLabel);
        editorTempInput = editorInput("8,1");
        tempGroup.addView(editorTempInput);
        LinearLayout.LayoutParams tgLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tempGroup.setLayoutParams(tgLp);
        inputRow.addView(tempGroup);

        editorHumRow = row();
        editorHumRow.setGravity(Gravity.CENTER_VERTICAL);
        editorHumLabel = text("Hum. %:", 14, true);
        editorHumLabel.setTextColor(MUTED);
        editorHumRow.addView(editorHumLabel);
        editorHumInput = editorInput("70");
        editorHumRow.addView(editorHumInput);
        LinearLayout.LayoutParams hgLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        editorHumRow.setLayoutParams(hgLp);
        inputRow.addView(editorHumRow);
        card.addView(inputRow);

        LinearLayout actionRow = row();
        Button change = button("Cambiar valor", new View.OnClickListener() {
            public void onClick(View v) { editorAskChange(); }
        });
        change.setMinHeight(dp(52));
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        chLp.setMargins(dp(4), dp(4), dp(4), dp(2));
        change.setLayoutParams(chLp);
        actionRow.addView(change);
        Button delete = ghostButton("Borrar este punto",
                new View.OnClickListener() {
            public void onClick(View v) { editorAskDelete(); }
        });
        delete.setMinHeight(dp(52));
        delete.setTextColor(Color.rgb(255, 140, 140));
        LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        delLp.setMargins(dp(4), dp(4), dp(4), dp(2));
        delete.setLayoutParams(delLp);
        actionRow.addView(delete);
        card.addView(actionRow);

        editorStatusView = text("", 14, true);
        // Sin límite de líneas: el mensaje entero, sin cortar; la
        // lista flexible se encoge si hace falta.
        editorStatusView.setPadding(dp(2), dp(2), dp(2), dp(2));
        card.addView(editorStatusView);
        parent.addView(card);
    }

    /** ¿Esa serie tiene sensor, nombre o datos en esta estación? */
    private boolean editorSeriesHasSensor(int series) {
        if (series == 0 || series == Archive.SERIES_PRESSURE) return true;
        if (sensorNames.containsKey(series)) return true;
        if (state.sensorRegistered(series)) return true;
        if (series < state.slots.length
                && state.slots[series].hasData()) return true;
        return archive != null
                && archive.view(editorStation, series).n > 0;
    }

    /**
     * Desplegable de serie (v3.7): flota bajo la fila fija sin
     * empujar el resto del editor, con su propia barra. Primero
     * las series con sensor y la presión; los canales sin sensor,
     * agrupados al final y atenuados. Al elegir se cierra.
     */
    private void showEditorSeriesDropdown() {
        if (editorSeriesButton == null) return;
        if (editorSeriesPopup != null
                && editorSeriesPopup.isShowing()) {
            editorSeriesPopup.dismiss();
            return;
        }
        boolean[] has = new boolean[12];
        for (int ch = 0; ch <= 11; ch++) {
            has[ch] = editorSeriesHasSensor(ch);
        }
        // v3.16: canales sin datos fuera; la serie elegida se queda
        // visible aunque no tenga datos, para no dejarla atrapada.
        if (editorSeries >= 1 && editorSeries <= 11) {
            has[editorSeries] = true;
        }
        int[] order = HistoryUi.editorSeriesOrder(has);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(6), dp(6), dp(18), dp(6));
        int rowCount = 0;
        for (int i = 0; i < order.length; i++) {
            final int series = order[i];
            boolean hasSensor = editorSeriesHasSensor(series);
            boolean selected = series == editorSeries;
            Button item = ghostButton(
                    HistoryUi.editorSeriesLabel(sensorNames.get(series),
                            series, hasSensor, selected),
                    new View.OnClickListener() {
                public void onClick(View v) {
                    if (editorSeriesPopup != null) {
                        editorSeriesPopup.dismiss();
                    }
                    if (series != editorSeries) {
                        editorSeries = series;
                        editorSelectedTMin = Long.MIN_VALUE;
                        editorWindowFrom = -1;
                    }
                    refreshEditor(true);
                }
            });
            item.setMinHeight(dp(48));
            item.setTextSize(15);
            item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            item.setPadding(dp(14), dp(6), dp(10), dp(6));
            // Nombre largo: que envuelva, no que se corte.
            item.setSingleLine(false);
            item.setEllipsize(null);
            styleChip(item, selected, 0);
            if (!hasSensor && !selected) item.setAlpha(0.55f);
            LinearLayout.LayoutParams itemLp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            itemLp.setMargins(dp(2), dp(3), dp(2), dp(3));
            item.setLayoutParams(itemLp);
            box.addView(item);
            rowCount++;
        }
        ScrollView scroll = new ScrollView(this);
        makeScrollBarVisible(scroll, true, 8);
        scroll.addView(box);

        int heightDp = Math.round(
                getResources().getDisplayMetrics().heightPixels
                        / getResources().getDisplayMetrics().density);
        int visibleRows = Math.min(rowCount,
                HistoryUi.editorDropdownRows(heightDp));
        int width = editorSeriesButton.getWidth();
        if (width <= 0) width = dp(320);
        editorSeriesPopup = new PopupWindow(scroll, width,
                dp(visibleRows * 54 + 12), true);
        editorSeriesPopup.setBackgroundDrawable(
                rounded(CARD2, Color.argb(120, 100, 149, 237), 14));
        editorSeriesPopup.setElevation(dp(10));
        editorSeriesPopup.setOutsideTouchable(true);
        editorSeriesPopup.showAsDropDown(editorSeriesButton, 0, dp(4));
    }

    private EditText editorInput(String hintText) {
        EditText e = new EditText(this);
        e.setHint(hintText);
        e.setSingleLine(true);
        e.setTextColor(INK);
        e.setHintTextColor(FAINT);
        e.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(6), dp(2), dp(4), dp(2));
        e.setLayoutParams(lp);
        return e;
    }

    private String editorValueText(int series, int a, int b) {
        if (series == Archive.SERIES_PRESSURE) {
            return a == Archive.NO_PRESSURE ? "sin dato"
                    : HistoryUi.fmt1(a / 10.0) + " hPa";
        }
        String t = a == Archive.NO_TEMP ? "sin dato"
                : HistoryUi.fmt1(a / 10.0) + " °C";
        String h = b == Archive.NO_HUM ? "sin dato" : b + " % HR";
        return t + " · " + h;
    }

    private String editorWhen(long tMin) {
        return new SimpleDateFormat("dd/MM/yyyy HH:mm",
                new Locale("es", "ES")).format(new Date(tMin * 60000L));
    }

    private String editorWhenShort(long tMin) {
        return new SimpleDateFormat("dd/MM HH:mm",
                new Locale("es", "ES")).format(new Date(tMin * 60000L));
    }

    /** Indice de la muestra seleccionada en la serie, o -1. */
    private int editorSelectedIndex(Archive.Series s) {
        for (int i = 0; i < s.n; i++) {
            if (s.tMin[i] == editorSelectedTMin) return i;
        }
        return -1;
    }

    /**
     * Anterior/Siguiente (v3.5): mueve el punto elegido de uno en
     * uno entre las muestras guardadas. Anterior = más antiguo,
     * Siguiente = más reciente. Si se sale de la ventana de 48 que
     * enseña la lista, la ventana se desplaza con él, así se puede
     * recorrer toda la serie sin quedarse en las últimas 48.
     */
    private void editorMove(int delta) {
        if (archive == null) return;
        Archive.Series s = archive.view(editorStation, editorSeries);
        int idx = editorSelectedIndex(s);
        int next = HistoryUi.editorNeighborIndex(idx, s.n, delta);
        if (next < 0 || next == idx) return;
        editorSelectedTMin = s.tMin[next];
        refreshEditor(true);
    }

    /** Deja la fila elegida entera y visible, centrada en la lista. */
    private void scrollEditorToSelected() {
        if (editorListScroll == null || editorSelectedRow == null) return;
        final Button rowBtn = editorSelectedRow;
        editorListScroll.post(new Runnable() {
            public void run() {
                int viewport = editorListScroll.getHeight();
                if (viewport <= 0 || rowBtn.getParent() == null) return;
                int target = rowBtn.getTop()
                        - (viewport - rowBtn.getHeight()) / 2;
                int max = Math.max(0,
                        editorListBox.getHeight() - viewport);
                if (target < 0) target = 0;
                if (target > max) target = max;
                editorListScroll.smoothScrollTo(0, target);
            }
        });
    }

    /**
     * Repinta el desplegable de serie, la ventana de 48 muestras
     * de la lista (con barra
     * permanente y navegación Anterior/Siguiente, v3.5) y punto
     * elegido. fillInputs=true rellena los campos con el valor
     * actual (al cambiar de serie o de punto); false conserva lo
     * escrito.
     */
    private void refreshEditor(boolean fillInputs) {
        if (!editorOpen || editorListBox == null || archive == null) {
            return;
        }
        if (editorSeriesButton != null) {
            editorSeriesButton.setText(HistoryUi.editorDropdownLabel(
                    sensorNames.get(editorSeries), editorSeries,
                    editorSeriesHasSensor(editorSeries)));
            styleChip(editorSeriesButton, true, 0);
        }
        Archive.Series s = archive.view(editorStation, editorSeries);
        if (editorSelectedIndex(s) < 0) {
            editorSelectedTMin = s.n > 0 ? s.tMin[s.n - 1]
                    : Long.MIN_VALUE;
            fillInputs = true;
        }
        int selIdx = editorSelectedIndex(s);
        editorWindowFrom = HistoryUi.editorWindowFrom(editorWindowFrom,
                s.n, selIdx, HistoryUi.EDITOR_WINDOW);
        int from = editorWindowFrom;
        int count = HistoryUi.editorWindowCount(s.n, from,
                HistoryUi.EDITOR_WINDOW);
        editorListBox.removeAllViews();
        editorSelectedRow = null;
        if (s.n == 0) {
            TextView empty = text("Sin muestras guardadas en "
                    + editorSeriesName(editorSeries) + ".", 14, false);
            empty.setTextColor(MUTED);
            empty.setPadding(dp(12), dp(12), dp(12), dp(12));
            editorListBox.addView(empty);
        }
        for (int i = from + count - 1; i >= from; i--) {
            final long tMin = s.tMin[i];
            boolean selected = tMin == editorSelectedTMin;
            Button rowBtn = ghostButton(
                    (selected ? "✓ " : "") + editorWhenShort(tMin)
                            + "  ·  " + editorValueText(editorSeries,
                                    s.a[i], s.b[i]),
                    new View.OnClickListener() {
                public void onClick(View v) {
                    editorSelectedTMin = tMin;
                    refreshEditor(true);
                }
            });
            rowBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            // Fecha y valor enteros: si no caben en una línea,
            // envuelve sin partir palabras ni cortar el final.
            rowBtn.setMinHeight(dp(44));
            rowBtn.setTextSize(15);
            rowBtn.setSingleLine(false);
            rowBtn.setEllipsize(null);
            rowBtn.setPadding(dp(14), dp(4), dp(10), dp(4));
            styleChip(rowBtn, selected, 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(6), dp(2), dp(6), dp(2));
            rowBtn.setLayoutParams(lp);
            if (selected) editorSelectedRow = rowBtn;
            editorListBox.addView(rowBtn);
        }
        int idx = selIdx;
        // Posición en la lista y Anterior/Siguiente según extremos.
        if (editorPositionView != null) {
            editorPositionView.setText(idx < 0
                    ? "Sin puntos en esta serie."
                    : HistoryUi.editorPositionText(
                            HistoryUi.editorListPosition(from, count, idx),
                            count, editorWhen(s.tMin[idx])));
        }
        if (editorPrevButton != null) {
            boolean canOlder = HistoryUi.editorHasOlder(idx, s.n);
            editorPrevButton.setEnabled(canOlder);
            editorPrevButton.setAlpha(canOlder ? 1f : 0.35f);
        }
        if (editorNextButton != null) {
            boolean canNewer = HistoryUi.editorHasNewer(idx, s.n);
            editorNextButton.setEnabled(canNewer);
            editorNextButton.setAlpha(canNewer ? 1f : 0.35f);
        }
        scrollEditorToSelected();
        boolean pressure = editorSeries == Archive.SERIES_PRESSURE;
        editorTempLabel.setText(pressure ? "Presión hPa:"
                : "Temp. °C:");
        editorHumRow.setVisibility(pressure ? View.GONE : View.VISIBLE);
        if (idx < 0) {
            editorSelectedView.setText("Ningún punto elegido.");
            if (fillInputs) {
                editorTempInput.setText("");
                editorHumInput.setText("");
                editorDateInput.setText("");
            }
            return;
        }
        editorSelectedView.setText("Estación: "
                + stationLabel(editorStation)
                + "\nPunto elegido: "
                + editorSeriesName(editorSeries) + " · "
                + editorWhen(s.tMin[idx]) + "\nValor actual: "
                + editorValueText(editorSeries, s.a[idx], s.b[idx])
                + "\nVacío = hueco (se conserva al corregir el otro)");
        if (fillInputs) {
            editorDateInput.setText(editorWhen(s.tMin[idx]));
            if (pressure) {
                editorTempInput.setText(s.a[idx] == Archive.NO_PRESSURE
                        ? "" : HistoryUi.fmt1(s.a[idx] / 10.0));
            } else {
                editorTempInput.setText(s.a[idx] == Archive.NO_TEMP
                        ? "" : HistoryUi.fmt1(s.a[idx] / 10.0));
                editorHumInput.setText(s.b[idx] == Archive.NO_HUM
                        ? "" : String.valueOf(s.b[idx]));
            }
        }
    }

    private void setEditorStatus(String msg, boolean error) {
        if (editorStatusView == null) return;
        editorStatusView.setText(msg);
        editorStatusView.setTextColor(error
                ? Color.rgb(255, 183, 77) : Color.rgb(105, 220, 160));
        // v4.8: el verde del editor también caduca (30 min).
        handler.removeCallbacks(hideEditorGreen);
        if (!error && msg != null && msg.length() > 0) {
            editorGreen.show(msg, System.currentTimeMillis(),
                    APP_SESSION);
            handler.postDelayed(hideEditorGreen,
                    editorGreen.remainingMs(
                            System.currentTimeMillis(), APP_SESSION));
        } else {
            editorGreen.clear();
        }
    }

    private void editorFindByDate() {
        String text = editorDateInput.getText().toString().trim();
        long tMin = parseEditorDate(text);
        if (tMin == Long.MIN_VALUE) {
            setEditorStatus("Fecha no entendida. Escríbela como "
                    + "01/01/2026 18:00.", true);
            return;
        }
        Archive.Series s = archive.view(editorStation, editorSeries);
        for (int i = 0; i < s.n; i++) {
            if (s.tMin[i] == tMin) {
                editorSelectedTMin = tMin;
                refreshEditor(true);
                setEditorStatus("Punto encontrado: "
                        + editorSeriesName(editorSeries) + " "
                        + editorWhen(tMin) + ".", false);
                return;
            }
        }
        setEditorStatus("No hay muestra guardada de "
                + editorSeriesName(editorSeries) + " el "
                + editorWhen(tMin) + ". Elige una de la lista.", true);
    }

    /** Fecha local escrita -> minuto epoch, o Long.MIN_VALUE. */
    private long parseEditorDate(String text) {
        String[] patterns = {"dd/MM/yyyy HH:mm", "dd/MM/yy HH:mm",
                "dd/MM HH:mm"};
        for (String pattern : patterns) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(pattern,
                        new Locale("es", "ES"));
                f.setLenient(false);
                java.util.Calendar cal = java.util.Calendar.getInstance();
                if (pattern.equals("dd/MM HH:mm")) {
                    // Sin ano: el actual, que pone el parser a 1970.
                    Date d = f.parse(text);
                    cal.setTime(d);
                    cal.set(java.util.Calendar.YEAR,
                            java.util.Calendar.getInstance()
                                    .get(java.util.Calendar.YEAR));
                    return cal.getTimeInMillis() / 60000L;
                }
                return f.parse(text).getTime() / 60000L;
            } catch (Exception ignored) {
            }
        }
        return Long.MIN_VALUE;
    }

    private void editorAskChange() {
        Archive.Series s = archive.view(editorStation, editorSeries);
        int idx = editorSelectedIndex(s);
        if (idx < 0) {
            setEditorStatus("Primero elige un punto de la lista.", true);
            return;
        }
        if (queueActive || historyActive || archiveWorkActive) {
            setEditorStatus("Descarga/trabajo de archivo en curso: "
                    + "no se edita ahora.", true);
            return;
        }
        boolean pressure = editorSeries == Archive.SERIES_PRESSURE;
        String t1 = editorTempInput.getText().toString().trim();
        double v1 = HistoryUi.parseDecimal(t1);
        final int newA;
        final int newB;
        if (pressure) {
            if (t1.length() == 0) {
                newA = Archive.NO_PRESSURE;
            } else if (!HistoryUi.validPressure(v1)) {
                setEditorStatus("Presión no válida: escribe un valor "
                        + "entre 800 y 1100 hPa (p. ej. 1000,0), o "
                        + "vacío para hueco.", true);
                return;
            } else {
                newA = (int) Math.round(v1 * 10);
            }
            newB = s.b[idx];
        } else {
            String t2 = editorHumInput.getText().toString().trim();
            double v2 = HistoryUi.parseDecimal(t2);
            if (t1.length() > 0 && !HistoryUi.validTemp(v1)) {
                setEditorStatus("Temperatura no válida: escribe un valor "
                        + "entre -40 y 60 °C (p. ej. 8,1), o vacío "
                        + "para conservar el hueco.", true);
                return;
            }
            if (t2.length() > 0 && !HistoryUi.validHum(v2)) {
                setEditorStatus("Humedad no válida: escribe un valor "
                        + "entre 0 y 100 %, o vacío para conservar "
                        + "el hueco.", true);
                return;
            }
            newA = t1.length() == 0 ? Archive.NO_TEMP
                    : (int) Math.round(v1 * 10);
            newB = t2.length() == 0 ? Archive.NO_HUM
                    : (int) Math.round(v2);
        }
        if (newA == s.a[idx] && newB == s.b[idx]) {
            setEditorStatus("Ese ya es el valor guardado; no hay nada "
                    + "que cambiar.", true);
            return;
        }
        final long tMin = s.tMin[idx];
        final String editStation = editorStation;
        final int editSeries = editorSeries;
        final String name = editorSeriesName(editorSeries);
        final String before = editorValueText(editorSeries,
                s.a[idx], s.b[idx]);
        final String after = editorValueText(editorSeries, newA, newB);
        new AlertDialog.Builder(this)
                .setTitle("Cambiar este punto")
                .setMessage("¿Cambiar " + name + " de la estación "
                        + stationLabel(editStation) + " "
                        + editorWhen(tMin)
                        + " de " + before + " a " + after + "?")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Cambiar",
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        Archive.EditResult r = archive.editPoint(
                                editStation, editSeries, tMin,
                                newA, newB);
                        if (r.found && r.written) {
                            editorEdited = true;
                            onLog("Editor: " + name + " "
                                    + editorWhen(tMin) + " cambiado de "
                                    + before + " a " + after);
                            setEditorStatus("✓ " + name + " "
                                    + editorWhen(tMin) + ": " + before
                                    + " → " + after + ".", false);
                        } else {
                            setEditorStatus("No se pudo guardar el cambio"
                                    + (archive.lastWriteError() != null
                                        ? ": " + archive.lastWriteError()
                                        : "."), true);
                            onLog("Editor: cambio no guardado en " + name
                                    + " " + editorWhen(tMin));
                        }
                        refreshViewer();
                        refreshLive();
                        refreshEditor(true);
                    }
                })
                .show();
    }

    private void editorAskDelete() {
        if (queueActive || historyActive || archiveWorkActive) {
            setEditorStatus("Descarga/trabajo de archivo en curso: "
                    + "no se borra ahora.", true);
            return;
        }
        Archive.Series s = archive.view(editorStation, editorSeries);
        int idx = editorSelectedIndex(s);
        if (idx < 0) {
            setEditorStatus("Primero elige un punto de la lista.", true);
            return;
        }
        final long tMin = s.tMin[idx];
        // Tras borrar, queda elegido el vecino para seguir limpiando
        // en el mismo sitio en vez de saltar al punto más reciente.
        final long neighborTMin = idx > 0 ? s.tMin[idx - 1]
                : (idx + 1 < s.n ? s.tMin[idx + 1] : Long.MIN_VALUE);
        final String editStation = editorStation;
        final int editSeries = editorSeries;
        final String name = editorSeriesName(editorSeries);
        final String before = editorValueText(editorSeries,
                s.a[idx], s.b[idx]);
        new AlertDialog.Builder(this)
                .setTitle("Borrar este punto")
                .setMessage("¿Borrar el punto de " + name
                        + " de la estación "
                        + stationLabel(editStation) + " del "
                        + editorWhen(tMin) + " (" + before + ")? Quedará "
                        + "un hueco en la gráfica.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Borrar",
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        Archive.EditResult r = archive.deletePoint(
                                editStation, editSeries, tMin);
                        if (r.found && r.written) {
                            editorEdited = true;
                            onLog("Editor: borrado el punto de " + name
                                    + " " + editorWhen(tMin) + " ("
                                    + before + ")");
                            setEditorStatus("✓ Punto borrado: " + name
                                    + " " + editorWhen(tMin) + " ("
                                    + before + "). Queda hueco.", false);
                            editorSelectedTMin = neighborTMin;
                        } else {
                            setEditorStatus("No se pudo borrar el punto"
                                    + (archive.lastWriteError() != null
                                        ? ": " + archive.lastWriteError()
                                        : "."), true);
                            onLog("Editor: borrado no guardado en " + name
                                    + " " + editorWhen(tMin));
                        }
                        refreshViewer();
                        refreshLive();
                        refreshEditor(true);
                    }
                })
                .show();
    }

    private void refreshButtons() {
        if (scanButton != null) {
            scanButton.setText(ble.isScanning() ? "Detener" : "Buscar");
        }
    }

    // ---------------- Ahorro de bateria (v2.7) ----------------

    private void setBatteryMode(int mode) {
        batteryMode = mode;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt("modo_bateria", mode).commit();
        ble.setMaxReconnectAttempts(mode == MODE_ALWAYS ? -1 : 2);
        handler.removeCallbacks(autoDisconnect);
        if (mode == MODE_OPEN) {
            // v3.19: al volver a este modo, 30 s y desconecta.
            if (ble.isConnected() && !keepThisSession) {
                scheduleAutoDisconnect(
                        AutoDisconnectPolicy.AFTER_DOWNLOAD_MS,
                        "cambio a modo solo al abrir");
            }
        } else if (!ble.isConnected() && !ble.isWantConnected()
                && permissionsReady) {
            // Mientras abierta / mantener: conectar ya
            userDisconnected = false;
            reconnectStation();
        }
        onLog("Modo de bateria: " + (mode == MODE_OPEN
                ? "solo al abrir la app"
                : mode == MODE_FOREGROUND ? "mientras la app esta abierta"
                : "mantener conectado"));
        refreshModeButtons();
        refreshBatteryBanner();
    }

    private void refreshModeButtons() {
        for (int i = 0; i < modeButtons.size(); i++) {
            boolean on = i == batteryMode;
            Button b = modeButtons.get(i);
            b.setBackground(rounded(on ? Color.rgb(27, 42, 78) : CARD2,
                    on ? IconView.CORNFLOWER
                       : Color.argb(110, 100, 149, 237), 14));
            b.setTextColor(on ? INK : MUTED);
            b.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    /**
     * Reconectar con la estacion conocida: sin escanear si se puede.
     * true si ya estaba conectado/reconectando o se ha lanzado la
     * reconexion a la conocida; false si no hay ninguna conocida.
     */
    private boolean reconnectStation() {
        if (ble.isConnected() || ble.isWantConnected()) return true;
        if (ble.reconnectKnown()) {
            refreshButtons();
            refreshBatteryBanner();
            return true;
        }
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String salt = prefString(p, KEY_SALT, null, 128);
        String hash = prefString(p, KEY_ADDR_HASH, null, 128);
        // B5: sal vacia/corta o huella invalida = sin conocida.
        boolean known = HistoryUi.validSalt(salt)
                && HistoryUi.validHash(hash);
        if (known) {
            ble.reconnectByHash(salt, hash,
                    prefString(p, KEY_NAME, null, 64));
        } else {
            setDevicesVisible(true);
            startScanFlow();
        }
        refreshButtons();
        refreshBatteryBanner();
        return known;
    }

    private boolean hasKnownStation() {
        if (ble.hasKnownStation()) return true;
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        return HistoryUi.validSalt(
                        prefString(p, KEY_SALT, null, 128))
                && HistoryUi.validHash(
                        prefString(p, KEY_ADDR_HASH, null, 128));
    }

    private void onBatteryBannerButton() {
        if (!ble.isConnected()) {
            userDisconnected = false;
            keepThisSession = false;
            reconnectButtonOrigin = true; // v3.19: 60 s sin tocar
            reconnectStation();
        } else if (batteryMode == MODE_OPEN && !keepThisSession) {
            keepThisSession = true;
            handler.removeCallbacks(autoDisconnect);
            onLog("Se mantiene la conexion esta vez");
            refreshBatteryBanner();
        }
    }

    /**
     * v3.18: abajo una sola línea corta. Nada de párrafos
     * duplicados; el detalle vive en Histórico y Ajustes.
     */
    private void refreshBatteryBanner() {
        refreshModeButtons();
        if (batteryBannerText == null) return;
        String msg;
        boolean showButton = true;
        String buttonText = "Reconectar ahora";
        String today = new SimpleDateFormat("dd/MM",
                new Locale("es", "ES")).format(new Date());
        String shortDownload = HistoryUi.shortLastDownloadText(
                lastDownloadSummary, today);
        if (queueActive || historyActive) {
            msg = "Descargando histórico · "
                    + channelName(historyChannel)
                    + (queueTotal > 1
                        ? " (" + queueIndex + " de " + queueTotal + ")"
                        : "") + "…";
            showButton = false;
        } else if (pendingManualHistory) {
            msg = ble.isConnected()
                    ? "Descarga forzada en espera…"
                    : "Reconectando para descargar…";
            showButton = false;
        } else if (ble.isConnected()) {
            msg = AutoDisconnectPolicy.statusLine(true, shortDownload);
            if (batteryMode == MODE_OPEN && !keepThisSession) {
                buttonText = "Mantener conectado esta vez";
            } else {
                showButton = false;
            }
        } else if (ble.isWantConnected() || ble.isScanning()) {
            msg = "Desconectado · buscando la estación…";
            showButton = false;
        } else if (shortDownload != null) {
            // v3.19: estado explícito, sin inferirlo del botón.
            msg = AutoDisconnectPolicy.statusLine(false, shortDownload);
        } else if (lastConnectionAt > 0) {
            msg = "Desconectado · última conexión "
                    + new SimpleDateFormat("HH:mm",
                            new Locale("es", "ES"))
                            .format(new Date(lastConnectionAt));
        } else {
            msg = "Desconectado · sin conectar todavía";
        }
        batteryBannerText.setText(msg);
        batteryBannerButton.setText(buttonText);
        batteryBannerButton.setVisibility(showButton ? View.VISIBLE : View.GONE);
    }

    // ---------------- Hora de la estación (v3.1) ----------------

    /**
     * Al conectar se anota en diagnóstico la hora de la estación
     * (indicación SETTINGS) frente a la del móvil. Un desfase mayor
     * de 2 horas delata un cambio de pilas, pero desde la v3.1 no
     * bloquea la importación de histórico: manda el archivo muestra
     * a muestra en la fusión. Si no llega indicación en 6 s, se
     * anota y no pasa nada.
     */
    private String todayLocal() {
        return DailyHistoryPolicy.localDate(
                System.currentTimeMillis(),
                java.util.TimeZone.getDefault());
    }

    private boolean dailySyncDue() {
        String last = prefString(
                getSharedPreferences(PREFS, MODE_PRIVATE),
                KEY_LAST_DAILY_SYNC, null, 32);
        return HistoryGuard.dailySyncDue(last, todayLocal());
    }

    private void markDailySynced() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_LAST_DAILY_SYNC, todayLocal()).commit();
    }

    /** Corte v3.4: no importar historico anterior a la hora
     *  siguiente a detectar el reloj perdido. Persistente y solo
     *  crece: en conexiones posteriores el anillo de la estacion
     *  sigue conteniendo posiciones de antes del ajuste durante
     *  7 dias, y tampoco deben rellenar huecos entonces. */
    private boolean recordHistoryCutoff() {
        long cutoff = HistoryGuard.historyCutoffMinute(
                System.currentTimeMillis());
        long prev = historyCutoffMinute();
        if (cutoff > prev) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putLong(KEY_HISTORY_CUTOFF, cutoff).commit();
            onLog("Cambio de pilas: no se importará histórico de "
                    + "antes de las "
                    + new SimpleDateFormat("dd/MM HH:mm",
                            new Locale("es", "ES")).format(
                            new Date(cutoff * 60000L))
                    + " (se grabó con el reloj perdido); lo posterior "
                    + "al ajuste entra con normalidad");
            // B5: lo ya fusionado en esta conexion antes del
            // corte se revalida y se retira si era de esta
            // descarga (SETTINGS tardia tras fusionar Interior).
            revalidateMergedBeforeCutoff(cutoff);
            return true;
        }
        return false;
    }

    /** Retira muestras de esta conexion anteriores al corte. */
    private void revalidateMergedBeforeCutoff(long cutoff) {
        int removed = 0;
        String station = archive.currentStation();
        for (long[] m : mergedThisConnection) {
            int series = (int) m[0];
            long tMin = m[1];
            if (tMin >= cutoff) continue;
            Archive.Series cur = archive.view(station, series);
            int at = java.util.Arrays.binarySearch(cur.tMin, 0,
                    cur.n, tMin);
            if (at < 0) continue;
            // Solo si el valor guardado es el que fusionamos: un
            // valor anterior distinto (conflicto) no se toca.
            if (cur.a[at] == (int) m[2] && cur.b[at] == (int) m[3]) {
                Archive.EditResult r = archive.deletePoint(
                        station, series, tMin);
                if (r.found && r.written) removed++;
            }
        }
        if (removed > 0) {
            onLog("Reloj perdido detectado tarde: retiradas "
                    + removed + " muestras de esta descarga "
                    + "anteriores al corte de seguridad");
            refreshViewer();
            refreshLive();
        }
    }

    private long historyCutoffMinute() {
        long cutoff = prefLong(
                getSharedPreferences(PREFS, MODE_PRIVATE),
                KEY_HISTORY_CUTOFF, 0);
        long nowMin = System.currentTimeMillis() / 60000L;
        // Corte absurdo (futuro lejano) bloquearia todo el
        // historico para siempre: se ignora.
        return cutoff < 0 || cutoff > nowMin + 1440 ? 0 : cutoff;
    }

    private void beginClockLog() {
        clockLogged = false;
        clockTimeoutLogged = false;
        dailyAttemptedThisConnection = false;
        // v3.4: esperar SIEMPRE a conocer la hora de la estación
        // antes de descargar el histórico, no solo en la primera
        // conexión del día. Antes la descarga automática arrancaba
        // a los 4 s y, si la indicación SETTINGS llegaba después,
        // el histórico se descargaba con el reloj perdido y la
        // hora se ajustaba al terminar. Si no llega trama en 6 s,
        // se sigue como hasta ahora (ajuste diario si toca).
        deferHistoryForClock = true;
        if (ble.lastSettingsFrame() != null) {
            logStationClock();
            return;
        }
        handler.removeCallbacks(clockLogTimeout);
        handler.postDelayed(clockLogTimeout, 6000);
    }

    private void logStationClock() {
        if (clockLogged) return;
        if (pendingForeignAddr != null) {
            // M2: nada con identidad pendiente: ni corte
            // persistente ni ajuste de hora a la ajena. Al
            // aceptarla se vuelve a comprobar.
            return;
        }
        byte[] frame = ble.lastSettingsFrame();
        long now = System.currentTimeMillis();
        if (frame == null) {
            // Sin trama aún no se puede detectar nada; si la indicación
            // llega tarde, onFrame volverá a llamar aquí.
            if (!clockTimeoutLogged) {
                clockTimeoutLogged = true;
                clockDiagnosticText = "reloj de la estación: sin "
                        + "indicación SETTINGS en 6 s (móvil "
                        + new SimpleDateFormat("dd/MM/yyyy HH:mm:ss",
                                new Locale("es", "ES")).format(new Date(now))
                        + ")";
                onLog("Hora de la estación: no llegó indicación SETTINGS "
                        + "en 6 s; si llega después se comprobará entonces");
                if (dailySyncDue() && !dailyAttemptedThisConnection
                        && ble.isConnected()) {
                    startBatteryFix("ajuste diario de hora", true);
                } else {
                    deferHistoryForClock = false;
                    handler.removeCallbacks(autoSyncStart);
                    handler.postDelayed(autoSyncStart, 500);
                }
            }
            return;
        }
        clockLogged = true;
        handler.removeCallbacks(clockLogTimeout);
        java.util.TimeZone zone = java.util.TimeZone.getDefault();
        long stationMs = HistoryGuard.settingsTimeMillis(frame, zone);
        String phoneText = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss",
                new Locale("es", "ES")).format(new Date(now));
        if (stationMs == Long.MIN_VALUE) {
            clockDiagnosticText = "reloj de la estación: fecha/hora "
                    + "absurda en SETTINGS " + Protocol.hexSettingsMasked(frame)
                    + " (móvil " + phoneText + ")";
            onLog("Hora de la estación: fecha/hora absurda en la trama "
                    + "SETTINGS " + Protocol.hexSettingsMasked(frame) + " (móvil: "
                    + phoneText + "); probablemente cambio de pilas");
            startBatteryFix("fecha/hora absurda en la estación", false);
        } else {
            String stationText = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss",
                    new Locale("es", "ES")).format(new Date(stationMs));
            long offsetMin = Math.abs(stationMs - now) / 60000;
            String lastDaily = prefString(
                    getSharedPreferences(PREFS, MODE_PRIVATE),
                    KEY_LAST_DAILY_SYNC, null, 32);
            int decision = HistoryGuard.syncDecision(frame, now, zone,
                    lastDaily, todayLocal());
            clockDiagnosticText = "reloj de la estación: "
                    + stationText + " · móvil: " + phoneText
                    + " · desfase: " + offsetMin + " min";
            onLog("Hora de la estación: " + stationText + " · móvil: "
                    + phoneText + " · desfase: " + offsetMin + " min"
                    + (decision == HistoryGuard.SYNC_BATTERY
                        ? " (más de 2 horas: cambio de pilas)" : ""));
            if (decision == HistoryGuard.SYNC_BATTERY) {
                startBatteryFix("desfase de " + offsetMin + " min", false);
            } else if (decision == HistoryGuard.SYNC_DAILY
                    && !dailyAttemptedThisConnection) {
                startBatteryFix("ajuste diario de hora", true);
            } else {
                deferHistoryForClock = false;
                handler.removeCallbacks(autoSyncStart);
                handler.postDelayed(autoSyncStart, 500);
            }
        }
    }

    /**
     * Cambio de pilas detectado: actuar sola, sin que el usuario pulse
     * «Mantener conexión» ni sincronice a mano. Se mantiene la
     * conexión (no desconecta por ahorro), se sincroniza la hora con
     * la sincronización segura existente y se descarga el histórico
     * con la regla muestra a muestra. Al terminar, resumen en
     * pantalla y vuelta al modo de batería configurado.
     */
    private void startBatteryFix(String offsetText, boolean daily) {
        if (!ble.isConnected()) return;
        if (pendingForeignAddr != null) {
            onLog("Ajuste de hora no iniciado: identidad de la "
                    + "estación pendiente de decisión");
            return;
        }
        if (batteryFixActive) {
            // Un ajuste diario en curso se convierte en corrección por
            // cambio de pilas si la trama tardía revela el desfase.
            if (autoFixIsDaily && !daily) {
                recordHistoryCutoff();
                autoFixIsDaily = false;
                autoFixTitle = "Cambio de pilas";
                batteryFixOffsetText = offsetText;
                // Excepcion v3.15: aunque hoy ya constara intento,
                // el cambio de pilas descarga tras ajustar la hora.
                batteryHistoryForced = true;
                handler.removeCallbacks(autoDisconnect);
                if (!queueActive && !historyActive
                        && (autoSyncDone || autoHistorySkippedToday)) {
                    autoSyncDone = false;
                    autoHistorySkippedToday = false;
                    batteryFixDeferHistory = true;
                }
                showBatteryFix("Cambio de pilas detectado (" + offsetText
                        + "). Mantengo la conexión, ajusto la hora de la "
                        + "estación y descargo el histórico…", 1);
                onLog("Cambio de pilas detectado (" + offsetText
                        + ") durante el ajuste diario: se mantiene la "
                        + "conexión hasta corregirlo");
                if (batteryFixSyncResolved
                        && !batteryFixWaitingDecision
                        && batteryFixDeferHistory) {
                    batteryFixDeferHistory = false;
                    handler.removeCallbacks(autoSyncStart);
                    handler.postDelayed(autoSyncStart, 500);
                }
                refreshBatteryBanner();
            }
            return;
        }
        if (daily) dailyAttemptedThisConnection = true;
        if (!daily) {
            recordHistoryCutoff();
            batteryHistoryForced = true;
        }
        deferHistoryForClock = false;
        batteryFixActive = true;
        autoFixIsDaily = daily;
        autoFixTitle = daily ? "Primera conexión del día"
                : "Cambio de pilas";
        batteryFixSyncPending = false;
        batteryFixSyncStarted = false;
        batteryFixSyncResolved = false;
        batteryFixWaitingDecision = false;
        batteryFixDeferHistory = false;
        batteryFixOffsetText = offsetText;
        batteryFixSyncText = "";
        handler.removeCallbacks(autoDisconnect);
        showBatteryFix(autoFixTitle + " (" + offsetText
                + "). Mantengo la conexión, ajusto la hora de la "
                + "estación y descargo el histórico…", 1);
        onLog(autoFixTitle + " (" + offsetText + "): mantengo "
                + "la conexión y corrijo la hora automáticamente");
        if (autoSyncActive || historyActive) {
            // Histórico ya en curso: sincronizar al terminar, para no
            // mezclar operaciones.
            batteryFixSyncPending = true;
            onLog("La hora se ajustará al terminar la descarga de "
                    + "histórico en curso");
        } else {
            if (!autoSyncDone || !daily) {
                // Primero la hora, después el histórico. En cambio
                // de pilas se descarga aunque hoy ya constara intento
                // y la automatica ordinaria se hubiera saltado.
                if (!daily) {
                    autoSyncDone = false;
                    autoHistorySkippedToday = false;
                }
                batteryFixDeferHistory = true;
                handler.removeCallbacks(autoSyncStart);
            }
            startBatteryFixSync();
        }
        refreshBatteryBanner();
    }

    private void startBatteryFixSync() {
        batteryFixSyncPending = false;
        batteryFixSyncStarted = true;
        onLog("Sincronizando la hora automáticamente (forma segura: "
                + "preservando el resto de ajustes y verificando)");
        if (!ble.syncTime()) {
            batteryFixSyncResolved = true;
            batteryFixSyncLevel = 2;
            batteryFixSyncText = "Hora no ajustada: no hay conexión o "
                    + "característica de configuración";
            onLog("Corrección automática: " + batteryFixSyncText);
            afterBatteryFixSync();
        }
    }

    /** Tras resolverse la sincronización (bien, mal o decisión). */
    private void afterBatteryFixSync() {
        if (batteryFixDeferHistory && ble.isConnected()) {
            batteryFixDeferHistory = false;
            handler.removeCallbacks(autoSyncStart);
            handler.postDelayed(autoSyncStart, 500);
            return;
        }
        maybeFinishBatteryFix();
    }

    private void showBatteryFix(String msg, int nivel) {
        if (batteryFixView != null) {
            batteryFixView.setText(msg);
            batteryFixView.setTextColor(nivel == 0
                    ? Color.rgb(105, 220, 160)
                    : nivel == 1 ? Color.rgb(255, 183, 77)
                    : Color.rgb(255, 112, 112));
            batteryFixView.setVisibility(View.VISIBLE);
        }
        if (syncResultView != null) {
            syncResultView.setText(msg);
            syncResultView.setTextColor(nivel == 0
                    ? Color.rgb(105, 220, 160)
                    : nivel == 1 ? Color.rgb(255, 183, 77)
                    : Color.rgb(255, 112, 112));
        }
        registerGreenStatus(msg, nivel);
    }

    /**
     * v4.8: el mensaje verde caduca a los 30 min o al reabrir
     * la app; uno nuevo lo sustituye y reinicia el plazo.
     * Ámbar/rojo se quedan hasta que algo los sustituya.
     */
    private void registerGreenStatus(String msg, int nivel) {
        handler.removeCallbacks(hideGreenStatus);
        if (nivel == 0) {
            greenStatus.show(msg, System.currentTimeMillis(),
                    APP_SESSION);
            handler.postDelayed(hideGreenStatus,
                    greenStatus.remainingMs(
                            System.currentTimeMillis(), APP_SESSION));
        } else {
            greenStatus.clear();
        }
    }

    /**
     * Si la corrección y el histórico ya terminaron: resumen claro y
     * vuelta al modo de batería configurado (desconectar si toca y
     * el usuario no ha pedido mantener la conexión).
     */
    private void maybeFinishBatteryFix() {
        if (!batteryFixActive || !batteryFixSyncResolved
                || batteryFixWaitingDecision || autoSyncActive
                || historyActive || !autoSyncDone) {
            return;
        }
        batteryFixActive = false;
        batteryHistoryForced = false;
        String historySummary = autoHistorySkippedToday
                && connHistoryNew == 0 && connHistoryConflicts == 0
                && connHistoryCompleted == 0
                ? "ya constaba el intento de hoy y no se repitió "
                  + "automáticamente"
                : connHistoryNew + " muestras nuevas, "
                  + connHistoryConflicts + " conflictos descartados "
                  + "respetando el archivo"
                  + (connHistoryCompleted > 0
                    ? ", " + connHistoryCompleted
                      + " muestras sin dato completadas" : "");
        String summary = autoFixTitle + " (" + batteryFixOffsetText
                + "): " + batteryFixSyncText + ". Histórico: "
                + historySummary + ".";
        onLog("Corrección automática terminada: " + summary);
        showBatteryFix(summary, batteryFixSyncLevel);
        if (batteryMode == MODE_OPEN && ble.isConnected()
                && !keepThisSession) {
            scheduleAutoDisconnect(
                    AutoDisconnectPolicy.AFTER_DOWNLOAD_MS,
                    "fin de ajuste de hora/descarga");
        }
        refreshBatteryBanner();
    }

    /** Canales de «Todos»/automática: interior+presión y sensores. */
    private List<Integer> allHistoryChannels() {
        List<Integer> channels = new ArrayList<Integer>();
        channels.add(0);
        for (int ch = 1; ch <= 10; ch++) {
            // v3.16: «Todos» descarga exactamente los canales
            // mostrados en el selector (con sensor/nombre/datos).
            if (channelHasSensor(ch)) channels.add(ch);
        }
        return channels;
    }

    /**
     * Al conectar: descargar el historico de 7 dias solo en la
     * primera conexion del dia natural local por estacion (v3.15).
     * En conexiones posteriores, datos en vivo y nada mas, salvo
     * boton manual o excepcion de cambio de pilas. Si el boton se
     * pulso desconectado, su descarga pendiente es la unica cola de
     * esta conexion: no se duplica con la automatica.
     */
    private void startAutoSync() {
        if (!ble.isConnected() || autoSyncActive) return;
        if (autoSyncDone) {
            // v4.6: manual pendiente tras ajuste diario arranca.
            if (pendingManualHistory && !batteryFixActive
                    && !deferHistoryForClock) {
                startPendingManualHistory();
            }
            return;
        }
        if (archiveWorkActive || editorOpen
                || pendingForeignAddr != null) {
            handler.removeCallbacks(autoSyncStart);
            handler.postDelayed(autoSyncStart, 3000);
            return;
        }
        if (batteryFixDeferHistory || deferHistoryForClock) return; // primero la hora
        if (historyActive || queueActive) {
            handler.removeCallbacks(autoSyncStart);
            handler.postDelayed(autoSyncStart, 5000);
            return;
        }
        // Dar tiempo a device info/datos en vivo para saber que
        // sensores registrados entran en «Todos».
        long elapsed = System.currentTimeMillis() - connectedAtMs;
        if (elapsed < 4000) {
            handler.removeCallbacks(autoSyncStart);
            handler.postDelayed(autoSyncStart, 4000 - elapsed);
            return;
        }
        // v4.6: sin device-info no se sabe que canales esperar;
        // esperar (con tope) sin consumir el intento diario.
        if (state.deviceInfoAt == 0 && elapsed < 30000) {
            handler.removeCallbacks(autoSyncStart);
            handler.postDelayed(autoSyncStart, 2000);
            return;
        }
        boolean batteryException = batteryHistoryForced
                || (batteryFixActive && !autoFixIsDaily);
        if (pendingManualHistory && !batteryException) {
            startPendingManualHistory();
            return;
        }
        String station = archive.currentStation();
        if (!DailyHistoryPolicy.shouldAutoDownload(
                dailyHistoryAttemptDate(station), todayLocal(),
                batteryException, pendingManualHistory)) {
            skipAutoHistoryToday();
            return;
        }
        autoSyncActive = true;
        startDownloadQueue(allHistoryChannels(),
                batteryException
                        ? DailyHistoryPolicy.ORIGIN_BATTERY_EXCEPTION
                        : DailyHistoryPolicy.ORIGIN_AUTO_DAILY);
    }

    /** Hoy ya hubo intento: en vivo si, historico automatico no. */
    private void skipAutoHistoryToday() {
        autoSyncActive = false;
        autoSyncDone = true;
        autoHistorySkippedToday = true;
        markLastConnection();
        String msg = dailyHistoryStatusText()
                + " En esta conexión solo se muestran datos en vivo.";
        setHistoryStatus(msg, DailyHistoryPolicy
                .needsManualRetryWarning(dailyHistoryAttemptState(
                        archive.currentStation())));
        onLog("Histórico automático no repetido hoy; datos en vivo "
                + "y descarga solo con el botón manual");
        refreshLastDownload();
        refreshHistoryChips();
        refreshBatteryBanner();
        if (batteryFixActive) {
            maybeFinishBatteryFix();
            return;
        }
        scheduleAutoDisconnectAfterLive();
    }

    /**
     * v3.19: único punto que programa la desconexión automática.
     * Temporizador cancelable (removeCallbacks antes de postDelayed,
     * sin fugas ni duplicados) y con guardas: nunca en mitad de
     * una descarga, un ajuste de hora o una descarga manual
     * pendiente, ni con «Mantener conectado esta vez».
     */
    private void scheduleAutoDisconnect(long delayMs, String why) {
        handler.removeCallbacks(autoDisconnect);
        if (pendingForeignAddr != null || zerosDialogOpen) return;
        if (!AutoDisconnectPolicy.mayDisconnect(batteryMode,
                keepThisSession, ble.isConnected(),
                queueActive || historyActive, ble.isSyncInProgress(),
                pendingManualHistory, batteryFixActive)) {
            return;
        }
        handler.postDelayed(autoDisconnect, delayMs);
        onLog("Desconexión automática en " + (delayMs / 1000)
                + " s (" + why + ")");
    }

    /** Sin descarga: lo que quede de los 30 s (60 si Reconectar). */
    private void scheduleAutoDisconnectAfterLive() {
        scheduleAutoDisconnect(AutoDisconnectPolicy.remainingMs(
                connectedAtMs, System.currentTimeMillis(),
                reconnectButtonOrigin),
                reconnectButtonOrigin
                        ? "reconectar sin descarga, 1 min sin tocar"
                        : "sin descarga, 30 s desde conectar");
    }

    /** Arranca la descarga forzada que esperaba reconexion/hora. */
    private void startPendingManualHistory() {
        if (!pendingManualHistory || !ble.isConnected()
                || queueActive || historyActive
                || deferHistoryForClock || batteryFixDeferHistory
                || pendingForeignAddr != null) {
            return;
        }
        int selection = pendingManualSelection;
        clearPendingManualHistory();
        List<Integer> channels = new ArrayList<Integer>();
        if (selection == HistoryUi.ALL) {
            channels.addAll(allHistoryChannels());
        } else {
            channels.add(selection);
        }
        setHistoryStatus("Conectado. Descargando el histórico "
                + "forzado…", false);
        startDownloadQueue(channels,
                DailyHistoryPolicy.ORIGIN_MANUAL,
                selection == HistoryUi.ALL
                        && state.deviceInfoAt > 0);
    }

    /**
     * Cola unica de descarga (v3.3): automatica, «Todos» manual o un
     * canal. Reaccion inmediata en la tarjeta: boton en
     * «Descargando…», barra de progreso y estado en vivo.
     */
    private void startDownloadQueue(List<Integer> channels, int origin) {
        startDownloadQueue(channels, origin,
                origin != DailyHistoryPolicy.ORIGIN_MANUAL);
    }

    private void startDownloadQueue(List<Integer> channels, int origin,
                                    boolean countsForDaily) {
        if (pendingForeignAddr != null) {
            setHistoryStatus("Descarga no iniciada: identidad "
                    + "de la estación pendiente de decisión.", true);
            return;
        }
        if (archiveWorkActive || editorOpen) {
            setHistoryStatus("Espera a que termine el trabajo de "
                    + "archivo/editor para descargar; no se ha "
                    + "consumido el intento diario.", true);
            if (origin != DailyHistoryPolicy.ORIGIN_MANUAL) {
                handler.removeCallbacks(autoSyncStart);
                handler.postDelayed(autoSyncStart, 3000);
            }
            return;
        }
        boolean auto = origin != DailyHistoryPolicy.ORIGIN_MANUAL;
        handler.removeCallbacks(autoSyncStart);
        handler.removeCallbacks(autoDisconnect);
        autoHistorySkippedToday = false;
        if (pendingManualHistory) clearPendingManualHistory();
        // v4.6: el intento diario se marca con la primera
        // escritura probada (onHistoryWriteDone), no al encolar.
        queueOrigin = origin;
        queueCountsForDaily = countsForDaily;
        queueDeviceInfoSeen = state.deviceInfoAt > 0;
        queueExpectedChannels.clear();
        queueExpectedChannels.addAll(allHistoryChannels());
        queueExpectedChannels.addAll(channels);
        queueStationKey = null;
        queueAttemptDate = null;
        downloadQueue.clear();
        downloadQueue.addAll(channels);
        queueActive = true;
        queueReferenceMs = System.currentTimeMillis();
        queueIsAuto = auto;
        queueTotal = channels.size();
        queueIndex = 0;
        queueNew = 0;
        queueAlready = 0;
        queueConflicts = 0;
        queueCutoffDiscarded = 0;
        queueNames.clear();
        queueFailed.clear();
        queueIncomplete.clear();
        queueUnsaved.clear();
        queueDiagnostics.setLength(0);
        lateDrainFrames = 0;
        outsideFrames = 0;
        qdiagAppend("Descarga ")
                .append(origin == DailyHistoryPolicy.ORIGIN_MANUAL
                        ? "manual"
                        : origin == DailyHistoryPolicy
                                .ORIGIN_BATTERY_EXCEPTION
                        ? "automática por cambio de pilas"
                        : "automática primera conexión del día")
                .append(" iniciada ")
                .append(new SimpleDateFormat("dd/MM/yyyy HH:mm:ss",
                        new Locale("es", "ES")).format(new Date()))
                .append("\n").append(clockDiagnosticText).append("\n");
        long cutoff = historyCutoffMinute();
        qdiagAppend("Corte por reloj perdido: ")
                .append(cutoff > 0
                        ? "no importar antes de " + fmtMinute(cutoff)
                        : "ninguno")
                .append("\n");
        ble.beginHistoryTrace();
        ble.resetRssiStats();
        ble.requestRssi();
        onLog((origin == DailyHistoryPolicy.ORIGIN_MANUAL
                ? "Descarga manual"
                : origin == DailyHistoryPolicy.ORIGIN_BATTERY_EXCEPTION
                ? "Descarga automatica por cambio de pilas"
                : "Descarga automatica primera conexion del dia")
                + " del historico: " + queueTotal + " canal(es)");
        refreshHistoryChips();
        refreshBatteryBanner();
        // v4.19: desde aquí, minimizar no corta la descarga.
        startDownloadService();
        nextInQueue();
    }

    private void nextInQueue() {
        if (pendingForeignAddr != null) {
            // B2: la cola no avanza ni fusiona con identidad
            // pendiente; se cancela sin guardar lo parcial.
            cancelDownloadQueue("identidad de la estación "
                    + "pendiente de decisión");
            return;
        }
        historyDraining = false;
        handler.removeCallbacks(historyDrainEnd);
        Integer ch = downloadQueue.poll();
        if (ch == null || !ble.isConnected()) {
            finishDownloadQueue();
            return;
        }
        queueIndex++;
        historyChannel = ch;
        historyAttempt = 1;
        unprovenRetries = 0;
        historyRetrying = false;
        updateHistoryProgress(HistoryUi.PHASE_ASKING, 0);
        if (!startHistoryInternal(queueIsAuto)) {
            if ((!ble.isServicesReady() || ble.isSyncInProgress()
                    || ble.isIdentityBlocked())
                    && HistoryDownloadLogic.queueWaitAllowed(
                            queueWaits)) {
                // Esperar acotado (B1), sin quemar intento.
                queueWaits++;
                downloadQueue.addFirst(ch);
                queueIndex--;
                setHistoryStatus("Esperando a que la estación esté "
                        + "lista para descargar…", false);
                handler.postDelayed(new Runnable() {
                    public void run() {
                        if (queueActive && !historyActive) {
                            nextInQueue();
                        }
                    }
                }, 2000);
                return;
            }
            queueWaits = 0;
            queueFailed.add(channelName(ch));
            onLog("Histórico de " + channelName(ch)
                    + ": no se pudo pedir a la estación");
            nextInQueue();
        }
    }

    private void updateHistoryProgress(int phase, int receivedHours) {
        if (historyProgress != null) {
            historyProgress.setVisibility(View.VISIBLE);
            historyProgress.setProgress(Math.min(History.HOURS,
                    receivedHours));
        }
        setHistoryStatus(HistoryUi.progressText(
                channelName(historyChannel), queueIndex, queueTotal,
                receivedHours, phase, queueIsAuto), false);
        // Aviso rojo superior con lo que queda por bajar (v3.8).
        showDownloadBanner(
                HistoryUi.downloadBannerTitle(
                        channelName(historyChannel), queueIndex,
                        queueTotal, phase),
                HistoryUi.downloadBannerDetail(receivedHours, phase),
                HistoryUi.downloadProgressPermille(receivedHours));
        refreshHistoryChips();
        refreshBatteryBanner();
    }

    /**
     * v3.4: entre canal y canal, drenar. Si quedan tramas tardias
     * del canal que acaba de terminar, se descartan aqui en vez de
     * entrar en el acumulador del siguiente. El drenaje dura 2 s de
     * silencio, ampliable si siguen llegando tramas, con tope 6 s.
     */
    private void scheduleNextInQueue() {
        if (!queueActive || downloadQueue.isEmpty()) {
            if (queueActive) nextInQueue();
            else refreshHistoryChips();
            return;
        }
        historyDraining = true;
        // Sigue bajando: el aviso rojo cuenta los canales que quedan.
        showDownloadBanner(HistoryUi.downloadDrainText(
                downloadQueue.size()), "", 1000);
        historyDrainDeadline = System.currentTimeMillis() + 6000;
        handler.removeCallbacks(historyDrainEnd);
        handler.postDelayed(historyDrainEnd, 2000);
    }

    private int channelByName(String name) {
        for (int ch = 0; ch <= 10; ch++) {
            if (channelName(ch).equals(name)) return ch;
        }
        return -1;
    }

    private void finishDownloadQueue() {
        // v4.6: si device-info revelo canales esperados que no
        // entraron, se añaden y la cola sigue; completa solo con
        // todos los esperados y device-info presente.
        if (queueCountsForDaily && ble.isConnected()) {
            java.util.Set<Integer> done = new java.util.HashSet<Integer>();
            for (String n : queueNames) done.add(channelByName(n));
            for (String n : queueIncomplete) done.add(channelByName(n));
            for (String n : queueFailed) done.add(channelByName(n));
            for (String n : queueUnsaved) done.add(channelByName(n));
            List<Integer> missing = new ArrayList<Integer>();
            for (Integer ch : allHistoryChannels()) {
                if (!done.contains(ch)) missing.add(ch);
            }
            if (!missing.isEmpty()
                    && queueTotal < queueExpectedChannels.size()
                            + missing.size()) {
                downloadQueue.addAll(missing);
                queueTotal += missing.size();
                queueExpectedChannels.addAll(missing);
                nextInQueue();
                return;
            }
        }
        queueActive = false;
        downloadQueue.clear();
        hideDownloadBanner();
        stopDownloadService();
        ble.requestRssi();
        String names = HistoryUi.joinNames(queueNames);
        String failed = HistoryUi.joinNames(queueFailed);
        String incomplete = HistoryUi.joinNames(queueIncomplete);
        String unsaved = HistoryUi.joinNames(queueUnsaved);
        ble.restoreLiveNotifications();
        qdiagAppend(ble.historyTraceText());
        qdiagAppend("Fin de cola: ")
                .append(new SimpleDateFormat("dd/MM/yyyy HH:mm:ss",
                        new Locale("es", "ES")).format(new Date()))
                .append(" · RSSI ").append(ble.rssiText())
                .append(" · completos: ")
                .append(names.length() == 0 ? "-" : names)
                .append(" · incompletos: ")
                .append(incomplete.length() == 0 ? "-" : incomplete)
                .append(" · recibidos sin guardar: ")
                .append(unsaved.length() == 0 ? "-" : unsaved)
                .append(" · sin datos: ")
                .append(failed.length() == 0 ? "-" : failed)
                .append("\n");
        recordDownloadDetail(queueDiagnostics.toString());
        // v4.3: completa solo si todo llego Y quedo guardado.
        if (queueCountsForDaily && queueStationKey != null) {
            boolean completeAll = HistoryDownloadLogic.queueComplete(
                    incomplete.length() > 0, failed.length() > 0,
                    unsaved.length() > 0, !queueNames.isEmpty())
                    && (queueDeviceInfoSeen
                            || state.deviceInfoAt > 0)
                    && queueNames.size() >= queueExpectedChannels.size();
            updateDailyHistoryAttemptState(completeAll
                    ? DailyHistoryPolicy.STATE_COMPLETE
                    : queueNames.isEmpty() && incomplete.length() == 0
                            && unsaved.length() == 0
                    ? DailyHistoryPolicy.STATE_NO_DATA
                    : DailyHistoryPolicy.STATE_INCOMPLETE);
        }
        if (!queueNames.isEmpty() || !queueIncomplete.isEmpty()) {
            java.util.List<String> shown = new ArrayList<String>(queueNames);
            for (String n : queueIncomplete) {
                if (!shown.contains(n)) shown.add(n);
            }
            recordLastDownload(shown, queueNew,
                    incomplete.length() == 0 ? null : incomplete);
            String result = HistoryUi.resultText(names,
                    queueTotal > 1, queueNew, queueAlready,
                    queueConflicts, failed, incomplete);
            if (queueCutoffDiscarded > 0) {
                result += " " + queueCutoffDiscarded + " horas recibidas "
                        + "de antes del cambio de pilas no se importaron "
                        + "por seguridad (reloj perdido).";
            }
            if (unsaved.length() > 0) {
                result += " " + HistoryUi.unsavedText(unsaved)
                        + " No se reintentará automáticamente hoy; "
                        + "otra vez solo con este botón.";
            }
            if (incomplete.length() > 0) {
                result += " " + HistoryUi.incompleteText(incomplete)
                        + " No se reintentará automáticamente hoy; "
                        + "otra vez solo con este botón.";
                // v3.19: ni incompleta mantiene la sesión para
                // siempre; a los 30 s desconecta (botón para
                // reintentar, reconecta solo).
            } else if (unsaved.length() == 0) {
                result += " Hoy no se repetirá automáticamente; otra "
                        + "descarga, solo con este botón.";
            }
            setHistoryStatus(result,
                    !failed.isEmpty() || incomplete.length() > 0
                            || unsaved.length() > 0);
            onLog("Descarga de histórico terminada: " + names + "; "
                    + queueNew + " datos nuevos, " + queueAlready
                    + " ya estaban, " + queueConflicts
                    + " conflictos descartados"
                    + (incomplete.length() == 0 ? ""
                            : "; INCOMPLETA de " + incomplete)
                    + (unsaved.length() == 0 ? ""
                            : "; RECIBIDO SIN GUARDAR de " + unsaved)
                    + (failed.isEmpty() ? "" : "; sin datos de " + failed));
        } else if (!failed.isEmpty()) {
            setHistoryStatus("No llegó el histórico de " + failed
                    + ". No se reintentará automáticamente hoy; pulsa "
                    + "el botón para forzarlo. Si se repite, copia el "
                    + "diagnóstico de Ajustes.", true);
            onLog("Descarga de histórico sin datos de " + failed);
        } else {
            setHistoryStatus("No se pudo descargar el histórico: "
                    + "la conexión se cortó antes de recibir datos. "
                    + "No se reintentará automáticamente hoy; pulsa "
                    + "el botón para forzarlo.", true);
            onLog("Descarga de histórico sin canales completados");
        }
        refreshHistoryChips();
        refreshViewer();
        refreshEditor(false);
        // v4.9: histórico recién bajado y guardado (completo o
        // incompleto): previsión recalculada al momento, sin
        // freeze; si no llegó/guardó nada, no se fuerza.
        if (!queueNames.isEmpty() || !queueIncomplete.isEmpty()) {
            forecastForceAfterHistory = true;
            refreshLive();
        }
        // Manual tambien satisface la descarga de esta conexion:
        // no debe venir despues la automatica duplicada.
        finishAutoSync();
        refreshBatteryBanner();
    }

    /**
     * Cancela una descarga en curso (desconexión, salir de la app):
     * sin silencio, con aviso claro en la tarjeta (v3.3).
     */
    private void cancelDownloadQueue(String why) {
        boolean wasBusy = queueActive || historyActive;
        historyDraining = false;
        handler.removeCallbacks(historyDrainEnd);
        handler.removeCallbacks(historyRetry);
        historyRetrying = false;
        // v3.11: salvar lo parcial ya recibido antes de cancelar;
        // antes se perdia el acumulador entero si se cortaba la
        // conexion a mitad de canal.
        boolean partialSaved = true;
        if (pendingForeignAddr != null) {
            partialSaved = false;
            if (historyActive && assembler != null
                    && (assembler.framesTh > 0
                            || assembler.framesPressure > 0)
                    && !queueUnsaved.contains(
                            channelName(historyChannel))) {
                queueUnsaved.add(channelName(historyChannel));
            }
        } else if (historyActive && assembler != null
                && (assembler.framesTh > 0
                        || assembler.framesPressure > 0)) {
            partialSaved = mergeAssembler("interrumpida: " + why, false);
            if (!queueIncomplete.contains(channelName(historyChannel))) {
                queueIncomplete.add(channelName(historyChannel));
            }
            if (!partialSaved
                    && !queueUnsaved.contains(
                            channelName(historyChannel))) {
                queueUnsaved.add(channelName(historyChannel));
            }
        }
        queueActive = false;
        autoSyncActive = false;
        downloadQueue.clear();
        hideDownloadBanner();
        stopDownloadService();
        historyActive = false;
        handler.removeCallbacks(historyTimeout);
        handler.removeCallbacks(historyIdle);
        if (wasBusy) {
            if (queueCountsForDaily && queueStationKey != null) {
                updateDailyHistoryAttemptState(
                        DailyHistoryPolicy.STATE_INTERRUPTED);
            }
            ble.restoreLiveNotifications();
            qdiagAppend(ble.historyTraceText());
            qdiagAppend("Cola interrumpida: ").append(why)
                    .append(" · RSSI ").append(ble.rssiText())
                    .append("\n");
            recordDownloadDetail(queueDiagnostics.toString());
            setHistoryStatus("Descarga interrumpida: " + why
                    + (partialSaved
                            ? ". Lo ya recibido se ha guardado, pero "
                            : ". Lo ya recibido NO se pudo guardar y ")
                    + "quedó INCOMPLETA; no se reintentará "
                    + "automáticamente hoy. Pulsa el botón para "
                    + "forzarla: si estás desconectado, reconectará "
                    + "y descargará lo que siga en la estación.", true);
            onLog("Descarga de histórico interrumpida: " + why);
            // v4.9: lo parcial guardado también actualiza la
            // previsión sin freeze.
            if (partialSaved && !queueIncomplete.isEmpty()) {
                forecastForceAfterHistory = true;
                refreshLive();
            }
        }
        refreshHistoryChips();
    }

    private void finishAutoSync() {
        autoSyncActive = false;
        autoSyncDone = true;
        markLastConnection();
        if (batteryFixActive && batteryFixSyncPending) {
            // Histórico terminado: ahora ajustar la hora, manteniendo
            // la conexión.
            startBatteryFixSync();
            refreshBatteryBanner();
            return;
        }
        if (batteryFixActive && !batteryFixSyncResolved) {
            // Corrección en curso o esperando decisión: no desconectar
            // por ahorro de batería.
            refreshBatteryBanner();
            return;
        }
        // v3.19 regla 2: 30 s desde que termina la descarga,
        // también si quedó incompleta (antes se quedaba conectado
        // sin límite). maybeFinishBatteryFix reprograma si había
        // ajuste de hora en curso.
        scheduleAutoDisconnect(
                AutoDisconnectPolicy.delayAfterDownload(),
                "30 s tras terminar la descarga");
        refreshBatteryBanner();
        maybeFinishBatteryFix();
    }

    private void markLastConnection() {
        lastConnectionAt = System.currentTimeMillis();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putLong("ultima_conexion", lastConnectionAt).apply();
    }

    private void doAutoDisconnect() {
        if (pendingForeignAddr != null || zerosDialogOpen) {
            handler.removeCallbacks(autoDisconnect);
            handler.postDelayed(autoDisconnect, 5000);
            return;
        }
        if (!AutoDisconnectPolicy.mayDisconnect(batteryMode,
                keepThisSession, ble.isConnected(),
                queueActive || historyActive, ble.isSyncInProgress(),
                pendingManualHistory, batteryFixActive)) {
            // Si hay trabajo en curso no se corta; se reintenta en
            // 5 s en vez de perder el temporizador para siempre.
            if (batteryMode == MODE_OPEN && !keepThisSession
                    && ble.isConnected()) {
                handler.removeCallbacks(autoDisconnect);
                handler.postDelayed(autoDisconnect, 5000);
            }
            return;
        }
        onLog("Desconectando para ahorrar bateria de la estacion");
        ble.disconnectForBattery();
        refreshButtons();
        refreshBatteryBanner();
    }

    // ---------------- Permisos / arranque ----------------

    private boolean hasBothPermissions() {
        if (Build.VERSION.SDK_INT < 31) return true;
        return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(
                        Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void ensurePermissions() {
        if (Build.VERSION.SDK_INT >= 31 && !hasBothPermissions()) {
            boolean scan = checkSelfPermission(
                    Manifest.permission.BLUETOOTH_SCAN)
                    == PackageManager.PERMISSION_GRANTED;
            boolean connect = checkSelfPermission(
                    Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED;
            onLog("Permisos Bluetooth incompletos: escaneo="
                    + scan + " conexión=" + connect
                    + "; se vuelven a pedir");
            externalActivity = true;
            requestPermissions(new String[]{
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT}, REQ_PERMS);
            return;
        }
        afterPermissions();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_PERMS) {
            boolean ok = results.length > 0;
            for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) ok = false;
            externalActivity = false;
            if (ok && hasBothPermissions()) afterPermissions();
            else {
                permissionsReady = false;
                if (pendingManualHistory) {
                    clearPendingManualHistory();
                    setHistoryStatus("Sin permisos Bluetooth no se "
                            + "puede reconectar ni descargar el "
                            + "histórico.", true);
                }
                onLog("Permisos Bluetooth denegados: sin ellos no se puede buscar la estación");
                toast("Sin permisos Bluetooth no se puede buscar "
                        + "la estación.");
            }
        }
    }

    private void afterPermissions() {
        permissionsReady = true;
        if (!ble.hasAdapter()) {
            if (pendingManualHistory) {
                clearPendingManualHistory();
                setHistoryStatus("Este móvil no tiene Bluetooth; no "
                        + "se puede reconectar ni descargar el "
                        + "histórico.", true);
            }
            onLog("Este móvil no tiene Bluetooth");
            toast("Este móvil no tiene Bluetooth.");
            return;
        }
        if (!ble.isEnabled()) {
            onLog("Bluetooth apagado, pidiendo activarlo...");
            externalActivity = true;
            try {
                startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            } catch (Exception e) {
                externalActivity = false;
                toast("Activa el Bluetooth para buscar la estación.");
            }
            return;
        }
        // Reconectar a la última estación conocida, si la hay. La MAC no
        // se guarda en claro: solo sal + huella SHA-256, y se reconoce al
        // escanear. Migracion desde v<=2.0, que la guardaba en claro.
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String name = prefString(p, KEY_NAME, null, 64);
        String plain = prefString(p, KEY_ADDR, null, 32);
        if (plain != null) {
            storeStationIdentity(plain, name);
            onLog("Dirección de la estación migrada a huella con sal");
        }
        String salt = prefString(p, KEY_SALT, null, 128);
        String hash = prefString(p, KEY_ADDR_HASH, null, 128);
        if (HistoryUi.validSalt(salt)
                && HistoryUi.validHash(hash)) {
            viewerStation = Archive.stationKeyFromHash(hash);
            archive.setCurrentStation(viewerStation);
            refreshStationDropdown();
            onLog("Buscando la última estación conocida: " + name);
            ble.reconnectByHash(salt, hash, name);
            refreshButtons();
        } else if (pendingManualHistory) {
            clearPendingManualHistory();
            setDevicesVisible(true);
            startScanFlow();
            setHistoryStatus("Todavía no hay una estación conocida a "
                    + "la que reconectar. Elige tu estación una vez en "
                    + "En vivo; después este botón reconectará y "
                    + "descargará sin otro toque.", true);
        } else {
            startScanFlow();
        }
    }

    /**
     * Guarda sal + huella de la MAC, nunca la MAC en claro. La sal se
     * reutiliza si ya existe, para que la identidad de archivo de cada
     * estacion sea estable entre conexiones y distinta entre estaciones.
     * Devuelve la clave de archivo de la estacion.
     */
    private String storeStationIdentity(String address, String name) {
        String previousStation = archive.currentStation();
        name = BleManager.cleanName(name);
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String salt = prefString(p, KEY_SALT, null, 128);
        // B5: sal vacia/corta se regenera; la identidad de
        // archivo cambia y el historico anterior queda en su
        // serie, vinculable, nunca mezclado.
        if (!HistoryUi.validSalt(salt)) {
            byte[] saltBytes = new byte[16];
            new java.security.SecureRandom().nextBytes(saltBytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : saltBytes) sb.append(String.format("%02x", b & 0xFF));
            salt = sb.toString();
        }
        String hash = BleManager.addressHash(salt, address);
        String key = Archive.stationKeyFromHash(hash);
        SharedPreferences.Editor ed = p.edit()
                .putString(KEY_SALT, salt)
                .putString(KEY_ADDR_HASH, hash)
                .putString(KEY_NAME, name)
                .remove(KEY_ADDR);
        if (name != null) ed.putString("nombre_" + key, name);
        ed.commit();
        if (name != null) stationNames.put(key, name);
        // Si la descarga migrada de hoy estaba bajo sin_identificar,
        // pasa a esta estacion; otra estacion distinta no hereda el
        // intento de la anterior.
        if (Archive.UNKNOWN_STATION.equals(previousStation)
                && !key.equals(previousStation)
                && !p.contains(DailyHistoryPolicy.attemptKey(key))
                && DailyHistoryPolicy.attemptedToday(
                        dailyHistoryAttemptDate(previousStation),
                        todayLocal())) {
            p.edit()
                    .putString(DailyHistoryPolicy.attemptKey(key),
                            todayLocal())
                    .putString(DailyHistoryPolicy.stateKey(key),
                            dailyHistoryAttemptState(previousStation))
                    .commit();
        }
        archive.setCurrentStation(key);
        viewerStation = key;
        refreshStationDropdown();
        refreshLastDownload();
        return key;
    }

    private void loadStationNames() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        java.util.Map<String, ?> all;
        try {
            all = p.getAll();
        } catch (Exception e) {
            return;
        }
        int loaded = 0;
        for (java.util.Map.Entry<String, ?> e : all.entrySet()) {
            if (loaded >= 64) break;
            String key = e.getKey();
            if (key.startsWith("nombre_") && key.length() <= 39
                    && e.getValue() instanceof String) {
                String value = (String) e.getValue();
                if (value.length() > 60) {
                    value = value.substring(0, 60);
                }
                stationNames.put(key.substring(7), value.trim());
                loaded++;
            }
        }
    }

    private String stationLabel(String key) {
        if (Archive.UNKNOWN_STATION.equals(key)) return "Sin identificar";
        String name = stationNames.get(key);
        return name != null ? name : key;
    }

    /** Fila fija del desplegable de estación, al día con el visor. */
    private void refreshStationDropdown() {
        if (stationDropdownButton == null) return;
        stationDropdownButton.setText(
                HistoryUi.viewerStationDropdownLabel(
                        stationLabel(viewerStation)));
    }

    /**
     * Desplegable de estación del visor (v3.8): flota bajo su fila
     * sin empujar la tarjeta; ● marca la estación conectada y ✓ la
     * que se está viendo. Al elegir se cierra.
     */
    private void showStationDropdown() {
        if (stationDropdownButton == null || archive == null) return;
        if (dismissPopup(stationPopup)) return;
        dismissPopup(sensorsPopup);
        dismissPopup(rangePopup);
        LinearLayout box = dropdownBox();
        int rowCount = 0;
        for (final String st : archive.stations()) {
            boolean selected = st.equals(viewerStation);
            String label = (selected ? "✓ " : "")
                    + stationLabel(st)
                    + (st.equals(archive.currentStation()) ? " ●" : "");
            box.addView(dropdownItem(label, selected,
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            dismissPopup(stationPopup);
                            viewerStation = st;
                            refreshViewer();
                            refreshLive();
                        }
                    }));
            rowCount++;
        }
        stationPopup = dropdownPopup(stationDropdownButton, box,
                Math.max(1, rowCount));
    }

    /**
     * Desplegable de sensores a comparar (v3.8), multiselección:
     * cada sensor con su color y ✓ si está en la gráfica. No se
     * cierra al marcar, para poder elegir varios de una vez; la
     * gráfica y la fila fija se actualizan al momento. Los canales
     * sin sensor van agrupados al final y atenuados.
     */
    private void showSensorsDropdown() {
        if (sensorsDropdownButton == null) return;
        if (dismissPopup(sensorsPopup)) return;
        dismissPopup(stationPopup);
        dismissPopup(rangePopup);
        boolean[] has = new boolean[12];
        for (int ch = 0; ch <= 11; ch++) {
            has[ch] = editorSeriesHasSensor(ch);
            // v3.16: canales sin datos fuera; uno ya elegido se
            // queda visible para poder desmarcarlo.
            if (viewerChannels[ch]) has[ch] = true;
        }
        int[] order = HistoryUi.viewerSensorOrder(has);
        LinearLayout box = dropdownBox();
        sensorPopupItems.clear();
        int rowCount = 0;
        for (int i = 0; i < order.length; i++) {
            final int ch = order[i];
            Button item = dropdownItem("", viewerChannels[ch],
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            viewerChannels[ch] = !viewerChannels[ch];
                            styleSensorPopupItem(ch);
                            refreshViewer();
                        }
                    });
            sensorPopupItems.put(ch, item);
            styleSensorPopupItem(ch);
            // Muestra de color de la serie junto a su nombre.
            LinearLayout itemRow = row();
            itemRow.setGravity(Gravity.CENTER_VERTICAL);
            View swatch = new View(this);
            swatch.setBackground(rounded(PALETTE[ch], 0, 6));
            LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                    dp(16), dp(16));
            swLp.setMargins(dp(8), 0, 0, 0);
            swatch.setLayoutParams(swLp);
            itemRow.addView(swatch);
            LinearLayout.LayoutParams itemLp =
                    (LinearLayout.LayoutParams) item.getLayoutParams();
            itemLp.width = 0;
            itemLp.weight = 1f;
            item.setLayoutParams(itemLp);
            itemRow.addView(item);
            box.addView(itemRow);
            rowCount++;
        }
        sensorsPopup = dropdownPopup(sensorsDropdownButton, box,
                rowCount);
    }

    /** Texto y estilo de un sensor en el desplegable, según ✓/color. */
    private void styleSensorPopupItem(int ch) {
        Button item = sensorPopupItems.get(ch);
        if (item == null) return;
        boolean on = viewerChannels[ch];
        boolean hasSensor = editorSeriesHasSensor(ch);
        item.setText(HistoryUi.editorSeriesLabel(sensorNames.get(ch),
                ch, hasSensor, on));
        // Elegido: fondo en el color de su serie, como los chips de
        // antes y como su línea en la gráfica.
        styleChip(item, on, PALETTE[ch]);
        item.setAlpha(!hasSensor && !on ? 0.55f : 1f);
    }

    /**
     * Desplegable de rango (v3.8): Día/Semana/Mes/Año/Todo a fila
     * completa, sin que «Semana» salga cortado. Al elegir se cierra.
     */
    private void showRangeDropdown() {
        if (rangeDropdownButton == null) return;
        if (dismissPopup(rangePopup)) return;
        dismissPopup(stationPopup);
        dismissPopup(sensorsPopup);
        LinearLayout box = dropdownBox();
        for (int i = 0; i < RANGE_NAMES.length; i++) {
            final int ri = i;
            boolean selected = ri == viewerRange;
            box.addView(dropdownItem(
                    (selected ? "✓ " : "") + RANGE_NAMES[i], selected,
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            dismissPopup(rangePopup);
                            viewerRange = ri;
                            chart.setRange(RANGES[ri]);
                            refreshChips();
                        }
                    }));
        }
        rangePopup = dropdownPopup(rangeDropdownButton, box,
                RANGE_NAMES.length);
    }

    // ---- Trabajo de archivo en segundo plano (v4.3) ----

    private boolean archiveWorkBusy() {
        if (archiveWorkActive || PROCESS_ARCHIVE_WORK.get()) {
            toast("Ya hay un trabajo de archivo en curso; espera a "
                    + "que termine.");
            return true;
        }
        if (queueActive || historyActive) {
            toast("Espera a que termine la descarga del histórico.");
            return true;
        }
        if (editorOpen) {
            toast("Cierra el editor de puntos primero.");
            return true;
        }
        return false;
    }

    private void showArchiveWork(String title, boolean cancellable) {
        if (destroyed || isFinishing()) return;
        if (!PROCESS_ARCHIVE_WORK.compareAndSet(false, true)) {
            toast("Ya hay un trabajo de archivo en curso; espera a "
                    + "que termine.");
            return;
        }
        archiveWorkActive = true;
        archiveWorkCancelled.set(false);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(18), dp(24), dp(8));
        archiveWorkText = text("Preparando…", 15, false);
        box.addView(archiveWorkText);
        archiveWorkProgress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        archiveWorkProgress.setIndeterminate(true);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(18));
        pp.setMargins(0, dp(14), 0, dp(6));
        archiveWorkProgress.setLayoutParams(pp);
        box.addView(archiveWorkProgress);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setCancelable(false);
        if (cancellable) {
            b.setNegativeButton("Cancelar",
                    new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    archiveWorkCancelled.set(true);
                    if (archiveWorkText != null) {
                        archiveWorkText.setText("Cancelando…");
                    }
                    java.io.OutputStream stream = archiveWorkStream;
                    if (stream != null) {
                        new Thread(new Runnable() {
                            public void run() {
                                try { stream.close(); }
                                catch (Exception ignored) {}
                            }
                        }, "cancelar-exportacion").start();
                    }
                }
            });
        }
        archiveWorkDialog = b.show();
        if (cancellable) {
            // v4.4: Cancelar no cierra el dialogo: se ve
            // «Cancelando…» hasta que el hilo termina de verdad.
            archiveWorkDialog.getButton(
                    DialogInterface.BUTTON_NEGATIVE)
                    .setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    archiveWorkCancelled.set(true);
                    if (archiveWorkText != null) {
                        archiveWorkText.setText("Cancelando…");
                    }
                    java.io.OutputStream stream = archiveWorkStream;
                    if (stream != null) {
                        new Thread(new Runnable() {
                            public void run() {
                                try { stream.close(); }
                                catch (Exception ignored) {}
                            }
                        }, "cancelar-exportacion").start();
                    }
                }
            });
        }
    }

    private Archive.ExportListener exportListener() {
        return new Archive.ExportListener() {
            public boolean onProgress(final String phase,
                                      final int done,
                                      final int total) {
                if (archiveWorkCancelled.get()) return false;
                handler.post(new Runnable() {
                    public void run() {
                        if (destroyed
                                || archiveWorkProgress == null) return;
                        archiveWorkProgress.setIndeterminate(total <= 0);
                        if (total > 0) {
                            archiveWorkProgress.setMax(total);
                            archiveWorkProgress.setProgress(
                                    Math.min(done, total));
                        }
                        if (archiveWorkText != null) {
                            archiveWorkText.setText(phase + "… "
                                    + (total > 0
                                            ? done + " de " + total
                                            : ""));
                        }
                    }
                });
                return !archiveWorkCancelled.get();
            }
        };
    }

    private void finishArchiveWork() {
        archiveWorkActive = false;
        PROCESS_ARCHIVE_WORK.set(false);
        archiveWorkStream = null;
        if (archiveWorkDialog != null) {
            if (!destroyed) {
                try { archiveWorkDialog.dismiss(); }
                catch (Exception ignored) {}
            }
            archiveWorkDialog = null;
        }
        archiveWorkProgress = null;
        archiveWorkText = null;
        refreshPendingBackupButton();
    }

    private void refreshPendingBackupButton() {
        if (pendingBackupButton == null || archive == null) return;
        boolean pending = archive.pendingRestoreBackup() != null
                || archive.recoveryBlocked();
        pendingBackupButton.setEnabled(pending);
        pendingBackupButton.setAlpha(pending ? 1f : 0.45f);
        pendingBackupButton.setText(archive.recoveryBlocked()
                ? "Recuperación del archivo pendiente"
                : "Respaldo anterior pendiente");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final android.net.Uri uri = data.getData();
        if (archiveWorkBusy()) return;
        if (requestCode == REQ_EXPORT) {
            showArchiveWork("Exportando CSV", true);
            new Thread(new Runnable() {
                public void run() {
                    java.io.OutputStream out = null;
                    try {
                        // v4.6: validar la foto ANTES de truncar el
                        // destino SAF; si se rechaza, intacto.
                        Archive.PreparedCsv prepared =
                                archive.prepareCsv(exportListener());
                        out = getContentResolver().openOutputStream(uri, "wt");
                        if (out == null) {
                            throw new Exception("destino no disponible");
                        }
                        archiveWorkStream = out;
                        final Archive.ExportResult res =
                                archive.exportPreparedCsv(prepared, out,
                                java.time.ZoneId.systemDefault(),
                                new java.util.HashMap<String, String>(
                                        stationNames),
                                new java.util.HashMap<Integer, String>(
                                        sensorNames),
                                exportListener());
                        final int rows = res.rows;
                        out.flush();
                        // v4.4: exito solo tras cerrar de verdad; un
                        // fallo al cerrar es un fallo de exportacion,
                        // no un exito con el fichero a medias.
                        out.close();
                        out = null;
                        if (archiveWorkCancelled.get()) {
                            throw new Exception("exportacion "
                                    + "cancelada por el usuario");
                        }
                        handler.post(new Runnable() {
                            public void run() {
                                if (destroyed) return;
                                finishArchiveWork();
                                onLog("CSV exportado: " + rows
                                        + " muestras"
                                        + (res.warning != null
                                                ? " · " + res.warning
                                                : ""));
                                if (res.warning != null) {
                                    showMessage("CSV exportado con aviso",
                                            rows + " muestras. "
                                                    + res.warning);
                                } else {
                                    toast("CSV exportado: " + rows
                                            + " muestras.");
                                }
                            }
                        });
                    } catch (final Throwable e) {
                        final boolean cancelled =
                                archiveWorkCancelled.get();
                        handler.post(new Runnable() {
                            public void run() {
                                finishArchiveWork();
                                onLog("Fallo al exportar CSV: "
                                        + e.getMessage());
                                showMessage(cancelled
                                                ? "Exportación cancelada"
                                                : "No se pudo exportar el CSV",
                                        (cancelled
                                                ? "El fichero destino "
                                                        + "puede quedar "
                                                        + "parcial; bórralo. "
                                                : "")
                                                + "Motivo: "
                                                + e.getMessage());
                            }
                        });
                    } finally {
                        if (out != null) {
                            try { out.close(); } catch (Exception ignored) {}
                        }
                    }
                }
            }, "exportar-csv").start();
        } else if (requestCode == REQ_BACKUP_EXPORT) {
            showArchiveWork("Exportando copia", true);
            new Thread(new Runnable() {
                public void run() {
                    java.io.OutputStream out = null;
                    try {
                        Archive.PreparedBackup prepared =
                                archive.prepareBackup(
                                new java.util.HashMap<String, String>(
                                        stationNames),
                                exportListener());
                        out = getContentResolver().openOutputStream(uri, "wt");
                        if (out == null) {
                            throw new Exception("destino no disponible");
                        }
                        archiveWorkStream = out;
                        final Archive.ExportResult res =
                                archive.exportPreparedBackup(prepared,
                                        out, exportListener());
                        final int series = res.series;
                        out.flush();
                        out.close();
                        out = null;
                        if (archiveWorkCancelled.get()) {
                            throw new Exception("exportacion "
                                    + "cancelada por el usuario");
                        }
                        final long samples = res.samples;
                        handler.post(new Runnable() {
                            public void run() {
                                if (destroyed) return;
                                finishArchiveWork();
                                onLog("Copia del archivo exportada: "
                                        + series + " series, " + samples
                                        + " muestras"
                                        + (res.warning != null
                                                ? " · " + res.warning
                                                : ""));
                                if (res.warning != null) {
                                    showMessage("Copia exportada con aviso",
                                            series + " series, "
                                                    + samples
                                                    + " muestras. "
                                                    + res.warning);
                                } else {
                                    toast("Copia exportada: " + series
                                            + " series, " + samples
                                            + " muestras.");
                                }
                            }
                        });
                    } catch (final Throwable e) {
                        final boolean cancelled =
                                archiveWorkCancelled.get();
                        handler.post(new Runnable() {
                            public void run() {
                                finishArchiveWork();
                                onLog("Fallo al exportar la copia: "
                                        + e.getMessage());
                                showMessage(cancelled
                                                ? "Exportación cancelada"
                                                : "No se pudo exportar la copia",
                                        (cancelled
                                                ? "El fichero destino "
                                                        + "puede quedar "
                                                        + "parcial; bórralo. "
                                                : "")
                                                + "Motivo: "
                                                + e.getMessage());
                            }
                        });
                    } finally {
                        if (out != null) {
                            try { out.close(); } catch (Exception ignored) {}
                        }
                    }
                }
            }, "exportar-copia").start();
        } else if (requestCode == REQ_BACKUP_IMPORT) {
            showArchiveWork("Leyendo la copia", false);
            new Thread(new Runnable() {
                public void run() {
                    java.io.InputStream in = null;
                    try {
                        in = getContentResolver().openInputStream(uri);
                        if (in == null) {
                            throw new Exception("fichero no disponible");
                        }
                        // Validar entera antes de tocar el archivo actual
                        final Archive.Backup backup =
                                archive.readBackup(in);
                        handler.post(new Runnable() {
                            public void run() {
                                finishArchiveWork();
                                pendingBackup = backup;
                                confirmImport();
                            }
                        });
                    } catch (final Throwable e) {
                        handler.post(new Runnable() {
                            public void run() {
                                if (destroyed) return;
                                finishArchiveWork();
                                pendingBackup = null;
                                onLog("Copia no válida, no se ha tocado "
                                        + "el archivo: " + e.getMessage());
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle("Copia no válida")
                                        .setMessage("No se ha importado "
                                                + "nada y tu archivo sigue "
                                                + "intacto. Motivo: "
                                                + e.getMessage())
                                        .setPositiveButton("Entendido", null)
                                        .show();
                            }
                        });
                    } finally {
                        if (in != null) {
                            try { in.close(); } catch (Exception ignored) {}
                        }
                    }
                }
            }, "leer-copia").start();
        }
    }

    /**
     * v4.1/v4.3: si una sustitucion no pudo verificarse, el archivo
     * anterior sigue apartado y se ofrece restaurarlo o descartarlo
     * con confirmacion. Nunca se restaura solo ni se resucita un
     * respaldo antiguo sin mas.
     */
    private void offerPendingRestore() {
        if (destroyed || isFinishing() || archive == null) return;
        final String pending = archive.pendingRestoreBackup();
        if (pending == null && !archive.recoveryBlocked()) return;
        String msg = archive.recoveryMessage() != null
                ? archive.recoveryMessage()
                : "Una sustitución anterior no pudo verificarse. "
                        + "Tu archivo anterior sigue apartado dentro "
                        + "de la app. ¿Quieres restaurarlo?";
        if (pending == null) {
            // v4.6: sin pendingAside tampoco hay callejon: se
            // puede descartar la recuperacion si el archivo
            // actual verifica, o sustituir conservando restos.
            AlertDialog d = new AlertDialog.Builder(this)
                    .setTitle("Recuperación del archivo")
                    .setMessage(msg + "\n\nSalidas: descartar la "
                            + "recuperación (solo si el archivo "
                            + "actual verifica entero) o importar "
                            + "una copia sustituyendo y conservando "
                            + "los restos apartados.")
                    .setNegativeButton("Ahora no", null)
                    .setPositiveButton("Descartar recuperación",
                            new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dd, int w) {
                            if (archiveWorkBusy()) return;
                            showArchiveWork("Descartando recuperación",
                                    false);
                            new Thread(new Runnable() {
                                public void run() {
                                    boolean ok = false;
                                    try {
                                        ok = archive.discardRecovery();
                                    } catch (Throwable ignored) {}
                                    final boolean fok = ok;
                                    handler.post(new Runnable() {
                                        public void run() {
                                            if (destroyed) return;
                                            finishArchiveWork();
                                            toast(fok
                                                    ? "Recuperación descartada; archivo actual verificado."
                                                    : "No se pudo descartar; se conserva todo.");
                                            refreshPendingBackupButton();
                                            refreshViewer();
                                            refreshLive();
                                        }
                                    });
                                }
                            }, "descartar-recuperacion").start();
                        }
                    })
                    .show();
            openDialogs.add(d);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Archivo anterior conservado")
                .setMessage(msg)
                .setNegativeButton("Ahora no", null)
                .setNeutralButton("Descartar el respaldo",
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        confirmDiscardPending();
                    }
                })
                .setPositiveButton("Restaurarlo",
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (archiveWorkBusy()) return;
                        showArchiveWork("Restaurando el respaldo", false);
                        new Thread(new Runnable() {
                            public void run() {
                                boolean ok0 = false;
                                try {
                                    ok0 = archive.restorePendingBackup();
                                } catch (Throwable ignored) {}
                                final boolean ok = ok0;
                                final String warn = archive.lastWarning();
                                handler.post(new Runnable() {
                                    public void run() {
                                        if (destroyed) return;
                                        finishArchiveWork();
                                        if (warn != null) {
                                            showMessage("Aviso", warn);
                                        }
                                        if (ok) {
                                            toast("Archivo anterior "
                                                    + "restaurado y "
                                                    + "verificado.");
                                            onLog("Archivo anterior "
                                                    + "restaurado de "
                                                    + pending);
                                        } else {
                                            showMessage("No se pudo restaurar",
                                                    "El respaldo sigue "
                                                            + "conservado "
                                                            + "dentro de la "
                                                            + "app.");
                                            onLog("Restauracion del "
                                                    + "respaldo pendiente "
                                                    + "fallida");
                                        }
                                        refreshStationDropdown();
                                        refreshViewer();
                                        refreshLive();
                                        if (ok) offerPendingRestore();
                                    }
                                });
                            }
                        }, "restaurar-respaldo").start();
                    }
                })
                .show();
    }

    private void confirmDiscardPending() {
        new AlertDialog.Builder(this)
                .setTitle("Descartar el respaldo")
                .setMessage("Se eliminará el archivo anterior apartado "
                        + "y ya no podrá restaurarse. El archivo actual "
                        + "no se toca, y solo se descartará si el "
                        + "histórico actual verifica entero; si no, "
                        + "el respaldo se conservará. ¿Seguro?")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Descartar el respaldo",
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (archiveWorkBusy()) return;
                        showArchiveWork("Descartando el respaldo", false);
                        new Thread(new Runnable() {
                            public void run() {
                                boolean ok0 = false;
                                try {
                                    ok0 = archive.discardPendingBackup();
                                } catch (Throwable ignored) {}
                                final boolean ok = ok0;
                                final String warn = archive.lastWarning();
                                handler.post(new Runnable() {
                                    public void run() {
                                        if (destroyed) return;
                                        finishArchiveWork();
                                        if (warn != null) {
                                            showMessage("Aviso", warn);
                                        }
                                        if (ok) {
                                            toast("Respaldo anterior "
                                                    + "descartado.");
                                            onLog("Respaldo anterior "
                                                    + "pendiente descartado "
                                                    + "por el usuario");
                                        } else {
                                            showMessage("No se pudo descartar",
                                                    "El respaldo sigue "
                                                            + "conservado "
                                                            + "dentro de la "
                                                            + "app. Solo se "
                                                            + "descarta si "
                                                            + "el histórico "
                                                            + "actual "
                                                            + "verifica "
                                                            + "entero.");
                                        }
                                        refreshStationDropdown();
                                        refreshViewer();
                                        refreshLive();
                                        if (ok) offerPendingRestore();
                                    }
                                });
                            }
                        }, "descartar-respaldo").start();
                    }
                })
                .show();
    }

    private void confirmImport() {
        if (pendingBackup == null) return;
        new AlertDialog.Builder(this)
                .setTitle("Importar copia del archivo")
                .setMessage("La copia contiene " + pendingBackup.totalSamples
                        + " muestras (" + pendingBackup.summary() + ").\n\n"
                        + "Fusionar añade lo que falte sin duplicar. "
                        + "Sustituir aparta tu archivo actual dentro de la "
                        + "app y pone la copia en su lugar.")
                .setNegativeButton("Cancelar", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        pendingBackup = null;
                    }
                })
                .setNeutralButton("Sustituir", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (archive.pendingRestoreBackup() != null
                                || archive.recoveryBlocked()) {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("Hay una recuperación pendiente")
                                    .setMessage("Sustituir sin más "
                                            + "destruiría el diario/"
                                            + "respaldo anterior. "
                                            + "¿Sustituir conservando "
                                            + "esos restos apartados "
                                            + "dentro de la app?")
                                    .setNegativeButton("Cancelar", null)
                                    .setPositiveButton(
                                            "Sustituir conservando",
                                            new DialogInterface.OnClickListener() {
                                        public void onClick(
                                                DialogInterface dd,
                                                int ww) {
                                            replacePreservingRecovery =
                                                    true;
                                            applyImport(true);
                                        }
                                    })
                                    .show();
                        } else {
                            replacePreservingRecovery = false;
                            applyImport(true);
                        }
                    }
                })
                .setPositiveButton("Fusionar", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        applyImport(false);
                    }
                })
                .show();
    }

    private void applyImport(final boolean replace) {
        if (pendingBackup == null || archiveWorkBusy()) return;
        final Archive.Backup backup = pendingBackup;
        pendingBackup = null;
        showArchiveWork(replace ? "Sustituyendo el archivo"
                : "Fusionando la copia", false);
        new Thread(new Runnable() {
            public void run() {
                try {
                    String result;
                    String partialError = null;
                    if (replace) {
                        String aside = archive.importBackupReplace(
                                backup, replacePreservingRecovery);
                        result = "Archivo sustituido por la copia. El "
                                + "anterior quedó apartado dentro de la app.";
                        if (archive.lastWarning() != null) {
                            result += " " + archive.lastWarning();
                        }
                        final String log = result + " Apartado en " + aside;
                        handler.post(new Runnable() {
                            public void run() { onLog(log); }
                        });
                    } else {
                        Archive.BackupMergeResult merged =
                                archive.importBackupMergeWithReport(backup);
                        result = "Copia fusionada: " + merged.added
                                + " muestras nuevas, " + merged.completed
                                + " completadas, " + merged.conflicts
                                + " conflictos (manda el archivo), "
                                + merged.unchanged + " ya estaban.";
                        if (merged.warning != null) {
                            result += " " + merged.warning;
                        }
                        if (merged.partial()) {
                            result = "Fusión parcial: " + result + " "
                                    + merged.seriesFailed
                                    + " serie(s) no se pudieron guardar.";
                            partialError = merged.firstError;
                        }
                    }
                    final String finalResult = result;
                    final String finalPartial = partialError;
                    handler.post(new Runnable() {
                        public void run() {
                            finishArchiveWork();
                            SharedPreferences.Editor ed =
                                    getSharedPreferences(PREFS, MODE_PRIVATE)
                                            .edit();
                            for (java.util.Map.Entry<String, String> e
                                    : backup.names.entrySet()) {
                                if (!backup.data.containsKey(e.getKey())) {
                                    continue;
                                }
                                // B7: nombre del manifiesto
                                // limpio y acotado antes de
                                // guardarlo o mostrarlo.
                                String cleanName = Archive
                                        .cleanStationName(e.getValue());
                                if (cleanName == null) continue;
                                stationNames.put(e.getKey(), cleanName);
                                ed.putString("nombre_" + e.getKey(),
                                        cleanName);
                            }
                            ed.commit();
                            invalidateForecastLearning(
                                    "archivo importado");
                            onLog(finalResult
                                    + (finalPartial != null
                                            ? " " + finalPartial : ""));
                            if (finalPartial != null) {
                                showMessage("Fusión parcial", finalResult
                                        + "\n\nMotivo: " + finalPartial);
                            } else {
                                toast(finalResult);
                            }
                            refreshStationDropdown();
                            refreshViewer();
                            refreshLive();
                            offerLinkAfterImport(backup);
                        }
                    });
                } catch (final Throwable e) {
                    handler.post(new Runnable() {
                        public void run() {
                            if (destroyed) return;
                            finishArchiveWork();
                            onLog("Fallo al importar la copia: "
                                    + e.getMessage());
                            showMessage("No se pudo importar la copia",
                                    "Motivo: " + e.getMessage());
                            refreshStationDropdown();
                            refreshViewer();
                            refreshLive();
                        }
                    });
                }
            }
        }, "importar-copia").start();
    }

    /** Tras importar en otro movil, ofrecer vincular (v4.3). */
    private void offerLinkAfterImport(Archive.Backup backup) {
        String current = archive.currentStation();
        if (Archive.UNKNOWN_STATION.equals(current)) return;
        String candidate = null;
        for (java.util.Map.Entry<String,
                java.util.Map<Integer, Archive.Series>> e
                : backup.data.entrySet()) {
            String clean = Archive.sanitizeStation(e.getKey());
            int samples = 0;
            for (Archive.Series ser : e.getValue().values()) {
                samples += ser.n;
            }
            if (!clean.equals(current) && samples > 0) {
                if (candidate != null) return; // varias: boton manual
                candidate = clean;
            }
        }
        if (candidate == null) return;
        final String source = candidate;
        new AlertDialog.Builder(this)
                .setTitle("Vincular histórico importado")
                .setMessage("El histórico importado quedó en «"
                        + stationLabel(source) + "» y las lecturas nuevas "
                        + "de esta estación irán a otra serie. ¿Unirlo a "
                        + "la estación actual? No se comparte ni se "
                        + "necesita su dirección Bluetooth.")
                .setNegativeButton("Ahora no", null)
                .setPositiveButton("Vincular",
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        doLinkImported(source);
                    }
                })
                .show();
    }

    private void showLinkImported() {
        if (archiveWorkBusy()) return;
        final String current = archive.currentStation();
        if (Archive.UNKNOWN_STATION.equals(current)) {
            showMessage("Vincular histórico importado",
                    "Primero conecta una vez con tu estación para que "
                            + "sea la estación actual; después podrás "
                            + "unirle el histórico importado.");
            return;
        }
        final List<String> candidates = new ArrayList<String>();
        List<String> labels = new ArrayList<String>();
        for (String st : archive.stations()) {
            if (st.equals(current)) continue;
            int samples = archive.totalSamples(st);
            if (samples == 0) continue;
            candidates.add(st);
            labels.add(stationLabel(st) + " · " + samples + " muestras");
        }
        if (candidates.isEmpty()) {
            showMessage("Vincular histórico importado",
                    "No hay otro histórico importado que vincular a la "
                            + "estación actual.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Vincular a la estación actual")
                .setItems(labels.toArray(new CharSequence[0]),
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        final String source = candidates.get(which);
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Vincular histórico importado")
                                .setMessage("Se unirá «"
                                        + stationLabel(source)
                                        + "» a la estación actual. La "
                                        + "estación de origen solo se "
                                        + "eliminará tras verificar en "
                                        + "disco que todo quedó guardado; "
                                        + "si hay conflictos no se "
                                        + "tocará ninguna serie y se "
                                        + "conservará el origen.")
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("Vincular",
                                        new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface d2,
                                                        int w) {
                                        doLinkImported(source);
                                    }
                                })
                                .show();
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void doLinkImported(final String source) {
        if (archiveWorkBusy()) return;
        final String target = archive.currentStation();
        showArchiveWork("Vinculando el histórico", false);
        new Thread(new Runnable() {
            public void run() {
                Archive.LinkResult r0;
                try {
                    r0 = archive.linkStation(source, target);
                } catch (Throwable e) {
                    r0 = new Archive.LinkResult();
                    r0.error = String.valueOf(e.getMessage());
                }
                final Archive.LinkResult r = r0;
                handler.post(new Runnable() {
                    public void run() {
                        if (destroyed) return;
                        finishArchiveWork();
                        if (r.linked()) {
                            stationNames.remove(source);
                            getSharedPreferences(PREFS, MODE_PRIVATE)
                                    .edit()
                                    .remove("nombre_" + source)
                                    .commit();
                            invalidateForecastLearning(
                                    "histórico vinculado");
                            if (source.equals(viewerStation)) {
                                viewerStation = target;
                            }
                            toast("Histórico vinculado: " + r.added
                                    + " muestras nuevas, " + r.completed
                                    + " completadas"
                                    + (r.extrasPreserved > 0
                                            ? ", " + r.extrasPreserved
                                                    + " fichero(s) "
                                                    + "corrupto(s)/resto(s) "
                                                    + "conservados"
                                            : "")
                                    + " en la estación actual.");
                            onLog("Historico importado vinculado de "
                                    + source + " a " + target);
                        } else {
                            String msg = "No se completó la vinculación. "
                                    + "El histórico de origen se conserva.";
                            if (r.conflicts > 0) {
                                msg += " Hubo " + r.conflicts
                                        + " muestras en conflicto "
                                        + "(manda lo ya guardado).";
                            }
                            if (r.error != null) {
                                msg += " Motivo: " + r.error;
                            }
                            showMessage("Vincular histórico importado",
                                    msg);
                            onLog("Vinculacion no completada de "
                                    + source + " a " + target + ": "
                                    + msg);
                        }
                        refreshStationDropdown();
                        refreshViewer();
                        refreshLive();
                    }
                });
            }
        }, "vincular-historico").start();
    }

    public void onSyncResult(String summary, int nivel) {
        // Hora escrita (verificada o no): el día queda sincronizado.
        // Si no se escribió, no se marca y se reintenta en la
        // siguiente conexión de hoy.
        if (nivel < 2) markDailySynced();
        if (batteryFixActive) {
            batteryFixWaitingDecision = false;
            batteryFixSyncResolved = true;
            batteryFixSyncLevel = nivel;
            batteryFixSyncText = nivel == 2
                    ? "Hora no ajustada (" + summary + ")"
                    : summary;
            afterBatteryFixSync();
        }
        if (!batteryFixActive) {
            // Ajuste manual terminado: 30 s y desconecta.
            scheduleAutoDisconnect(
                    AutoDisconnectPolicy.AFTER_DOWNLOAD_MS,
                    "fin de ajuste manual de hora");
        }
        if (syncResultView != null) {
            syncResultView.setText(summary);
            syncResultView.setTextColor(nivel == 0 ? Color.rgb(105, 220, 160)
                    : nivel == 1 ? Color.rgb(255, 183, 77)
                    : Color.rgb(255, 112, 112));
        }
        registerGreenStatus(summary, nivel);
    }

    public void onSyncConfirmNeeded(String reason) {
        if (batteryFixActive && autoFixIsDaily) {
            // Ajuste diario no posible de forma segura: no bloquear
            // nada ni pedir escribir con ceros; se registra, el día
            // no queda marcado y se reintentará en la próxima
            // conexión de hoy (un intento por conexión).
            batteryFixSyncResolved = true;
            batteryFixSyncLevel = 1;
            batteryFixSyncText = "Hora no ajustada hoy de forma segura ("
                    + reason + "); se reintentará en la próxima conexión";
            onLog("Ajuste diario de hora no posible: " + reason
                    + "; no se escribe a ciegas y el histórico sigue "
                    + "con normalidad");
            afterBatteryFixSync();
            return;
        }
        if (batteryFixActive) {
            // No se escribe a ciegas: conexión mantenida y decisión
            // explícita del usuario.
            batteryFixWaitingDecision = true;
            batteryFixSyncLevel = 1;
            showBatteryFix(autoFixTitle + " (" + batteryFixOffsetText
                    + "): no he podido ajustar la hora de forma segura ("
                    + reason + "). No he escrito nada y mantengo la "
                    + "conexión para que decidas.", 1);
            onLog("Corrección automática: sincronización segura no "
                    + "posible (" + reason + "); conexión mantenida, "
                    + "esperando decisión");
        }
        zerosDialogOpen = true;
        AlertDialog zerosDialog = new AlertDialog.Builder(this)
                .setTitle("No se ha sincronizado la hora")
                .setMessage("No se ha podido leer la configuración actual de "
                        + "la estación (" + reason + "), así que no se ha "
                        + "escrito nada.\n\nLa alternativa es escribir la hora "
                        + "con el resto de campos (fase lunar, longitud, "
                        + "latitud, salida y puesta de sol y luna) a cero, "
                        + "como hacía la app original de Oregon. No está "
                        + "verificado contra la BAR218HG real y podría "
                        + "cambiar otros ajustes de la estación.")
                .setNegativeButton("No escribir",
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                zerosDialogOpen = false;
                                if (batteryFixActive
                                        && batteryFixWaitingDecision) {
                                    batteryFixWaitingDecision = false;
                                    batteryFixSyncResolved = true;
                                    batteryFixSyncLevel = 1;
                                    batteryFixSyncText = "Hora no "
                                            + "ajustada (has elegido no "
                                            + "escribir con ceros)";
                                    onLog("Corrección automática: "
                                            + batteryFixSyncText);
                                    afterBatteryFixSync();
                                }
                                rescheduleDisconnectAfterSyncDecision();
                            }
                        })
                .setPositiveButton("Escribir con ceros igualmente",
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                zerosDialogOpen = false;
                                if (!ble.syncTimeForceZeros()
                                        && batteryFixActive
                                        && batteryFixWaitingDecision) {
                                    batteryFixWaitingDecision = false;
                                    batteryFixSyncResolved = true;
                                    batteryFixSyncLevel = 2;
                                    batteryFixSyncText = "Hora no "
                                            + "ajustada (no se pudo "
                                            + "escribir con ceros: sin "
                                            + "conexión o servicios)";
                                    onLog("Corrección automática: "
                                            + batteryFixSyncText);
                                    afterBatteryFixSync();
                                    rescheduleDisconnectAfterSyncDecision();
                                } else if (!ble.isSyncInProgress()) {
                                    rescheduleDisconnectAfterSyncDecision();
                                }
                            }
                        })
                .setOnCancelListener(
                        new DialogInterface.OnCancelListener() {
                            public void onCancel(DialogInterface d) {
                                zerosDialogOpen = false;
                                // v4.6: cancelar = no escribir; sin
                                // cuelgue de batteryFix.
                                if (batteryFixActive
                                        && batteryFixWaitingDecision) {
                                    batteryFixWaitingDecision = false;
                                    batteryFixSyncResolved = true;
                                    batteryFixSyncLevel = 1;
                                    batteryFixSyncText = "Hora no "
                                            + "ajustada (diálogo "
                                            + "cancelado)";
                                    afterBatteryFixSync();
                                }
                                rescheduleDisconnectAfterSyncDecision();
                            }
                        })
                .show();
        openDialogs.add(zerosDialog);
    }

    /** B6: ninguna salida del dialogo de ceros deja conexion
     *  zombi: se reprograma la desconexion automatica. */
    private void rescheduleDisconnectAfterSyncDecision() {
        if (ble.isConnected() && !queueActive && !historyActive
                && !pendingManualHistory && !batteryFixActive) {
            scheduleAutoDisconnect(
                    AutoDisconnectPolicy.AFTER_DOWNLOAD_MS,
                    "fin de decision de sincronizacion");
        }
    }

    private void startScanFlow() {
        if (!ble.isEnabled()) {
            onLog("Activa el Bluetooth primero");
            return;
        }
        ble.startScan();
        refreshButtons();
    }

    /**
     * v3.19 regla 3: tras Reconectar, el minuto es de inactividad;
     * tocar la pantalla lo reinicia. Con descarga en curso no
     * aplica (manda la regla de 30 s tras descargar).
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN
                && reconnectButtonOrigin && ble != null
                && ble.isConnected() && !queueActive && !historyActive
                && !pendingManualHistory && !batteryFixActive
                && !ble.isSyncInProgress()) {
            scheduleAutoDisconnect(
                    AutoDisconnectPolicy.RECONNECT_IDLE_MS,
                    "reconectar, 1 min sin tocar");
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopIceBlink();
        if (archive != null) archive.flush();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!archiveReady) return;
        // Modo «mientras la app esta abierta»: al volver a primer plano
        // reconectar salvo desconexion manual. El historico automatico
        // sigue siendo solo primera conexion del dia.
        if (permissionsReady && !userDisconnected && !externalActivity
                && (batteryMode == MODE_FOREGROUND
                    || (batteryMode == MODE_OPEN && lastConnectionAt > 0
                        && System.currentTimeMillis() - lastConnectionAt
                                > 15 * 60000))) {
            // «Mientras abierta»: siempre al volver. «Solo al abrir»:
            // al volver tras mas de 15 min, como una nueva apertura.
            reconnectStation();
        }
        refreshBatteryBanner();
    }

    @Override
    protected void onResume() {
        super.onResume();
        externalActivity = false;
        if (!archiveReady) return;
        // v4.6: al volver de activar Bluetooth/permisos, reanudar.
        if (!permissionsReady && hasBothPermissions()
                && ble.hasAdapter() && ble.isEnabled()) {
            afterPermissions();
        } else if (permissionsReady && ble.isEnabled()
                && !ble.isConnected() && !ble.isWantConnected()
                && !ble.isScanning() && !userDisconnected
                && pendingManualHistory) {
            // sigue abajo con la reconexion pendiente
        }
        if (pendingManualHistory && !ble.isConnected()
                && !ble.isWantConnected() && !ble.isScanning()
                && permissionsReady && ble.isEnabled()) {
            userDisconnected = false;
            if (!reconnectStation()) {
                clearPendingManualHistory();
                setHistoryStatus("Todavía no hay una estación "
                        + "conocida a la que reconectar para descargar "
                        + "el histórico.", true);
            }
        }
        refreshBatteryBanner();
        refreshAltitudeButton();
        refreshModeButtons();
        refreshButtons();
        refreshLastDownload();
        // v4.19: al volver con la descarga aún en curso (siguió
        // en segundo plano), la pantalla refleja el estado real.
        if (HistoryDownloadLogic.downloadInProgress(
                queueActive, historyActive)) {
            refreshLive();
            refreshHistoryChips();
        }
        if (iceAlertOn) startIceBlink();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (archive != null) archive.flush();
        // Al salir de la app se suelta la estacion salvo en modo
        // «Mantener conectado». No si es el selector de ficheros o un
        // dialogo del sistema, ni al girar la pantalla. Y desde
        // v4.19 tampoco con una descarga de histórico en curso:
        // minimizar no la corta; el servicio en primer plano
        // sostiene el proceso hasta que la cola termina y la
        // desconexión automática de siempre sigue su curso.
        if (HistoryDownloadLogic.downloadInProgress(
                        queueActive, historyActive)
                && (ble.isConnected() || ble.isWantConnected())) {
            onLog("App en segundo plano: la descarga de histórico "
                    + "sigue hasta terminar");
            return;
        }
        if (HistoryDownloadLogic.disconnectOnStop(
                externalActivity, isChangingConfigurations(),
                batteryMode == MODE_ALWAYS,
                ble.isConnected() || ble.isWantConnected(),
                queueActive, historyActive)) {
            handler.removeCallbacks(autoDisconnect);
            handler.removeCallbacks(autoSyncStart);
            autoSyncActive = false;
            clearPendingManualHistory();
            cancelDownloadQueue("has salido de la app");
            onLog("Saliendo de la app: desconectando para ahorrar "
                    + "bateria de la estacion");
            ble.disconnectForBattery();
        }
    }

    /**
     * Girar el movil (v2.7): el manifiesto declara configChanges para
     * orientacion, asi que la actividad NO se recrea: se conserva la
     * conexion GATT, la pestana, el sensor, el parametro, el rango y
     * el zoom. Solo hay que remediar las graficas con el nuevo ancho.
     */
    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (chart != null) chart.requestLayout();
        if (pressureSpark != null) pressureSpark.requestLayout();
        dismissPopup(editorSeriesPopup);
        dismissPopup(sensorsPopup);
        dismissPopup(stationPopup);
        dismissPopup(rangePopup);
        if (editorOpen && editorListScroll != null) {
            // La lista es flexible (v3.7): solo hay que volver a
            // dejar el punto elegido a la vista con el nuevo alto.
            scrollEditorToSelected();
        }
        refreshLive();
        // Reajustar la tarjeta con el ancho nuevo ya maquetado.
        if (forecastPhrase != null) {
            forecastPhrase.post(new Runnable() {
                public void run() { fitForecastCardText(); }
            });
        }
    }

    /** Estado de la interfaz por si la actividad se recrea por otro motivo. */
    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", currentTab);
        out.putInt("param", viewerParam);
        out.putBooleanArray("canales", viewerChannels.clone());
        out.putInt("rango", viewerRange);
        out.putString("estacion_visor", viewerStation);
        out.putBoolean("dispositivos", devicesVisible);
        out.putInt("canal_descarga", historySelection);
        if (chart != null) out.putDoubleArray("ventana", chart.windowState());
    }

    private void restoreUiState(Bundle saved) {
        if (saved == null) return;
        viewerParam = HistoryUi.indexOrDefault(
                saved.getInt("param", viewerParam), 3, 0);
        boolean[] chans = saved.getBooleanArray("canales");
        if (chans != null && chans.length == viewerChannels.length) {
            System.arraycopy(chans, 0, viewerChannels, 0, chans.length);
        }
        viewerRange = HistoryUi.indexOrDefault(
                saved.getInt("rango", viewerRange), RANGES.length, 1);
        String st = saved.getString("estacion_visor");
        if (st != null && st.length() <= 32) viewerStation = st;
        historySelection = saved.getInt("canal_descarga", historySelection);
        if (historySelection < HistoryUi.ALL || historySelection > 10) {
            historySelection = HistoryUi.ALL;
        }
        setDevicesVisible(saved.getBoolean("dispositivos", devicesVisible));
        if (chart != null) {
            chart.setRange(RANGES[viewerRange]);
            chart.restoreWindow(saved.getDoubleArray("ventana"));
        }
        switchTab(HistoryUi.indexOrDefault(
                saved.getInt("tab", 0), 3, 0));
    }

    protected void onDestroy() {
        destroyed = true;
        // v4.7 (M3): cerrar el flujo SAF fuera del hilo principal
        // y solo si la app termina; si es recreacion, el trabajo
        // global sigue y no se duplica en la nueva Activity.
        if (isFinishing()) {
            archiveWorkCancelled.set(true);
            final java.io.OutputStream stream = archiveWorkStream;
            archiveWorkStream = null;
            if (stream != null) {
                new Thread(new Runnable() {
                    public void run() {
                        try { stream.close(); }
                        catch (Exception ignored) {}
                    }
                }, "cerrar-saf").start();
            }
        }
        if (ble != null) ble.shutdown();
        handler.removeCallbacksAndMessages(null);
        if (archiveWorkDialog != null) {
            archiveWorkDialog.dismiss();
            archiveWorkDialog = null;
        }
        for (AlertDialog d : new ArrayList<AlertDialog>(openDialogs)) {
            try { d.dismiss(); } catch (Exception ignored) {}
        }
        openDialogs.clear();
        if (foreignStationDialog != null) {
            foreignStationDialog.dismiss();
            foreignStationDialog = null;
        }
        dismissPopup(editorSeriesPopup);
        dismissPopup(sensorsPopup);
        dismissPopup(stationPopup);
        dismissPopup(rangePopup);
        if (editorOverlay != null
                && editorOverlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) editorOverlay.getParent())
                    .removeView(editorOverlay);
        }
        editorOverlay = null;
        editorOpen = false;
        stopIceBlink();
        if (archive != null) archive.flush();
        handler.removeCallbacks(historyTimeout);
        handler.removeCallbacks(historyIdle);
        handler.removeCallbacks(autoSyncStart);
        handler.removeCallbacks(autoDisconnect);
        handler.removeCallbacks(pendingManualTimeout);
        handler.removeCallbacks(clockLogTimeout);
        handler.removeCallbacks(hideGreenStatus);
        handler.removeCallbacks(hideEditorGreen);
        handler.removeCallbacks(historyRetry);
        handler.removeCallbacks(historyDrainEnd);
        // v4.19: sin actividad no queda descarga que sostener.
        stopDownloadService();
        super.onDestroy();
    }

    // ---------------- BleManager.Listener ----------------

    public void onLog(String msg) {
        // M5: linea acotada y repetidas consecutivas deduplicadas.
        String capped = HistoryUi.capText(msg, 2000);
        String line = timeFmt.format(new Date()) + " " + capped;
        if (!logLines.isEmpty()) {
            String prev = logLines.get(0);
            String prevMsg = prev.length() > 9
                    ? prev.substring(9) : prev;
            // Quitar contador (xN) previo para comparar.
            prevMsg = prevMsg.replaceAll(" \\(x[0-9]+\\)$", "");
            if (prevMsg.equals(capped)) {
                int n = 2;
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile(" \\(x([0-9]+)\\)$").matcher(prev);
                if (m.find()) n = Integer.parseInt(m.group(1)) + 1;
                logLines.set(0, line + " (x" + n + ")");
                scheduleRefreshDiag();
                return;
            }
        }
        logLines.add(0, line);
        while (logLines.size() > 40) logLines.remove(logLines.size() - 1);
        scheduleRefreshDiag();
    }

    public void onScanChanged() {
        if (destroyed || scanRefreshQueued) return;
        scanRefreshQueued = true;
        handler.postDelayed(new Runnable() {
            public void run() {
                scanRefreshQueued = false;
                if (!destroyed) refreshScanList();
            }
        }, 400);
    }

    private void refreshScanList() {
        refreshButtons();
        List<BleManager.Seen> list = ble.seenSnapshot();
        // Estación primero, luego por RSSI
        java.util.Collections.sort(list, new java.util.Comparator<BleManager.Seen>() {
            public int compare(BleManager.Seen a, BleManager.Seen b) {
                if (a.isStation() != b.isStation()) return a.isStation() ? -1 : 1;
                return b.rssi - a.rssi;
            }
        });
        // v4.6: firma + tope; no recrear 200 botones por anuncio.
        StringBuilder sig = new StringBuilder();
        int shown = Math.min(list.size(), 50);
        for (int i = 0; i < shown; i++) {
            BleManager.Seen s = list.get(i);
            sig.append(s.address).append('|')
                    .append(s.rssi / 5).append(';');
        }
        sig.append(ble.isScanning());
        if (sig.toString().equals(scanSignature)) return;
        scanSignature = sig.toString();
        devicesBox.removeAllViews();
        if (list.isEmpty()) {
            devicesBox.addView(text(ble.isScanning() ? "Buscando..." : "Sin dispositivos",
                    14, false));
            return;
        }
        for (final BleManager.Seen s : list.subList(0, shown)) {
            String label = (s.name != null ? s.name : "(sin nombre)")
                    + "  " + s.rssi + " dBm\n" + s.address
                    + (s.isPairing() ? "   ★ ESTACIÓN (emparejamiento)"
                       : s.isStation() ? "   ★ ESTACIÓN" : "");
            Button b = button(label, new View.OnClickListener() {
                public void onClick(View v) {
                    if (s.isStation()) {
                        // No se guarda todavia: solo cuando se confirme
                        // el servicio BAR218HG al descubrir servicios.
                        pendingCandidateAddress = s.address;
                        pendingCandidateName = s.name;
                        ble.connect(s.address, s.name);
                    } else {
                        new AlertDialog.Builder(MainActivity.this)
                            .setTitle("¿Seguro que es tu estación?")
                            .setMessage("«" + (s.name != null ? s.name
                                    : "(sin nombre)")
                                + "» no parece una BAR218HG. Si conectas, "
                                + "solo se guardará como estación conocida "
                                + "si al conectar expone el servicio de la "
                                + "estación; si no, no se guardará nada.")
                            .setPositiveButton("Conectar",
                                new android.content.DialogInterface
                                        .OnClickListener() {
                                    public void onClick(
                                            android.content.DialogInterface d,
                                            int w) {
                                        pendingCandidateAddress = s.address;
                                        pendingCandidateName = s.name;
                                        ble.connect(s.address, s.name);
                                    }
                                })
                            .setNegativeButton("Cancelar", null)
                            .show();
                    }
                }
            });
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setTextSize(15);
            // Etiqueta de dos líneas (nombre y dirección): que no
            // quede cortada la segunda.
            b.setSingleLine(false);
            b.setEllipsize(null);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(4), 0, dp(4));
            b.setLayoutParams(lp);
            if (s.isStation()) {
                b.setBackground(rounded(Color.rgb(24, 58, 44),
                        Color.rgb(105, 220, 160), 14));
                b.setTextColor(Color.rgb(190, 245, 215));
            } else {
                b.setBackground(rounded(CARD, Color.argb(70, 100, 149, 237), 14));
                b.setTextColor(MUTED);
                b.setTypeface(Typeface.DEFAULT);
            }
            devicesBox.addView(b);
        }
    }

    public void onConnectionChanged(String status) {
        statusView.setText(status);
        if (ble.isConnected()) setDevicesVisible(false);
        if (ble.isConnected() && !wasConnected) {
            state.reset(); // v4.4: nada de la sesion anterior
            connectedAtMs = System.currentTimeMillis();
            autoSyncDone = false;
            autoHistorySkippedToday = false;
            batteryHistoryForced = false;
            keepThisSession = false; // v3.19: ni la manual mantiene
            mergedThisConnection.clear();
            connHistoryNew = 0;
            connHistoryConflicts = 0;
            connHistoryCompleted = 0;
            // v3.1: anotar la hora de la estación en diagnóstico
            // (sin bloquear la descarga de histórico).
            beginClockLog();
            if (!queueActive && !historyActive) {
                setHistoryStatus(pendingManualHistory
                        ? "Conectado. Comprobando la hora y los datos "
                          + "necesarios; el histórico forzado se "
                          + "descargará sin otro toque."
                        : dailyHistoryAttemptedToday()
                        ? "Conectado. Datos en vivo; el histórico ya "
                          + "se intentó hoy y no se repetirá solo. "
                          + "Pulsa el botón para forzarlo."
                        : "Conectado. Primera conexión del día: el "
                          + "histórico se descargará solo en unos "
                          + "segundos; verás el progreso y el "
                          + "resultado aquí.", false);
            }
            refreshHistoryChips();
            // Dar unos segundos a que lleguen device info y datos en
            // vivo antes de decidir que canales descargar.
            handler.removeCallbacks(autoSyncStart);
            handler.postDelayed(autoSyncStart, 4000);
            // v3.19: temporizador provisional. Si viene descarga
            // (manual pendiente) no se pone: irá al terminarla.
            // Si la automática arranca, startDownloadQueue lo
            // cancela; si hay ajuste de hora, startBatteryFix.
            long provisional = AutoDisconnectPolicy.delayOnConnect(
                    reconnectButtonOrigin, pendingManualHistory);
            if (provisional > 0) {
                scheduleAutoDisconnect(provisional,
                        reconnectButtonOrigin
                                ? "reconectar, 1 min sin tocar"
                                : "30 s desde conectar si no descarga");
            }
        }
        if (!ble.isConnected() && wasConnected) {
            markLastConnection();
            handler.removeCallbacks(autoSyncStart);
            handler.removeCallbacks(clockLogTimeout);
            handler.removeCallbacks(autoDisconnect);
            autoSyncActive = false;
            historyDraining = false;
            handler.removeCallbacks(historyDrainEnd);
            cancelDownloadQueue("se perdió la conexión con la estación");
            if (batteryFixActive) {
                onLog("Corrección automática interrumpida por la "
                        + "desconexión");
                batteryFixActive = false;
                batteryFixSyncPending = false;
                batteryFixWaitingDecision = false;
                batteryFixDeferHistory = false;
            }
            batteryHistoryForced = false;
            deferHistoryForClock = false;
            reconnectButtonOrigin = false;
            if (pendingManualHistory) {
                setHistoryStatus("Reconectando con la estación "
                        + "conocida para descargar el histórico "
                        + "forzado; al conectar descargará sin otro "
                        + "toque.", false);
                refreshHistoryChips();
                refreshLastDownload();
            }
        }
        wasConnected = ble.isConnected();
        refreshButtons();
        refreshBatteryBanner();
        refreshDiag();
    }

    public void onServicesDiscovered(String dump) {
        servicesDump = dump;
        refreshDiag();
    }

    /** Dispositivo elegido en la lista, aun sin guardar: solo pasa a
     *  estacion conocida si expone el servicio BAR218HG. */
    private String pendingCandidateAddress;
    private String pendingCandidateName;

    public void onStationValidated(String address, String name,
                                   boolean isStation) {
        if (address == null
                || !address.equals(pendingCandidateAddress)) return;
        String candidateName = pendingCandidateName;
        pendingCandidateAddress = null;
        pendingCandidateName = null;
        if (isStation) {
            String knownHash = prefString(getSharedPreferences(
                    PREFS, MODE_PRIVATE), KEY_ADDR_HASH, null, 128);
            String salt = prefString(getSharedPreferences(
                    PREFS, MODE_PRIVATE), KEY_SALT, null, 128);
            String newHash = HistoryUi.validSalt(salt)
                    ? BleManager.addressHash(salt, address) : null;
            if (!HistoryUi.validHash(knownHash)) knownHash = null;
            if (knownHash != null && newHash != null
                    && !knownHash.equals(newHash)) {
                // v4.6: estacion ajena no sobrescribe la identidad
                // sin confirmacion; hasta decidir no se descarga
                // en el archivo de la conocida.
                pendingForeignAddr = address;
                pendingForeignName = candidateName != null
                        ? candidateName : name;
                ble.setIdentityBlocked(true);
                if (queueActive || historyActive) {
                    cancelDownloadQueue("estación ajena pendiente "
                            + "de decisión");
                }
                handler.removeCallbacks(autoSyncStart);
                handler.removeCallbacks(clockLogTimeout);
                final String addr = address;
                final String nm = pendingForeignName;
                foreignStationDialog = new AlertDialog.Builder(this)
                        .setTitle("Otra estación distinta")
                        .setMessage("Esta BAR218HG no es la estación "
                                + "conocida. ¿La guardo como tu "
                                + "estación (su histórico irá a su "
                                + "propia serie) o desconecto sin "
                                + "guardar nada?")
                        .setPositiveButton("Es mi estación",
                                new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d,
                                                int w) {
                                pendingForeignAddr = null;
                                ble.setIdentityBlocked(false);
                                storeStationIdentity(addr, nm);
                                clockLogged = false;
                                beginClockLog();
                                onLog("Estación distinta aceptada "
                                        + "por el usuario");
                                handler.removeCallbacks(autoSyncStart);
                                handler.postDelayed(autoSyncStart,
                                        1000);
                            }
                        })
                        .setNegativeButton("Desconectar",
                                new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d,
                                                int w) {
                                pendingForeignAddr = null;
                                ble.forgetTargetIf(addr);
                                clearPendingManualHistory();
                                ble.disconnect();
                                toast("Estación ajena desconectada; "
                                        + "identidad sin cambiar.");
                            }
                        })
                        .setOnCancelListener(
                                new DialogInterface.OnCancelListener() {
                            public void onCancel(DialogInterface d) {
                                pendingForeignAddr = null;
                                ble.forgetTargetIf(addr);
                                clearPendingManualHistory();
                                ble.disconnect();
                            }
                        })
                        .show();
                openDialogs.add(foreignStationDialog);
                return;
            }
            storeStationIdentity(address,
                    candidateName != null ? candidateName : name);
            onLog("Estación confirmada (servicio BAR218HG): guardada "
                    + "como estación conocida");
        } else {
            onLog("El dispositivo elegido no expone el servicio "
                    + "BAR218HG: no se guarda como estación conocida");
            toast("Ese dispositivo no es una BAR218HG: no se ha "
                    + "guardado como estación conocida.");
        }
    }

    public void onWriteDone(String what, boolean ok) {
        // El registro ya lo hace BleManager
    }

    public void onHistoryWriteDone(int dataType, boolean ok,
                                   long atMs) {
        if (destroyed) return;
        if (!historyActive) return;
        historyWriteAtMs = atMs;
        if (ok) {
            historyWriteProven = true;
            unprovenRetries = 0;
            if (assembler != null) {
                assembler.setCommandAnchor(dataType, atMs);
            }
            // Primera escritura probada de una cola que cuenta
            // para el diario: ahi se marca el intento (v4.6).
            if (queueCountsForDaily && queueStationKey == null) {
                markDailyHistoryAttempt(queueOrigin);
            }
            handler.removeCallbacks(historyTimeout);
            handler.postDelayed(historyTimeout, 75000);
            handler.removeCallbacks(historyIdle);
            handler.postDelayed(historyIdle, 15000);
        } else {
            historyWriteProven = false;
            // Sin escritura no se quema intento: reintento corto
            // sin incrementar (finishHistory solo incrementa con
            // escritura probada).
            handler.removeCallbacks(historyIdle);
            handler.postDelayed(historyIdle, 3000);
        }
    }

    public void onFrame(UUID uuid, byte[] data) {
        if (uuid.equals(Protocol.SETTINGS) && !clockLogged
                && ble.isConnected()) {
            // Indicación SETTINGS de esta conexión: anotar ya la
            // hora sin esperar al timeout de 6 s (v3.1).
            logStationClock();
        }
        rawFrames.add(0, timeFmt.format(new Date()) + " " + Protocol.shortUuid(uuid)
                + " " + Protocol.hexDiagnostic(uuid, data));
        while (rawFrames.size() > 30) rawFrames.remove(rawFrames.size() - 1);
        if (uuid.equals(Protocol.COMMAND) || uuid.equals(Protocol.LOGGER)) {
            // v3.12: durante la rafaga no reconstruir En vivo ni
            // Diagnostico por cada trama; la traza GATT ya la guarda.
            return;
        }

        if (uuid.equals(Protocol.MODEL)) state.model = BleManager.asString(data);
        else if (uuid.equals(Protocol.FIRMWARE)) state.firmware = BleManager.asString(data);
        else if (uuid.equals(Protocol.HARDWARE)) state.hardware = BleManager.asString(data);
        else if (uuid.equals(Protocol.MANUFACTURER)) state.manufacturer = BleManager.asString(data);
        else state.onFrame(uuid, data);
        // v3.2: lo instantáneo solo se muestra en En vivo; no se
        // archiva. El archivo se alimenta solo del histórico horario
        // guardado en la memoria de la estación.

        if (uuid.equals(Protocol.DEVICE_INFO)) {
            refreshHistoryChips();
        }
        // v4.6: coalescer; nada O(archivo) por trama en UI.
        scheduleRefreshLive();
        scheduleRefreshDiag();
    }

    private void scheduleRefreshLive() {
        if (refreshLiveQueued || destroyed) return;
        refreshLiveQueued = true;
        handler.postDelayed(new Runnable() {
            public void run() {
                refreshLiveQueued = false;
                if (!destroyed) refreshLive();
            }
        }, 250);
    }

    private void scheduleRefreshDiag() {
        if (refreshDiagQueued || destroyed) return;
        refreshDiagQueued = true;
        handler.postDelayed(new Runnable() {
            public void run() {
                refreshDiagQueued = false;
                if (!destroyed) refreshDiag();
            }
        }, 1000);
    }

    private static String ageText(long atMs) {
        if (atMs <= 0) return "sin datos recientes";
        long min = Math.max(0,
                (System.currentTimeMillis() - atMs) / 60000L);
        if (min < 1) return "ahora";
        if (min < 60) return "hace " + min + " min";
        if (min < 1440) return "hace " + (min / 60) + " h "
                + (min % 60) + " min";
        return "hace " + (min / 1440) + " d";
    }

    // ---------------- Datos en vivo ----------------

    private String fmt(float v, String unit) {
        if (Float.isNaN(v)) return "—";
        return String.format(Locale.ROOT, "%.1f", v).replace('.', ',') + " " + unit;
    }

    private LinearLayout sensorCard() {
        return card();
    }

    private LinearLayout iconRow(int iconKind, String value, int sp, boolean bold) {
        LinearLayout r = row();
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(new IconView(this, iconKind, 34));
        TextView t = text(value, sp, bold);
        t.setPadding(dp(10), 0, 0, 0);
        // v3.21: una línea con auto-ajuste acotado; «-40,0 °C» o
        // «100,0 % HR» ya no parten la unidad a otra línea.
        t.setSingleLine(true);
        t.setEllipsize(null);
        t.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        t.setAutoSizeTextTypeUniformWithConfiguration(
                14, sp, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        r.addView(t);
        return r;
    }


    // ---------- Previsión calculada v3.17 (solo esta tarjeta) ----------

    /** Canal Exterior: el nombrado así; si no, el canal 1. */
    private int exteriorChannel() {
        for (int ch = 1; ch <= 11; ch++) {
            String n = sensorNames.get(ch);
            if (n != null && n.trim().equalsIgnoreCase("Exterior")) {
                return ch;
            }
        }
        return 1;
    }

    /**
     * Series alineadas presión + Exterior desde el archivo.
     * Con live=true añade la medida actual si es reciente, para
     * calcular la previsión al conectar con el último histórico.
     */
    private ForecastModel.SeriesData forecastSeries(boolean live) {
        // v4.7 (L3/L6): con cache valida nunca se reconstruye el
        // archivo entero por refresco, tampoco cuando la presion
        // en vivo ya no es fresca (antes ese caso caia a la
        // reconstruccion O(archivo) en cada refresco). El punto
        // en vivo va en el hueco extra de los arrays cacheados,
        // sin copiar la serie; caducado >15 min o sensorStale =
        // sin dato reciente.
        String key = archive.currentStation() + "|" + exteriorChannel()
                + "|" + altitudeApp;
        long gen = Archive.dataGeneration();
        boolean cacheValid = forecastCache != null
                && key.equals(forecastCacheKey)
                && gen == forecastCacheGen;
        if (cacheValid) {
            if (!live) return forecastCache;
            long now = System.currentTimeMillis();
            StationState.Slot ext = state.slots[exteriorChannel()];
            boolean pressureFresh = ble.isConnected()
                    && state.pressureRecent(now);
            if (!pressureFresh) return forecastCache;
            ForecastModel.SeriesData base = forecastCache;
            ForecastModel.SeriesData d =
                    new ForecastModel.SeriesData();
            d.tMin = base.tMin;
            d.sea = base.sea;
            d.home = base.home;
            d.temp = base.temp;
            d.hum = base.hum;
            int i = base.n;
            d.n = i + 1;
            d.tMin[i] = now / 60000L;
            d.home[i] = state.pressure;
            float sl = seaLevel(state.pressure, ext.temp);
            d.sea[i] = Float.isNaN(sl) ? Double.NaN : sl;
            if (state.sensorRecent(exteriorChannel(), now)) {
                d.temp[i] = ext.temp;
                d.hum[i] = ext.hum;
            } else {
                d.temp[i] = Double.NaN;
                d.hum[i] = Double.NaN;
            }
            return d;
        }
        Archive.Series ps = archive.view(archive.currentStation(),
                Archive.SERIES_PRESSURE);
        Archive.Series es = archive.view(archive.currentStation(),
                exteriorChannel());
        float[] sea = pressureValues(ps, true);
        float[] home = pressureValues(ps, false);
        java.util.TreeMap<Long, double[]> map =
                new java.util.TreeMap<Long, double[]>();
        for (int i = 0; i < ps.n; i++) {
            double[] v = new double[]{Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN};
            v[0] = sea[i]; v[1] = home[i];
            map.put(ps.tMin[i], v);
        }
        for (int i = 0; i < es.n; i++) {
            double[] v = map.get(es.tMin[i]);
            if (v == null) {
                v = new double[]{Double.NaN, Double.NaN,
                        Double.NaN, Double.NaN};
                map.put(es.tMin[i], v);
            }
            v[2] = es.a[i] == Archive.NO_TEMP
                    ? Double.NaN : es.a[i] / 10.0;
            v[3] = es.b[i] == Archive.NO_HUM
                    ? Double.NaN : es.b[i];
        }
        ForecastModel.SeriesData d = new ForecastModel.SeriesData();
        d.n = map.size();
        // Hueco extra para el punto en vivo sin copiar (L3).
        d.tMin = new long[d.n + 1];
        d.sea = new double[d.n + 1];
        d.home = new double[d.n + 1];
        d.temp = new double[d.n + 1];
        d.hum = new double[d.n + 1];
        int i = 0;
        for (java.util.Map.Entry<Long, double[]> e : map.entrySet()) {
            d.tMin[i] = e.getKey();
            d.sea[i] = e.getValue()[0];
            d.home[i] = e.getValue()[1];
            d.temp[i] = e.getValue()[2];
            d.hum[i] = e.getValue()[3];
            i++;
        }
        forecastCache = d;
        forecastCacheKey = key;
        forecastCacheGen = gen;
        return live ? forecastSeries(true) : d;
    }

    private void invalidateForecastLearning(String why) {
        // v4.6: altitud/canal Exterior/archivo nuevo invalidan lo
        // aprendido con otro criterio.
        String station = archive.currentStation();
        forecastLearning = new ForecastModel.Learning();
        forecastLearningStation = station;
        forecastTrainedThrough = -1;
        forecastCache = null;
        forecastCacheKey = "";
        // B1: la prevision estable tambien es por estacion y
        // con el mismo criterio: fuera, y el suavizado en vivo.
        forecastStabilizer = new ForecastStabilizer();
        forecastStabilizerStation = station;
        liveSmoother.reset();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .remove("prevision_aprendizaje_" + station)
                .remove("prevision_estable_" + station)
                .remove("prevision_estable").commit();
        onLog("Previsión: aprendizaje invalidado (" + why + ")");
    }

    private void updateForecastCard() {
        String station = archive.currentStation();
        if (forecastLearning == null
                || !station.equals(forecastLearningStation)) {
            forecastLearningStation = station;
            forecastTrainedThrough = -1;
            forecastLearning = ForecastModel.Learning.decode(
                    prefString(getSharedPreferences(PREFS,
                            MODE_PRIVATE),
                            "prevision_aprendizaje_" + station,
                            null, 4096));
        }
        // Aprendizaje retrospectivo al descargar histórico: cada
        // conexión (1-2/día) aporta ~24 casos sin fuga de futuro.
        ForecastModel.SeriesData archiveData = forecastSeries(false);
        long lastArchive = archiveData.n > 0
                ? archiveData.tMin[archiveData.n - 1] : -1;
        if (lastArchive != forecastTrainedThrough) {
            forecastTrainedThrough = lastArchive;
            long before = forecastLearning.processedThroughMin;
            forecastLearning.trainRetrospective(archiveData, 1500,
                    System.currentTimeMillis() / 60000L);
            if (forecastLearning.processedThroughMin != before) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString("prevision_aprendizaje_"
                                        + station,
                                forecastLearning.encode())
                        .commit();
            }
        }
        ForecastModel.SeriesData data = forecastSeries(true);
        long nowMs = System.currentTimeMillis();
        long nowMin = nowMs / 60000L;
        ForecastModel.Input in = ForecastModel.inputAt(data, nowMin);
        // v4.8: si el dato propio no da, la de la estación
        // (icono de la consola de la trama de presión).
        in.allowStationFallback = true;
        if (ble.isConnected() && state.pressureRecent(nowMs)) {
            in.stationForecast = state.forecast;
            in.stationForecastAgeMin =
                    (nowMs - state.pressureAt) / 60000L;
        }
        smoothLiveInput(in, nowMs, station);
        ForecastModel.Output raw =
                ForecastModel.predict(in, forecastLearning);
        // B1: estabilizador por estacion, como el aprendizaje;
        // el global mezclaba la prevision de una estacion con
        // la de otra al cambiar. La clave global vieja se retira.
        if (forecastStabilizer == null
                || !station.equals(forecastStabilizerStation)) {
            forecastStabilizerStation = station;
            forecastStabilizer = ForecastStabilizer.decode(
                    prefString(getSharedPreferences(PREFS,
                            MODE_PRIVATE),
                            "prevision_estable_" + station,
                            null, 1024));
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .remove("prevision_estable").apply();
        }
        boolean forceForecast = forecastForceAfterHistory;
        forecastForceAfterHistory = false;
        ForecastModel.Output out = forceForecast
                ? forecastStabilizer.forceUpdate(raw, nowMs)
                : forecastStabilizer.update(raw, nowMs);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("prevision_estable_" + station,
                        forecastStabilizer.encode()).apply();
        forecastIcon.setForecast(out.icon);
        forecastPhrase.setText(UiTextLogic.keepUnitsTogether(out.phrase));
        forecastSub.setText(UiTextLogic.keepUnitsTogether(out.subphrase));
        long ageMin = Math.max(in.extAgeMin, in.pressureAgeMin);
        forecastConfidence.setText(UiTextLogic.forecastConfidence(
                out.confidenceLabel, out.confidence, ageMin,
                out.held, out.heldAgeMin));
        // Hielo solo con Exterior reciente de verdad (v4.6).
        StationState.Slot extSlot = state.slots[exteriorChannel()];
        boolean extRecent = ble.isConnected()
                && state.sensorRecent(exteriorChannel(),
                        System.currentTimeMillis());
        updateIceAlert(extRecent ? extSlot.temp : Double.NaN,
                extRecent ? ForecastModel.dewPoint(extSlot.temp,
                        extSlot.hum) : Double.NaN);
        for (int i = 0; i < forecastReasons.length; i++) {
            forecastReasons[i].setText(i < out.reasons.size()
                    ? UiTextLogic.keepUnitsTogether(out.reasons.get(i)) : "");
            forecastReasons[i].setVisibility(
                    i < out.reasons.size() ? View.VISIBLE : View.GONE);
        }
        fitForecastCardText();
    }

    /**
     * v4.8/B1: suaviza el dato en vivo que entra en la
     * prevision (EMA 10 min), por estacion y por campo solo si
     * ese campo es reciente de verdad. Un dato caducado no se
     * reinyecta como fresco: manda el de archivo con su edad.
     */
    private void smoothLiveInput(ForecastModel.Input in,
                                 long nowMs, String station) {
        boolean extFresh = ble.isConnected()
                && state.sensorRecent(exteriorChannel(), nowMs);
        boolean pressureFresh = ble.isConnected()
                && state.pressureRecent(nowMs);
        liveSmoother.apply(in, nowMs, station, extFresh,
                pressureFresh);
    }

    /** Alerta de hielo: banda parpadeante solo con condiciones. */
    private void updateIceAlert(double extTemp, double dew) {
        boolean was = iceAlertOn;
        iceAlertOn = IceAlert.active(iceAlertOn, extTemp, dew);
        if (!iceAlertOn) {
            stopIceBlink();
            iceAlertBanner.setVisibility(View.GONE);
            return;
        }
        iceAlertReason.setText(IceAlert.reason(was, extTemp, dew));
        iceAlertBanner.setVisibility(View.VISIBLE);
        startIceBlink();
    }

    private void startIceBlink() {
        if (iceAlertBlinking || iceAlertBanner == null) return;
        AlphaAnimation blink = new AlphaAnimation(1f, 0.35f);
        blink.setDuration(700);
        blink.setRepeatMode(Animation.REVERSE);
        blink.setRepeatCount(Animation.INFINITE);
        iceAlertBanner.startAnimation(blink);
        iceAlertBlinking = true;
    }

    private void stopIceBlink() {
        if (iceAlertBanner != null) iceAlertBanner.clearAnimation();
        iceAlertBlinking = false;
    }

    /**
     * Auto-ajuste de la tarjeta de previsión: mide cada línea
     * con el Paint real contra el ancho ya maquetado y encoge
     * la letra lo justo para que quepa en una línea dentro de
     * los márgenes (1080 px incluidos). Si aún no hay ancho,
     * se repite tras el maquetado. Nunca corta por la derecha.
     */
    private void fitForecastCardText() {
        fitForecastLine(forecastPhrase, 22f, 13f);
        fitForecastLine(forecastSub, 18f, 12f);
        fitForecastLine(forecastConfidence, 16f, 10f);
        for (TextView reason : forecastReasons) {
            fitForecastLine(reason, 14f, 10.5f);
        }
    }

    private void fitForecastLine(final TextView tv,
                                 final float baseSp,
                                 final float minSp) {
        fitForecastLine(tv, baseSp, minSp, 0);
    }

    private void fitForecastLine(final TextView tv,
                                 final float baseSp,
                                 final float minSp,
                                 final int attempt) {
        if (tv == null || tv.getText() == null
                || tv.getText().length() == 0) return;
        // M6: En vivo oculto no repostea en bucle; al volver a la
        // pestaña refreshLive vuelve a ajustar. Maximo 3 posts.
        if (currentTab != 0 || destroyed) return;
        int available = tv.getWidth() - tv.getPaddingLeft()
                - tv.getPaddingRight();
        if (available <= 0) {
            // v4.16: no rendirse a los 3 posts; esperar a que
            // el maquetado de ancho real (hasta ~1 s).
            if (attempt >= 60) return;
            tv.postOnAnimation(new Runnable() {
                public void run() {
                    fitForecastLine(tv, baseSp, minSp, attempt + 1);
                }
            });
            return;
        }
        float scaled = getResources().getDisplayMetrics().scaledDensity;
        float basePx = baseSp * scaled;
        android.graphics.Paint paint =
                new android.graphics.Paint(tv.getPaint());
        paint.setTextSize(basePx);
        // v4.15: medir por linea (la confianza lleva dos: el
        // porcentaje y «Ultima prevision de hace X»); medir el
        // bloque entero encogia la letra sin necesidad.
        float width = 0;
        for (String line : tv.getText().toString().split("\n", -1)) {
            width = Math.max(width, paint.measureText(line));
        }
        float px = basePx;
        if (width > available) {
            // Margen de seguridad: que no envuelva por un pelo.
            px = Math.max(minSp * scaled,
                    basePx * (available - dp(2)) / width);
        }
        if (Math.abs(tv.getTextSize() - px) > 0.5f) {
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
            tv.requestLayout();
        }
    }

    private StationState.Slot copySlot(StationState.Slot s) {
        StationState.Slot c = new StationState.Slot();
        c.temp = s.temp; c.hum = s.hum;
        c.tMin = s.tMin; c.tMax = s.tMax;
        c.hMin = s.hMin; c.hMax = s.hMax;
        c.updatedAt = s.updatedAt;
        return c;
    }


    /** Clave de bateria persistida, por estacion (sin direccion). */
    private static String batteryPrefKey(String station) {
        String safe = station == null ? "" : station.replaceAll(
                "[^A-Za-z0-9_-]", "_");
        if (safe.length() > 40) safe = safe.substring(0, 40);
        return "bateria_sensor_" + safe;
    }

    /** Recupera el ultimo estado conocido al abrir/cambiar. */
    private void loadPersistedBattery(String station) {
        String saved = prefString(
                getSharedPreferences(PREFS, MODE_PRIVATE),
                batteryPrefKey(station), null, 32);
        int[] masks = UiTextLogic.decodeBattery(saved);
        for (int i = 1; i <= 10; i++) {
            lastBatteryKnown[i] = (masks[0] & (1 << (i - 1))) != 0;
            lastBatteryLow[i] = (masks[1] & (1 << (i - 1))) != 0;
        }
        // v4.18: bateria de la base, indice 0 (Interior).
        lastBatteryKnown[0] =
                (masks[0] & UiTextLogic.BATTERY_BASE_BIT) != 0;
        lastBatteryLow[0] =
                (masks[1] & UiTextLogic.BATTERY_BASE_BIT) != 0;
    }

    /** Guarda el estado recien recibido para la proxima apertura. */
    private void persistBattery(String station) {
        int known = 0;
        int low = 0;
        for (int i = 1; i <= 10; i++) {
            if (lastBatteryKnown[i]) known |= 1 << (i - 1);
            if (lastBatteryKnown[i] && lastBatteryLow[i]) {
                low |= 1 << (i - 1);
            }
        }
        if (lastBatteryKnown[0]) {
            known |= UiTextLogic.BATTERY_BASE_BIT;
            if (lastBatteryLow[0]) {
                low |= UiTextLogic.BATTERY_BASE_BIT;
            }
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(batteryPrefKey(station),
                        UiTextLogic.encodeBattery(known, low))
                .apply();
    }

    /** Clave de min/max persistidos, por estacion y canal. */
    private static String minMaxPrefKey(String station, int ch) {
        String safe = station == null ? "" : station.replaceAll(
                "[^A-Za-z0-9_-]", "_");
        if (safe.length() > 40) safe = safe.substring(0, 40);
        return "minmax_sensor_" + safe + "_" + ch;
    }

    /** Restaura los ultimos min/max conocidos en la siembra. */
    private void loadPersistedMinMax(String station, int ch,
                                     StationState.Slot c) {
        String saved = prefString(
                getSharedPreferences(PREFS, MODE_PRIVATE),
                minMaxPrefKey(station, ch), null, 64);
        float[] mm = UiTextLogic.decodeMinMax(saved);
        c.tMin = mm[0]; c.tMax = mm[1];
        c.hMin = mm[2]; c.hMax = mm[3];
        lastMinMaxSaved[ch] = saved;
    }

    /** Guarda los min/max recien recibidos, solo si cambian. */
    private void persistMinMax(String station, int ch,
                               StationState.Slot s) {
        if (Float.isNaN(s.tMin) && Float.isNaN(s.tMax)
                && Float.isNaN(s.hMin) && Float.isNaN(s.hMax)) {
            return;
        }
        String enc = UiTextLogic.encodeMinMax(
                s.tMin, s.tMax, s.hMin, s.hMax);
        if (enc.equals(lastMinMaxSaved[ch])) return;
        lastMinMaxSaved[ch] = enc;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(minMaxPrefKey(station, ch), enc)
                .apply();
    }

    /** Siembra el ultimo valor desde el archivo (arranque en frio). */
    private void seedLastShownFromArchive() {
        String station = archive.currentStation();
        if (!station.equals(lastShownStation)) {
            lastShownStation = station;
            java.util.Arrays.fill(lastShown, null);
            java.util.Arrays.fill(lastRegistered, false);
            java.util.Arrays.fill(lastBatteryLow, false);
            java.util.Arrays.fill(lastBatteryKnown, false);
            lastDeviceInfoAt = 0;
            java.util.Arrays.fill(lastMinMaxSaved, null);
            loadPersistedBattery(station);
        }
        for (int i = 0; i < lastShown.length; i++) {
            if (lastShown[i] != null && lastShown[i].hasData()) continue;
            if (sensorNames.containsKey(i)) lastRegistered[i] = true;
            Archive.Series ser = archive.view(station, i);
            if (ser == null || ser.n == 0) continue;
            int at = ser.n - 1;
            StationState.Slot c = new StationState.Slot();
            c.temp = ser.a[at] == Archive.NO_TEMP
                    ? Float.NaN : ser.a[at] / 10f;
            c.hum = ser.b[at] == Archive.NO_HUM
                    ? Float.NaN : ser.b[at];
            c.updatedAt = ser.tMin[at] * 60000L;
            loadPersistedMinMax(station, i, c);
            if (c.hasData()) {
                lastShown[i] = c;
                lastRegistered[i] = true;
            }
        }
    }

    private void refreshLive() {
        if (archiveWorkActive) return; // no esperar el cerrojo
        // v3.17: previsión calculada, no el código de la estación
        updateForecastCard();

        // Grafica de presion 24 h (azul aciano), ventana cacheada:
        // nada O(archivo) por refresco (L3).
        String sKey = archive.currentStation() + "|"
                + Archive.dataGeneration() + "|"
                + (System.currentTimeMillis() / 3600000L);
        if (!sKey.equals(sparkKey)) {
            sparkKey = sKey;
            Archive.Series ps = archive.view(
                    archive.currentStation(),
                    Archive.SERIES_PRESSURE);
            long startMin = System.currentTimeMillis() / 60000L
                    - 1440;
            int from = java.util.Arrays.binarySearch(ps.tMin, 0,
                    ps.n, startMin);
            if (from < 0) from = -from - 1;
            sparkN = Math.max(0, ps.n - from);
            sparkT = new long[Math.max(1, sparkN)];
            sparkV = new float[Math.max(1, sparkN)];
            for (int i = 0; i < sparkN; i++) {
                sparkT[i] = ps.tMin[from + i];
                sparkV[i] = ps.a[from + i] == Archive.NO_PRESSURE
                        ? Float.NaN : ps.a[from + i] / 10f;
            }
        }
        pressureSpark.setData(sparkT, sparkV, sparkN);

        seedLastShownFromArchive();
        if (state.deviceInfoAt > 0
                && state.deviceInfoAt != lastDeviceInfoAt) {
            lastDeviceInfoAt = state.deviceInfoAt;
            for (int i = 1; i <= 10; i++) {
                if (state.sensorRegistered(i)) lastRegistered[i] = true;
                lastBatteryKnown[i] = true;
                lastBatteryLow[i] = state.sensorBatteryLow(i);
            }
            lastBatteryKnown[0] = true;
            lastBatteryLow[0] = state.mainBatteryLow();
            persistBattery(archive.currentStation());
        }
        liveBox.removeAllViews();
        boolean any = false;
        for (int i = 0; i < state.slots.length; i++) {
            StationState.Slot live = state.slots[i];
            if (live.hasData()) {
                lastShown[i] = copySlot(live);
                persistMinMax(archive.currentStation(), i, live);
            }
            StationState.Slot s = live.hasData() ? live : lastShown[i];
            boolean registered = i == 0 || state.sensorRegistered(i)
                    || lastRegistered[i];
            if (s == null || (!s.hasData() && !registered)) continue;
            if (!s.hasData()) s = new StationState.Slot();
            any = true;
            LinearLayout card = sensorCard();
            final int cardCh = i;
            card.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { openHistoryFor(cardCh, 0); }
            });
            LinearLayout head = row();
            head.setGravity(Gravity.CENTER_VERTICAL);
            final int chIdx = i;
            TextView name = text(channelName(i), 18, true);
            name.setTextColor(PALETTE[i]);
            // Nombre largo: envuelve dentro de su hueco y no empuja
            // el ✎ ni el aviso de batería fuera de la tarjeta.
            // v4.10: el nombre nunca se parte en dos lineas
            // («Exteri/or») al aparecer el aviso de edad.
            name.setSingleLine(true);
            name.setEllipsize(null);
            name.setAutoSizeTextTypeUniformWithConfiguration(
                    11, 18, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            name.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(name);
            TextView edit = text("  ✎", 16, false);
            edit.setTextColor(FAINT);
            edit.setPadding(dp(6), dp(2), dp(10), dp(2));
            edit.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { renameSensor(chIdx); }
            });
            head.addView(edit);
            long nowMs = System.currentTimeMillis();
            boolean stale = !ble.isConnected()
                    || s.updatedAt <= 0
                    || nowMs - s.updatedAt > StationState.RECENT_MS
                    || state.sensorStale(i);
            if (s.hasData() && s.updatedAt > 0
                    && nowMs - s.updatedAt >= 60000L) {
                // Corto a proposito: con el texto largo el
                // nombre del sensor se partia en dos lineas.
                TextView age = text("· " + ageText(s.updatedAt),
                        13, true);
                age.setSingleLine(true);
                age.setTextColor(Color.rgb(255, 183, 77));
                head.addView(age);
            }
            // Icono de bateria en la cabecera: tres estados.
            // v4.14: el ultimo estado conocido no caduca a los
            // 30 min; aguanta (tambien entre aperturas) hasta
            // conectar de nuevo. «?» solo si nunca se supo.
            // Bit 0 verde lleno; bit 1 rojo con aviso. La
            // estacion solo da bit de baja, no porcentaje.
            boolean batteryKnown = i >= 0 && i <= 10
                    && lastBatteryKnown[i];
            if (i >= 0 && i <= 10 && registered) {
                IconView batt = new IconView(this,
                        IconView.BATTERY, 24);
                batt.setBatteryState(UiTextLogic.batteryState(
                        batteryKnown, lastBatteryLow[i]));
                batt.setContentDescription(i == 0
                        ? "Batería de la base"
                        : "Batería del sensor");
                LinearLayout.LayoutParams blp =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.setMargins(dp(8), 0, 0, 0);
                batt.setLayoutParams(blp);
                head.addView(batt);
                if (batteryKnown && lastBatteryLow[i]) {
                    TextView low = text("¡Batería baja!", 14, true);
                    low.setTextColor(Color.rgb(229, 57, 53));
                    low.setSingleLine(true);
                    low.setEllipsize(null);
                    low.setAutoSizeTextTypeUniformWithConfiguration(
                            10, 14, 1,
                            android.util.TypedValue.COMPLEX_UNIT_SP);
                    low.setPadding(dp(6), 0, 0, 0);
                    head.addView(low);
                }
            }
            card.addView(head);
            LinearLayout values = row();
            values.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout tempRow = iconRow(IconView.THERMOMETER,
                    fmt(s.temp, "°C"), 28, true);
            tempRow.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            values.addView(tempRow);
            LinearLayout humRow = iconRow(IconView.DROPLET, fmt(s.hum, "% HR"), 22, true);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            hlp.setMargins(dp(16), 0, 0, 0);
            humRow.setLayoutParams(hlp);
            values.addView(humRow);
            card.addView(values);
            // v4.17: la edad va solo arriba («· hace X»); sin
            // linea duplicada «Valores de hace X, no actuales».
            StringBuilder extra = new StringBuilder();
            if (!Float.isNaN(s.tMin) || !Float.isNaN(s.tMax)) {
                if (extra.length() > 0) extra.append("\n");
                extra.append("Temp mín/máx: ").append(fmt(s.tMin, "°C"))
                        .append(" / ").append(fmt(s.tMax, "°C"));
            }
            if (!Float.isNaN(s.hMin) || !Float.isNaN(s.hMax)) {
                if (extra.length() > 0) extra.append("\n");
                extra.append("Hum. mín/máx: ").append(fmt(s.hMin, "%"))
                        .append(" / ").append(fmt(s.hMax, "%"));
            }
            // v3.21: el estado Conectado/Desconectado de la estación
            // va solo abajo, pegado al botón «Reconectar ahora»
            // (línea corta de la tarjeta inferior). En la tarjeta
            // del sensor no se repite «Enlace: conectado»: confundía
            // (seguía saliendo con el móvil desconectado). Solo se
            // avisa si el sensor tiene un problema.
            if (i >= 1 && i <= 10 && ble.isConnected()
                    && state.deviceInfoAt > 0
                    && (!state.sensorRegistered(i)
                        || state.sensorStale(i))) {
                if (extra.length() > 0) extra.append("\n");
                extra.append(!state.sensorRegistered(i)
                        ? "Sensor no registrado en la estación"
                        : "Sensor sin enlace reciente");
            }
            if (extra.length() > 0) {
                TextView ex = text(UiTextLogic.keepUnitsTogether(
                        extra.toString()), 14, false);
                ex.setTextColor(MUTED);
                card.addView(ex);
            }
            liveBox.addView(card);
        }

        // v3.21: sin tarjeta vieja de presión ni de batería tras
        // Dormitorio: duplicaban la tarjeta de previsión primera
        // (presión, nivel del mar y gráfico 24 h). La altitud se
        // ajusta en Ajustes > Estación.
        if (!any) {
            liveBox.addView(text("Esperando datos de la estación...", 16, false));
        }
    }

    // ---------------- Histórico ----------------

    private void startHistory() {
        // v3.19: descarga manual tampoco mantiene la sesión;
        // desconecta a los 30 s de terminar.
        // Reaccion inmediata (v3.3): estado visible al instante,
        // tambien si no se puede descargar. v3.15: si esta
        // desconectado por ahorro, este mismo boton reconecta a la
        // estacion conocida y descarga al conectar, sin otro toque
        // ni pasar por Buscar.
        if (queueActive || historyActive) {
            setHistoryStatus("Ya se está descargando el histórico"
                    + (autoSyncActive ? " automáticamente" : "")
                    + "; espera a que termine y verás el resultado "
                    + "aquí.", false);
            refreshBatteryBanner();
            return;
        }
        if (pendingManualHistory) {
            setHistoryStatus(readyHistoryText(), false);
            refreshBatteryBanner();
            return;
        }
        if (pendingForeignAddr != null) {
            setHistoryStatus("Primero decide si esta estación "
                    + "ajena es la tuya; no se descarga nada "
                    + "mientras tanto.", true);
            refreshBatteryBanner();
            return;
        }
        handler.removeCallbacks(autoDisconnect);
        int selection = historySelection;
        if (!ble.isConnected()) {
            boolean reconnecting = ble.isWantConnected()
                    || ble.isScanning();
            int action = DailyHistoryPolicy.manualAction(false, false,
                    hasKnownStation(), reconnecting);
            if (action == DailyHistoryPolicy.MANUAL_NO_KNOWN_STATION) {
                setDevicesVisible(true);
                switchTab(0);
                startScanFlow();
                setHistoryStatus("Todavía no hay una estación conocida "
                        + "a la que reconectar. Elige tu estación una "
                        + "vez en En vivo; después este botón "
                        + "reconectará y descargará sin otro toque.",
                        true);
                onLog("Histórico forzado: no hay estación conocida");
                refreshBatteryBanner();
                return;
            }
            pendingManualHistory = true;
            pendingManualSinceMs = System.currentTimeMillis();
            pendingManualSelection = selection;
            userDisconnected = false;
            handler.removeCallbacks(pendingManualTimeout);
            handler.postDelayed(pendingManualTimeout, 90000);
            setHistoryStatus("Reconectando con la estación conocida… "
                    + "Al conectar se descargará el histórico forzado "
                    + "sin otro toque.", false);
            showDownloadBanner("● Reconectando para descargar "
                    + "histórico…");
            refreshHistoryChips();
            refreshLastDownload();
            refreshBatteryBanner();
            onLog("Histórico forzado desconectado: reconectando a la "
                    + "estación conocida para descargar sin otro toque");
            if (!permissionsReady) {
                ensurePermissions();
            } else if (!ble.hasAdapter()) {
                clearPendingManualHistory();
                setHistoryStatus("Este móvil no tiene Bluetooth; no "
                        + "se puede reconectar ni descargar el "
                        + "histórico.", true);
            } else if (!ble.isEnabled()) {
                externalActivity = true;
                setHistoryStatus("Activa el Bluetooth para reconectar "
                        + "y descargar el histórico forzado.", true);
                try {
                    startActivity(new Intent(
                            BluetoothAdapter.ACTION_REQUEST_ENABLE));
                } catch (Exception ignored) {
                }
            } else if (!reconnecting && !reconnectStation()) {
                clearPendingManualHistory();
                setDevicesVisible(true);
                setHistoryStatus("Todavía no hay una estación conocida "
                        + "a la que reconectar para descargar el "
                        + "histórico.", true);
            }
            refreshHistoryChips();
            refreshBatteryBanner();
            return;
        }

        byte[] settings = ble.lastSettingsFrame();
        if (settings != null && !batteryFixActive
                && HistoryGuard.clockLost(settings,
                        System.currentTimeMillis(),
                        java.util.TimeZone.getDefault())) {
            // v3.4: con el reloj perdido no se descarga a mano sin
            // corregir antes: primero la hora, despues el historico
            // automatico con el corte de seguridad. La peticion
            // manual queda pendiente y la descarga de la excepcion
            // la satisface sin duplicar.
            pendingManualHistory = true;
            pendingManualSinceMs = System.currentTimeMillis();
            pendingManualSelection = selection;
            handler.removeCallbacks(pendingManualTimeout);
            handler.postDelayed(pendingManualTimeout, 90000);
            setHistoryStatus("La hora de la estación está mal "
                    + "(probable cambio de pilas). Ajusto la hora "
                    + "primero y descargo el histórico después, sin "
                    + "otro toque.", false);
            refreshHistoryChips();
            refreshLastDownload();
            startBatteryFix("desfase detectado al descargar a mano",
                    false);
            refreshBatteryBanner();
            return;
        }
        if (deferHistoryForClock || batteryFixActive) {
            // Esperar decision de hora/ajuste diario y datos de
            // sensores; startAutoSync arrancara esta unica cola.
            pendingManualHistory = true;
            pendingManualSinceMs = System.currentTimeMillis();
            pendingManualSelection = selection;
            handler.removeCallbacks(pendingManualTimeout);
            handler.postDelayed(pendingManualTimeout, 90000);
            setHistoryStatus("Conectado. Comprobando la hora y los "
                    + "datos necesarios; el histórico forzado se "
                    + "descargará sin otro toque.", false);
            showDownloadBanner("● Esperando para descargar "
                    + "histórico…");
            refreshHistoryChips();
            refreshLastDownload();
            refreshBatteryBanner();
            return;
        }
        List<Integer> channels = new ArrayList<Integer>();
        if (selection == HistoryUi.ALL) {
            channels.addAll(allHistoryChannels());
        } else {
            channels.add(selection);
        }
        startDownloadQueue(channels,
                DailyHistoryPolicy.ORIGIN_MANUAL,
                selection == HistoryUi.ALL
                        && state.deviceInfoAt > 0);
    }

    /** Pide el histórico del canal en curso. false si no se pudo. */
    private boolean startHistoryInternal(boolean auto) {
        if (!ble.isConnected() || historyActive) return false;
        if (Protocol.historyDataTypeTh(historyChannel) < 0) {
            onLog("Canal sin historico en la estacion: "
                    + historyChannel);
            return false;
        }
        historyIsAuto = auto;
        assembler = new History.Assembler(
                Protocol.historyDataTypeTh(historyChannel),
                historyChannel == 0);
        historyActive = true;
        boolean ok = requestMissingHistory(false);
        if (!ok) historyActive = false;
        return ok;
    }

    /**
     * Pide lo que falta del canal en curso conservando el
     * acumulador: T/H si no esta completo; si T/H ya esta y falta
     * presion, solo presion. Es la reanudacion segura de v3.11.
     */
    private boolean requestMissingHistory(boolean retry) {
        if (!ble.isConnected() || assembler == null) return false;
        historyRequestAtMs = System.currentTimeMillis();
        // v3.12: nada de RSSI durante la rafaga; v3.11 lo pedia en
        // cada trama y competia con la descarga.
        boolean wantPressure = historyChannel == 0
                && assembler.thComplete()
                && !assembler.pressureComplete(state.firmware);
        int dataType = wantPressure
                ? Protocol.HISTORY_DATA_TYPE_PRESSURE
                : Protocol.historyDataTypeTh(historyChannel);
        updateHistoryProgress(wantPressure
                ? HistoryUi.PHASE_PRESSURE : HistoryUi.PHASE_ASKING,
                wantPressure ? assembler.receivedPressureCount()
                        : assembler.receivedThCount());
        qdiagAppend(channelName(historyChannel))
                .append(": petición intento ").append(historyAttempt)
                .append(" data_type=").append(dataType)
                .append(" · ").append(completenessText()).append("\n");
        onLog((retry ? "Reintentando histórico de " : "Descargando histórico de ")
                + channelName(historyChannel) + " (intento "
                + historyAttempt + " de "
                + HistoryDownloadLogic.MAX_ATTEMPTS + ", "
                + completenessText() + ")...");
        historyWriteProven = false;
        if (!ble.requestHistory(dataType)) {
            return false;
        }
        // v4.6: temporizadores desde la escritura probada
        // (onHistoryWriteDone), no desde la peticion: la espera
        // CCCD de 2 s no come el tiempo de rafaga.
        return true;
    }

    private String completenessText() {
        if (assembler == null) return "sin acumulador";
        return HistoryDownloadLogic.completenessText(
                assembler.uniqueThFrames(), History.expectedThFrames(),
                assembler.receivedThCount(),
                assembler.uniquePressureFrames(),
                History.expectedPressureFrames(state.firmware),
                assembler.receivedPressureCount(), historyChannel == 0);
    }

    private void retryHistory() {
        historyRetrying = false;
        if (!historyActive || assembler == null) return;
        if (!ble.isConnected()) {
            finishHistory("sin conexión al reintentar");
            return;
        }
        if (!requestMissingHistory(true)) {
            if ((!ble.isServicesReady() || ble.isSyncInProgress()
                    || ble.isIdentityBlocked())
                    && HistoryDownloadLogic.unprovenRetryAllowed(
                            unprovenRetries)) {
                // Sin escribir no se quema el intento, pero el
                // reintento sin escritura probada esta acotado (B1).
                unprovenRetries++;
                historyRetrying = true;
                handler.postDelayed(historyRetry, 3000);
                return;
            }
            finishHistory("no se pudo volver a pedir tras "
                    + unprovenRetries
                    + " reintentos sin escritura probada");
        }
    }

    public void onHistoryFrame(byte[] data) {
        if (historyDraining) {
            // Trama tardia del canal anterior: se descarta y el
            // drenaje se alarga un poco (con tope), para que el
            // siguiente canal empiece con el aire limpio.
            lateDrainFrames++;
            if (lateDrainFrames <= 20) {
                qdiagAppend("Drenaje: trama tardía descartada len="
                        + (data == null ? 0 : data.length)
                        + " data_type="
                        + (data != null && data.length > 0
                                ? (data[0] & 0xFF) : -1)
                        + " start_hour="
                        + (data != null && data.length > 1
                                ? (data[1] & 0xFF) : -1)
                        + " hex=" + Protocol.hex(data) + "\n");
            }
            if (lateDrainFrames == 1 || lateDrainFrames % 100 == 0) {
                onLog("Tramas de histórico tardías descartadas en "
                        + "el drenaje entre canales: "
                        + lateDrainFrames);
            }
            if (System.currentTimeMillis() + 1500
                    < historyDrainDeadline) {
                handler.removeCallbacks(historyDrainEnd);
                handler.postDelayed(historyDrainEnd, 1500);
            }
            return;
        }
        if (!historyActive || assembler == null) {
            outsideFrames++;
            if (outsideFrames <= 20) {
                qdiagAppend("Trama histórico fuera de descarga len="
                        + (data == null ? 0 : data.length)
                        + " hex=" + Protocol.hex(data) + "\n");
            }
            return;
        }
        long frameAt = System.currentTimeMillis();
        long deltaMs = historyLastFrameAtMs == 0 ? -1
                : frameAt - historyLastFrameAtMs;
        historyLastFrameAtMs = frameAt;
        String kind = assembler.onFrame(data);
        int seq = data != null && data.length == 18 ? data[17] & 0xFF
                : data != null && data.length == 19 ? data[18] & 0xFF : -1;
        if (queueDiagnostics.length() < MAX_QUEUE_DIAG_CHARS) {
            qdiagAppend(channelName(historyChannel)
                    + ": trama len="
                    + (data == null ? 0 : data.length)
                    + " data_type="
                    + (data != null && data.length > 0
                            ? (data[0] & 0xFF) : -1)
                    + " start_hour="
                    + (data != null && data.length > 1
                            ? (data[1] & 0xFF) : -1)
                    + " sequence=" + seq
                    + " resultado=" + kind
                    + " deltaMs=" + deltaMs
                    + " · " + completenessText()
                    + " hex=" + Protocol.hex(data) + "\n");
        }
        if (kind == null) return;
        if ("ignored".equals(kind) || "duplicate".equals(kind)
                || "invalid".equals(kind)) {
            // v4.6: tramas invalidas/duplicadas no rearman el idle
            // eternamente; solo tramas nuevas validas.
            return;
        }
        handler.removeCallbacks(historyIdle);
        handler.postDelayed(historyIdle, 12000);
        if (historyRetrying) {
            // Llego tarde durante la espera de reintento y puede
            // completar: cancelar el reintento si ya esta todo.
            if (assembler.complete(state.firmware)) {
                handler.removeCallbacks(historyRetry);
                historyRetrying = false;
                finishHistory("completo (tramas tardías)");
                return;
            }
        }
        if ("pressure".equals(kind)) {
            updateHistoryProgress(HistoryUi.PHASE_PRESSURE,
                    assembler.receivedPressureCount());
        } else {
            updateHistoryProgress(HistoryUi.PHASE_RECEIVING,
                    assembler.receivedThCount());
        }
        if ("th".equals(kind) && assembler.thComplete()
                && historyChannel == 0
                && !assembler.pressureComplete(state.firmware)) {
            onLog("Histórico T/H completo (" + assembler.framesTh
                    + " tramas), pidiendo presión...");
            updateHistoryProgress(HistoryUi.PHASE_PRESSURE,
                    assembler.receivedPressureCount());
            historyRequestAtMs = System.currentTimeMillis();
            historyWriteProven = false;
            if (!ble.requestHistory(Protocol.HISTORY_DATA_TYPE_PRESSURE)) {
                if ((!ble.isServicesReady()
                        || ble.isSyncInProgress()
                        || ble.isIdentityBlocked())
                        && HistoryDownloadLogic
                                .unprovenRetryAllowed(
                                        unprovenRetries)) {
                    unprovenRetries++;
                    historyRetrying = true;
                    handler.postDelayed(historyRetry, 3000);
                    return;
                }
                finishHistory("no se pudo pedir la presión tras "
                        + unprovenRetries
                        + " reintentos sin escritura probada");
                return;
            }
        } else if (assembler.complete(state.firmware)) {
            finishHistory("completo");
        }
    }

    private void finishHistory(String why) {
        if (!historyActive) return;
        boolean complete = assembler != null
                && assembler.complete(state.firmware);
        // v3.11: incompleto nunca se da por bueno. Antes, al vencer
        // el timeout de inactividad con una sola trama reciente por
        // canal, se fusionaba, se marcaba el canal como descargado
        // y se desconectaba por ahorro: hueco comun en Interior,
        // Exterior, Dormitorio y presion. Ahora se reintenta el
        // mismo canal conservando lo recibido.
        if (!complete && HistoryDownloadLogic.shouldRetry(false,
                historyAttempt, ble.isConnected())
                && (historyWriteProven
                        || HistoryDownloadLogic
                                .unprovenRetryAllowed(
                                        unprovenRetries))) {
            if (historyWriteProven) historyAttempt++;
            else unprovenRetries++;
            historyRetrying = true;
            handler.removeCallbacks(historyTimeout);
            handler.removeCallbacks(historyIdle);
            String detail = completenessText() + "; motivo: " + why
                    + "; RSSI " + ble.rssiText();
            String msg = HistoryUi.retryText(channelName(historyChannel),
                    historyAttempt, HistoryDownloadLogic.MAX_ATTEMPTS,
                    detail);
            setHistoryStatus(msg, true);
            showDownloadBanner(msg);
            onLog(msg);
            qdiagAppend(channelName(historyChannel))
                    .append(": incompleto (").append(detail)
                    .append("), reintento ").append(historyAttempt)
                    .append("\n");
            handler.removeCallbacks(historyRetry);
            handler.postDelayed(historyRetry, 3000);
            refreshHistoryChips();
            refreshBatteryBanner();
            return;
        }
        updateHistoryProgress(HistoryUi.PHASE_SAVING,
                assembler != null ? assembler.receivedThCount() : 0);
        historyActive = false;
        historyRetrying = false;
        handler.removeCallbacks(historyTimeout);
        handler.removeCallbacks(historyIdle);
        handler.removeCallbacks(historyRetry);
        historyIsAuto = false;
        if (assembler == null || (assembler.framesTh == 0
                && assembler.framesPressure == 0)) {
            onLog("Histórico de " + channelName(historyChannel)
                    + ": no llegó ninguna trama (" + why + ") tras "
                    + historyAttempt + " intentos; RSSI "
                    + ble.rssiText());
            qdiagAppend(channelName(historyChannel))
                    .append(": sin tramas (").append(why)
                    .append(") tras ").append(historyAttempt)
                    .append(" intentos; RSSI ").append(ble.rssiText())
                    .append("\n");
            if (!queueFailed.contains(channelName(historyChannel))) {
                queueFailed.add(channelName(historyChannel));
            }
            if (queueActive) scheduleNextInQueue();
            else refreshHistoryChips();
            return;
        }
        boolean saved = mergeAssembler(why, complete);
        if (!saved && !queueUnsaved.contains(
                channelName(historyChannel))) {
            queueUnsaved.add(channelName(historyChannel));
        }
        if (HistoryDownloadLogic.completeAndSaved(complete, saved)) {
            if (!queueNames.contains(channelName(historyChannel))) {
                queueNames.add(channelName(historyChannel));
            }
        } else {
            if (!queueIncomplete.contains(channelName(historyChannel))) {
                queueIncomplete.add(channelName(historyChannel));
            }
            onLog("Histórico de " + channelName(historyChannel)
                    + " INCOMPLETO tras " + historyAttempt
                    + " intentos (" + completenessText() + "); "
                    + (saved
                            ? "se guarda lo recibido"
                            : "lo recibido NO se pudo guardar")
                    + " y se avisa, no se da por descargado");
        }
        refreshViewer();
        if (queueActive) scheduleNextInQueue();
        else refreshHistoryChips();
    }

    /**
     * Fusiona el acumulador con el archivo (existente gana, solo se
     * rellenan huecos y centinelas) y deja diagnostico por serie:
     * horas recibidas/validas, nuevas, ya presentes, completadas,
     * conflictos, descartadas por otro canal/corte, rango recibido,
     * secuencias, RSSI y motivo de fin.
     */
    /** Devuelve true solo si todo lo recibido quedo guardado. */
    private boolean mergeAssembler(String why, boolean complete) {
        if (pendingForeignAddr != null || ble.isIdentityBlocked()) {
            // B2: revalidar identidad antes de fusionar; lo de
            // una ajena nunca entra en el archivo de la conocida.
            onLog("Histórico NO fusionado: identidad de la "
                    + "estación pendiente de decisión");
            qdiagAppend(channelName(historyChannel))
                    .append(": no fusionado, identidad pendiente\n");
            return false;
        }
        // v4.6: ancla por canal/parte segun la epoca recibida
        // (primera trama valida de esa sequence), no la de la
        // cola: cruzar la hora no desplaza -1 h las muestras.
        long downloadedAt = System.currentTimeMillis();
        long thAnchor = assembler.thAnchorMs > 0
                ? assembler.thAnchorMs : downloadedAt;
        long pressureAnchor = assembler.pressureAnchorMs > 0
                ? assembler.pressureAnchorMs : thAnchor;
        long[] allT = Archive.historyEpochMinutes(thAnchor,
                java.time.ZoneId.systemDefault(), History.HOURS);
        long[] pressureT = Archive.historyEpochMinutes(
                pressureAnchor, java.time.ZoneId.systemDefault(),
                History.HOURS);
        long cutoff = historyCutoffMinute();
        java.util.List<Long> keepT = new ArrayList<Long>();
        java.util.List<Integer> keepIdx = new ArrayList<Integer>();
        int cutoffDiscarded = 0;
        for (int i = 0; i < History.HOURS; i++) {
            if (HistoryGuard.historyPositionAllowed(allT[i], cutoff)) {
                keepT.add(allT[i]);
                keepIdx.add(i);
            } else if (assembler.receivedTh[i]) {
                cutoffDiscarded++;
            }
        }
        // Presion con su propia ancla/corte.
        java.util.List<Long> keepPressureT = new ArrayList<Long>();
        java.util.List<Integer> keepPressureIdx =
                new ArrayList<Integer>();
        for (int i = 0; i < History.HOURS; i++) {
            if (HistoryGuard.historyPositionAllowed(
                    pressureT[i], cutoff)) {
                keepPressureT.add(pressureT[i]);
                keepPressureIdx.add(i);
            } else if (assembler.receivedPressure[i]) {
                cutoffDiscarded++;
            }
        }
        queueCutoffDiscarded += cutoffDiscarded;
        int n = keepT.size();
        long[] t = new long[n];
        int[] a = new int[n];
        int[] b = new int[n];
        for (int j = 0; j < n; j++) {
            int i = keepIdx.get(j);
            t[j] = keepT.get(j);
            a[j] = Float.isNaN(assembler.temp[i]) ? Archive.NO_TEMP
                    : Math.round(assembler.temp[i] * 10);
            b[j] = Float.isNaN(assembler.hum[i]) ? Archive.NO_HUM
                    : Math.round(assembler.hum[i]);
        }
        Archive.MergeResult res = n == 0 ? new Archive.MergeResult()
                : archive.mergeWithReport(
                        historyChannel, t, a, b, true, false);
        boolean saved = res.written;
        if (saved) {
            for (int j = 0; j < n; j++) {
                mergedThisConnection.add(new long[]{
                        historyChannel, t[j], a[j], b[j]});
            }
        }
        int conflicts = res.conflicts;
        int completed = res.completed;
        int newSamples = res.added;
        int newData = res.addedWithData + res.completed;
        int already = res.unchanged;
        StringBuilder diag = new StringBuilder();
        diag.append(channelName(historyChannel)).append(": ")
                .append(complete ? "COMPLETO" : "INCOMPLETO")
                .append(" · fin: ").append(why)
                .append(" · intentos: ").append(historyAttempt)
                .append(" · ").append(completenessText())
                .append(" · horas T/H válidas: ")
                .append(assembler.countThHours())
                .append(" · nuevas con dato: ").append(res.addedWithData)
                .append(" · ya presentes: ").append(res.unchanged)
                .append(" · centinelas completados: ").append(res.completed)
                .append(" · conflictos (gana el archivo): ")
                .append(res.conflicts)
                .append(" · descartadas por corte: ").append(cutoffDiscarded)
                .append(" · tramas de otro canal: ")
                .append(assembler.framesIgnored)
                .append(" · sequence distinta: ")
                .append(assembler.framesEpochMismatch)
                .append(" · duplicadas: ").append(assembler.framesDuplicate)
                .append(" · inválidas: ").append(assembler.framesInvalid)
                .append(" · rango T/H recibido: ")
                .append(rangeText(allT, assembler.firstReceivedTh(),
                        assembler.lastReceivedTh()))
                .append(" · T/H seq/start: ")
                .append(assembler.thSequencesText());
        if (historyChannel == 0 && assembler.framesPressure > 0) {
            int pn = keepPressureT.size();
            long[] pt = new long[pn];
            int[] pa = new int[pn];
            int[] pb = new int[pn];
            for (int j = 0; j < pn; j++) {
                int i = keepPressureIdx.get(j);
                pt[j] = keepPressureT.get(j);
                pa[j] = Float.isNaN(assembler.pressure[i])
                        ? Archive.NO_PRESSURE
                        : Math.round(assembler.pressure[i] * 10);
                pb[j] = 65535;
            }
            Archive.MergeResult pRes = pn == 0
                    ? new Archive.MergeResult()
                    : archive.mergeWithReport(
                            Archive.SERIES_PRESSURE, pt, pa, pb, true,
                            false);
            if (pRes.written) {
                for (int j = 0; j < pn; j++) {
                    mergedThisConnection.add(new long[]{
                            Archive.SERIES_PRESSURE, pt[j], pa[j],
                            pb[j]});
                }
            }
            saved = saved && pRes.written;
            conflicts += pRes.conflicts;
            completed += pRes.completed;
            newSamples += pRes.added;
            newData += pRes.addedWithData + pRes.completed;
            already += pRes.unchanged;
            diag.append(" · Presión: horas válidas ")
                    .append(assembler.countPressureHours())
                    .append(", nuevas con dato ").append(pRes.addedWithData)
                    .append(", ya presentes ").append(pRes.unchanged)
                    .append(", completadas ").append(pRes.completed)
                    .append(", conflictos ").append(pRes.conflicts)
                    .append(", rango recibido ")
                    .append(rangeText(pressureT,
                            assembler.firstReceivedPressure(),
                            assembler.lastReceivedPressure()))
                    .append(", presión seq/start ")
                    .append(assembler.pressureSequencesText());
        }
        diag.append(saved ? " · guardado en el archivo"
                : " · RECIBIDO SIN GUARDAR ("
                        + archive.lastWriteError() + ")");
        diag.append(" · última petición hace ")
                .append(Math.max(0, (downloadedAt - historyRequestAtMs) / 1000))
                .append(" s · última trama hace ")
                .append(historyLastFrameAtMs == 0 ? -1
                        : Math.max(0, (downloadedAt - historyLastFrameAtMs) / 1000))
                .append(" s · RSSI ").append(ble.rssiText())
                .append(" · ").append(clockDiagnosticText).append("\n");
        qdiagAppend(diag);
        connHistoryNew += newSamples;
        connHistoryConflicts += conflicts;
        connHistoryCompleted += completed;
        queueNew += newData;
        queueAlready += already;
        queueConflicts += conflicts;
        onLog("Histórico fusionado (" + why + "): " + diag.toString().trim());
        return saved;
    }

    private String rangeText(long[] allT, int first, int last) {
        if (first < 0 || last < 0) return "ninguna hora";
        return fmtMinute(allT[first]) + " a " + fmtMinute(allT[last]);
    }

    // ---------------- Archivo y visor ----------------

    private void refreshChips() {
        for (int i = 0; i < paramButtons.size(); i++) {
            styleChip(paramButtons.get(i), i == viewerParam, 0);
        }
        // Fila fija del desplegable de sensores (v3.8): los nombres
        // elegidos, sin scroll lateral. En presión no aplica.
        if (sensorsDropdownButton != null) {
            List<String> selected = new ArrayList<String>();
            for (int ch = 0; ch <= 11; ch++) {
                if (viewerChannels[ch]) selected.add(channelName(ch));
            }
            sensorsDropdownButton.setText(
                    HistoryUi.viewerSensorsDropdownLabel(selected));
            // v3.28: en Presión la fila de sensores se sustituye
            // por el selector Estación / Nivel del mar / Las dos.
            boolean pressure = viewerParam == 2;
            sensorsDropdownButton.setVisibility(
                    pressure ? View.GONE : View.VISIBLE);
            if (pressureModeRow != null) {
                pressureModeRow.setVisibility(
                        pressure ? View.VISIBLE : View.GONE);
                for (int i = 0; i < pressureModeButtons.size(); i++) {
                    styleChip(pressureModeButtons.get(i),
                            i == pressureMode, 0);
                }
            }
            if (!pressure && pressureNotice != null) {
                pressureNotice.setVisibility(View.GONE);
            }
        }
        if (rangeDropdownButton != null) {
            rangeDropdownButton.setText(
                    HistoryUi.viewerRangeDropdownLabel(
                            RANGE_NAMES[viewerRange]));
        }
    }

    private void refreshViewer() {
        if (chart == null) return;
        refreshChips();
        List<ChartView.Series> list = new ArrayList<ChartView.Series>();
        String title;
        if (viewerParam == 2) {
            title = "Presión (hPa)";
            Archive.Series s = archive.view(viewerStation, Archive.SERIES_PRESSURE);
            // v3.28: curvas según el selector. La de nivel del mar
            // se calcula al mostrarla desde la presión archivada y
            // la altitud configurada; el histórico existente no
            // necesita migración y los huecos siguen huecos.
            if (HistoryUi.pressureShowsStation(pressureMode)) {
                list.add(new ChartView.Series(s.tMin,
                        pressureValues(s, false), s.n,
                        IconView.CORNFLOWER, "Estación", "hPa"));
            }
            float[] corr = pressureValues(s, true);
            boolean anyCorr = false;
            for (float v : corr) if (!Float.isNaN(v)) { anyCorr = true; break; }
            if (HistoryUi.pressureShowsSea(pressureMode)) {
                list.add(new ChartView.Series(s.tMin, corr, s.n,
                        Color.rgb(255, 183, 77), "Nivel del mar", "hPa"));
            }
            if (pressureNotice != null) {
                boolean notice = HistoryUi.pressureNeedsAltitudeNotice(
                        pressureMode, anyCorr,
                        altitudeApp != Integer.MIN_VALUE);
                pressureNotice.setText(notice
                        ? "Sin altitud configurada no se puede calcular "
                                + "la presión a nivel del mar. "
                                + "Configúrala en Ajustes."
                        : "");
                pressureNotice.setVisibility(
                        notice ? View.VISIBLE : View.GONE);
            }
        } else {
            title = viewerParam == 0 ? "Temperatura (°C)" : "Humedad (% HR)";
            for (int ch = 0; ch <= 11; ch++) {
                if (!viewerChannels[ch]) continue;
                Archive.Series s = archive.view(viewerStation, ch);
                float[] v = new float[Math.max(1, s.n)];
                for (int i = 0; i < s.n; i++) {
                    if (viewerParam == 0) {
                        v[i] = s.a[i] == Archive.NO_TEMP ? Float.NaN : s.a[i] / 10f;
                    } else {
                        v[i] = s.b[i] == Archive.NO_HUM ? Float.NaN : s.b[i];
                    }
                }
                list.add(new ChartView.Series(s.tMin, v, s.n, PALETTE[ch],
                        channelName(ch), viewerParam == 0 ? "°C" : "%"));
            }
        }
        lastChartSeriesColors = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            lastChartSeriesColors[i] = list.get(i).color;
        }
        chart.setData(title, list);
        refreshStationDropdown();
        // v3.8: una línea corta, sin muro de texto.
        archiveInfo.setText(HistoryUi.archiveSummaryText(
                archive.totalSamples(viewerStation),
                archive.totalBytes(viewerStation)));
        // v3.3: chips de descarga y editor al dia con el archivo.
        refreshHistoryChips();
        refreshEditor(false);
    }

    private float[] pressureValues(Archive.Series s, boolean corrected) {
        float[] v = new float[Math.max(1, s.n)];
        for (int i = 0; i < s.n; i++) {
            if (!corrected) {
                v[i] = s.a[i] == Archive.NO_PRESSURE ? Float.NaN : s.a[i] / 10f;
            } else {
                // v4.6: nivel del mar SIEMPRE calculado por la app
                // desde casa+altitud, mismo criterio que en vivo.
                // La corregida cruda de la estacion se descarta
                // para tendencia/grafica (mezclarla creaba saltos).
                v[i] = s.a[i] == Archive.NO_PRESSURE ? Float.NaN
                        : seaLevel(s.a[i] / 10f, Float.NaN);
            }
        }
        return v;
    }

    /** Migra los CSV de historico de la v1.0 al archivo binario. */
    private void migrateV1Csv() {
        for (int ch = 0; ch <= 10; ch++) {
            File f = new File(getFilesDir(), "historico_canal" + ch + ".csv");
            if (!f.exists()) continue;
            History.Data d = History.load(this, ch);
            if (d == null || d.downloadedAt <= 0) {
                onLog("CSV v1.0 de " + channelName(ch)
                        + " no legible; fichero conservado sin borrar");
                continue;
            }
            long[] t = Archive.historyEpochMinutes(d.downloadedAt,
                    java.time.ZoneId.systemDefault(), History.HOURS);
            int[] a = new int[History.HOURS];
            int[] b = new int[History.HOURS];
            for (int i = 0; i < History.HOURS; i++) {
                a[i] = d.temp == null || Float.isNaN(d.temp[i])
                        ? Archive.NO_TEMP
                        : Math.round(d.temp[i] * 10);
                b[i] = d.hum == null || Float.isNaN(d.hum[i])
                        ? Archive.NO_HUM
                        : Math.round(d.hum[i]);
            }
            Archive.MergeResult r = archive.mergeWithReport(
                    ch, t, a, b, true, false);
            boolean saved = r.written;
            int conflicts = r.conflicts;
            if (ch == 0 && d.pressure != null) {
                int[] pa = new int[History.HOURS];
                int[] pb = new int[History.HOURS];
                for (int i = 0; i < History.HOURS; i++) {
                    pa[i] = Float.isNaN(d.pressure[i])
                            ? Archive.NO_PRESSURE
                            : Math.round(d.pressure[i] * 10);
                    pb[i] = 65535;
                }
                Archive.MergeResult pr = archive.mergeWithReport(
                        Archive.SERIES_PRESSURE, t, pa, pb, true,
                        false);
                saved = pr.written && saved;
                conflicts += pr.conflicts;
            }
            // v4.7 (A5): el original solo se borra si todo parseo,
            // no hubo conflictos ni duplicados contradictorios y
            // cada valor real del CSV verifica en el archivo.
            boolean valuesOk = saved && conflicts == 0
                    && d.parseProblems == 0
                    && d.duplicateConflicts == 0;
            if (valuesOk) {
                Archive.Series cur = archive.view(
                        archive.currentStation(), ch);
                for (int i = 0; i < History.HOURS && valuesOk; i++) {
                    if (a[i] == Archive.NO_TEMP
                            && b[i] == Archive.NO_HUM) continue;
                    int at = java.util.Arrays.binarySearch(
                            cur.tMin, 0, cur.n, t[i]);
                    if (at < 0
                            || (a[i] != Archive.NO_TEMP
                                    && cur.a[at] != a[i])
                            || (b[i] != Archive.NO_HUM
                                    && cur.b[at] != b[i])) {
                        valuesOk = false;
                    }
                }
            }
            if (valuesOk && f.delete()) {
                onLog("Migrado al archivo el histórico v1.0 de "
                        + channelName(ch) + " y verificado");
            } else {
                onLog("Migración v1.0 de " + channelName(ch)
                        + " conservando el CSV original (guardado="
                        + saved + ", conflictos=" + conflicts
                        + ", no parseables=" + d.parseProblems
                        + ", duplicados en conflicto="
                        + d.duplicateConflicts + ")");
            }
        }
    }

    // ---------------- Diagnóstico ----------------

    private void copyDiagnostic() {
        ClipboardManager cm = (ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && diagView != null) {
            // B6: contenido tal cual (decision del usuario),
            // pero marcado sensible para que el sistema no lo
            // muestre en la vista previa del portapapeles.
            ClipData clip = ClipData.newPlainText(
                    "Diagnóstico Estación BAR218HG",
                    diagView.getText().toString());
            android.os.PersistableBundle extras =
                    new android.os.PersistableBundle();
            extras.putBoolean(
                    "android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
            cm.setPrimaryClip(clip);
            Toast.makeText(this, "Diagnóstico copiado",
                    Toast.LENGTH_SHORT).show();
        } else {
            toast("No se pudo copiar el diagnóstico.");
        }
    }

    private void refreshDiag() {
        if (diagView == null || destroyed) return;
        if (archiveWorkActive) {
            // v4.7 (M5): no anteponer en cada refresco (crecia
            // sin limite); texto fijo acotado.
            String cur = diagView.getText().toString();
            if (!cur.startsWith("Trabajo de archivo en curso")) {
                diagView.setText("Trabajo de archivo en curso…\n"
                        + HistoryUi.capText(cur, 4000));
            }
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Histórico automático diario: intento ")
                .append(dailyHistoryAttemptDate(
                        archive.currentStation()) != null
                        ? dailyHistoryAttemptDate(
                                archive.currentStation())
                        : "ninguno")
                .append(" · estado ")
                .append(dailyHistoryAttemptState(
                        archive.currentStation()) != null
                        ? dailyHistoryAttemptState(
                                archive.currentStation())
                        : "-")
                .append(" · hoy ").append(todayLocal())
                .append(" · manual pendiente: ")
                .append(pendingManualHistory ? "sí" : "no")
                .append("\n");
        sb.append("Última descarga de histórico (detalle):\n");
        sb.append(lastDownloadDetail != null
                ? HistoryUi.capText(lastDownloadDetail, 20000)
                : "(todavía ninguna con detalle; se descargará en la "
                        + "primera conexión del día o con el botón)\n");
        sb.append("RSSI en conexión: ").append(ble.rssiText())
                .append("\n");
        sb.append(clockDiagnosticText).append("\n\n");
        sb.append("Nombre anunciado: ")
                .append(ble.targetName() != null ? ble.targetName() : "(sin conectar)")
                .append('\n');
        if (state.model != null) sb.append("Modelo: ").append(state.model).append('\n');
        if (state.firmware != null) sb.append("Firmware: ").append(state.firmware).append('\n');
        if (state.hardware != null) sb.append("Hardware: ").append(state.hardware).append('\n');
        if (state.manufacturer != null) {
            sb.append("Fabricante: ").append(state.manufacturer).append('\n');
        }
        if (state.indoorCaps >= 0) {
            sb.append(String.format(Locale.ROOT,
                    "Device info: caps=0x%02X registrados=0x%04X enlace=0x%04X bateria=0x%04X%n",
                    state.indoorCaps, state.registeredMask, state.linkMask, state.batteryMask));
        }
        sb.append("Archivo: estación actual ").append(archive.currentStation())
                .append(", visor ").append(viewerStation).append('\n');
        java.util.List<String> integrity = archive.integrityReport();
        if (!integrity.isEmpty()) {
            sb.append("Integridad del archivo:\n");
            int from = Math.max(0, integrity.size() - 50);
            for (int i = from; i < integrity.size(); i++) {
                sb.append("  ")
                        .append(HistoryUi.capText(integrity.get(i),
                                2000)).append('\n');
            }
        }
        if (archive.lastWriteError() != null) {
            sb.append("Último error de escritura: ")
                    .append(archive.lastWriteError()).append('\n');
        }
        sb.append("\nServicios y características:\n").append(servicesDump);
        sb.append("\nÚltimas tramas crudas (hex):\n");
        if (rawFrames.isEmpty()) sb.append("(ninguna)\n");
        for (String f : rawFrames) sb.append(f).append('\n');
        sb.append("\nRegistro:\n");
        for (String l : logLines) sb.append(l).append('\n');
        diagView.setText(HistoryUi.capText(sb.toString(), 60000));
    }
}
