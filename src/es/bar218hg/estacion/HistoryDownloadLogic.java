package es.bar218hg.estacion;

/**
 * Decisiones puras de completitud/reintento de la descarga de
 * historico (v3.11), sin Android para poder probarlas.
 *
 * Un fallo de captura sintético: Interior, Exterior,
 * Dormitorio y presion se cortaban a la vez y solo entraba el tramo
 * reciente (T/H desde ~17:00, presion desde antes, como corresponde
 * a una trama de 8 h frente a una de 5 h). Eso es una descarga
 * parcial dada por buena al vencer el timeout de inactividad, no
 * cuatro sensores fallando a la vez ni la distancia borrando la
 * memoria de la estacion: la distancia solo puede hacer que no
 * lleguen tramas. Por tanto, incompleto nunca es exito: se reintenta
 * conservando el acumulador (las secuencias ya recibidas se
 * descartan como duplicadas y las que faltaban rellenan), y si aun
 * asi no llega todo se avisa y no se desconecta por ahorro como si
 * hubiera terminado bien.
 */
public final class HistoryDownloadLogic {
    private HistoryDownloadLogic() {}

    /** Intentos por canal antes de avisar de incompleto. */
    public static final int MAX_ATTEMPTS = 3;

    /**
     * v4.7 (B1): reintentos SIN escritura probada acotados. Antes
     * una escritura siempre rechazada (o requestHistory false por
     * servicios/sync) reintentaba para siempre sin quemar intento:
     * cola eterna sin aviso. Con escritura probada manda
     * MAX_ATTEMPTS; sin ella, este tope.
     */
    public static final int MAX_UNPROVEN_RETRIES = 5;
    /** Esperas de cola a servicios listos (x2 s) acotadas. */
    public static final int MAX_QUEUE_WAITS = 15;

    public static boolean unprovenRetryAllowed(int unprovenRetries) {
        return unprovenRetries < MAX_UNPROVEN_RETRIES;
    }

    public static boolean queueWaitAllowed(int waits) {
        return waits < MAX_QUEUE_WAITS;
    }

    /** ¿Reintentar este canal conservando lo ya recibido? */
    public static boolean shouldRetry(boolean complete, int attempt,
                                      boolean connected) {
        return !complete && connected && attempt < MAX_ATTEMPTS;
    }

    /**
     * v4.3: «recibido» no es «guardado». Una descarga solo esta
     * completa si llegaron todas las tramas Y la fusion quedo
     * escrita en disco; si el almacenamiento fallo, el canal queda
     * incompleto y reintentable con el boton.
     */
    public static boolean completeAndSaved(boolean receivedComplete,
                                           boolean saved) {
        return receivedComplete && saved;
    }

    /** Estado diario de la cola: completa solo si nada fallo. */
    public static boolean queueComplete(boolean anyIncomplete,
                                        boolean anyFailed,
                                        boolean anyUnsaved,
                                        boolean anySavedChannel) {
        return anySavedChannel && !anyIncomplete && !anyFailed
                && !anyUnsaved;
    }

    /** ¿Se puede desconectar por ahorro tras esta cola? */
    public static boolean mayAutoDisconnect(boolean anyIncomplete,
                                            boolean anyFailed) {
        return !anyIncomplete && !anyFailed;
    }

    /** Resumen corto de completitud para pantalla/diagnostico. */
    public static String completenessText(int thFrames, int thExpected,
                                          int thReceivedHours,
                                          int pressureFrames,
                                          int pressureExpected,
                                          int pressureReceivedHours,
                                          boolean withPressure) {
        String s = "T/H " + thFrames + "/" + thExpected + " tramas, "
                + thReceivedHours + "/168 horas recibidas";
        if (withPressure) {
            s += "; presión " + pressureFrames + "/"
                    + pressureExpected + " tramas, "
                    + pressureReceivedHours + "/168 horas recibidas";
        }
        return s;
    }

    /**
     * v4.19: minimizar la app con una descarga en curso no la
     * corta. La cola (o el canal en curso) manda sobre el ahorro
     * de batería al salir: se mantiene la conexión y un servicio
     * en primer plano sostiene el proceso hasta que la cola
     * termina o se cancela; entonces el servicio se para y la
     * desconexión automática de siempre sigue su curso.
     */
    public static boolean downloadInProgress(boolean queueActive,
                                             boolean historyActive) {
        return queueActive || historyActive;
    }

    /** El servicio en primer plano vive solo durante la descarga. */
    public static boolean downloadServiceShouldRun(
            boolean queueActive, boolean historyActive) {
        return downloadInProgress(queueActive, historyActive);
    }

    /**
     * ¿Al pasar a segundo plano (onStop) toca soltar la estación
     * por ahorro de batería? Nunca con descarga en curso, ni con
     * actividad externa (selector de ficheros/permisos), ni al
     * girar, ni en modo «Mantener conectado», ni sin conexión.
     */
    public static boolean disconnectOnStop(
            boolean externalActivity, boolean changingConfigurations,
            boolean keepConnectedMode, boolean connectedOrWanted,
            boolean queueActive, boolean historyActive) {
        if (externalActivity || changingConfigurations
                || keepConnectedMode || !connectedOrWanted) {
            return false;
        }
        return !downloadInProgress(queueActive, historyActive);
    }
}
