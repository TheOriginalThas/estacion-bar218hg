package es.bar218hg.estacion;

/**
 * v3.19: reglas de desconexión automática pedidas por el usuario.
 *
 * 1. Conexión sin descarga de histórico: 30 s desde conectar.
 * 2. Conexión con descarga (primera del día o manual, reconecte
 *    antes o no): sin temporizador durante la descarga y 30 s
 *    desde que termina.
 * 3. Botón «Reconectar ahora» sin descarga: 60 s de inactividad.
 *
 * «Mantener conectado esta vez» y los modos Mientras abierta /
 * Mantener conectado son excepciones explícitas. Nunca se
 * desconecta en mitad de una descarga ni de un ajuste de hora.
 */
public final class AutoDisconnectPolicy {
    public static final long NO_DOWNLOAD_MS = 30000L;
    public static final long AFTER_DOWNLOAD_MS = 30000L;
    public static final long RECONNECT_IDLE_MS = 60000L;

    private AutoDisconnectPolicy() { }

    /**
     * Temporizador provisional al conectar. -1 = no ponerlo porque
     * viene una descarga (se pondrá al terminarla).
     */
    public static long delayOnConnect(boolean reconnectButton,
                                      boolean downloadPending) {
        if (downloadPending) return -1L;
        return reconnectButton ? RECONNECT_IDLE_MS : NO_DOWNLOAD_MS;
    }

    /** Tras terminar cualquier descarga de histórico. */
    public static long delayAfterDownload() {
        return AFTER_DOWNLOAD_MS;
    }

    /** Lo que queda del plazo desde la conexión, mínimo 1 s. */
    public static long remainingMs(long connectedAtMs, long nowMs,
                                   boolean reconnectButton) {
        long target = connectedAtMs + (reconnectButton
                ? RECONNECT_IDLE_MS : NO_DOWNLOAD_MS);
        return Math.max(1000L, target - nowMs);
    }

    /**
     * ¿Puede disparar ya la desconexión? Solo en modo «solo al
     * abrir» (0), sin excepción explícita y sin trabajo en curso.
     */
    public static boolean mayDisconnect(int batteryMode,
                                        boolean keepThisSession,
                                        boolean connected,
                                        boolean downloadBusy,
                                        boolean syncBusy,
                                        boolean manualPending,
                                        boolean batteryFixBusy) {
        return batteryMode == 0 && !keepThisSession && connected
                && !downloadBusy && !syncBusy && !manualPending
                && !batteryFixBusy;
    }

    /**
     * Línea corta de abajo: el estado siempre explícito, sin
     * inferirlo del botón. shortDownload puede ser null.
     */
    public static String statusLine(boolean connected,
                                    String shortDownload) {
        String state = connected ? "Conectado" : "Desconectado";
        return shortDownload != null
                ? state + " · " + shortDownload
                : state + " · datos en vivo";
    }
}
