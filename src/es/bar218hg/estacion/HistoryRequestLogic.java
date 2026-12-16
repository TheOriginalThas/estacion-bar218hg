package es.bar218hg.estacion;

/**
 * Secuencia de petición de histórico de la app original, en lógica
 * pura para poder probarla sin Bluetooth:
 * aislar COMMAND, reescribir su CCCD, esperar 2 s y escribir
 * [0x81, data_type, 0xFF] con respuesta. Si la escritura con
 * respuesta se rechaza, un único respaldo sin respuesta.
 */
public final class HistoryRequestLogic {
    private HistoryRequestLogic() {}

    public static final long WAIT_AFTER_CCCD_MS = 2000;

    public static final String[] PLAN = {
        "desactivar notificaciones locales propietarias salvo COMMAND",
        "activar notificación local de COMMAND",
        "reescribir CCCD de COMMAND",
        "esperar 2000 ms tras el callback del CCCD",
        "escribir [81 data_type FF] con respuesta",
        "restaurar notificaciones en vivo al terminar la cola"
    };

    public static byte[] command(int dataType) {
        return new byte[]{(byte) 0x81, (byte) dataType, (byte) 0xFF};
    }

    /**
     * Cerrojo de peticion de historico (v4.5). Dos estados distintos:
     * el modo historico dura toda la cola de canales (excluye
     * sincronizar la hora), pero una peticion concreta solo esta en
     * curso hasta que su comando se ha escrito; a partir de ahi la
     * rafaga llega y la siguiente peticion (presion, otro canal o
     * reintento) debe poder pedirse. En v4.4 el tipo pendiente nunca
     * se liberaba tras escribir y la propia descarga se bloqueaba:
     * Interior T/H completo y despues «ya hay una peticion en curso»
     * para presion, Exterior y Dormitorio.
     */
    public static final class Gate {
        private boolean modeActive = false;
        private int pendingDataType = -1;
        private long pendingToken = 0;
        private long nextToken = 1;
        private long generation = 0;

        /** Empieza una peticion; devuelve su token (>0) o 0 si
         *  sincroniza hora o si otra peticion aun no se ha escrito.
         *  v4.6: cada peticion lleva token/generacion; un callback
         *  tardio de una peticion anterior no libera la nueva. */
        public synchronized long beginToken(int dataType,
                                          boolean syncInProgress) {
            if (syncInProgress || pendingDataType >= 0) return 0;
            pendingDataType = dataType;
            pendingToken = nextToken++;
            modeActive = true;
            return pendingToken;
        }

        public synchronized boolean begin(int dataType,
                                          boolean syncInProgress) {
            return beginToken(dataType, syncInProgress) > 0;
        }

        public synchronized int pendingDataType() {
            return pendingDataType;
        }

        public synchronized long pendingToken() {
            return pendingToken;
        }

        public synchronized boolean isCurrent(long token) {
            return token > 0 && token == pendingToken;
        }

        public synchronized long generation() { return generation; }

        public synchronized boolean modeActive() {
            return modeActive;
        }

        /** La sincronizacion de hora espera a que acabe la cola. */
        public synchronized boolean syncAllowed(boolean syncInProgress) {
            return !syncInProgress && !modeActive;
        }

        /**
         * Comando escrito (ok) o imposible de escribir, SOLO si el
         * token es el de la peticion en curso. Devuelve true si
         * toca el unico respaldo sin respuesta, conservando la
         * peticion; en cualquier otro caso la libera. Un callback
         * con token viejo no toca la peticion nueva (v4.6).
         */
        public synchronized boolean writeFinished(long token,
                boolean ok, boolean fallbackTried) {
            if (!isCurrent(token)) return false;
            if (!ok && !fallbackTried) return true;
            pendingDataType = -1;
            pendingToken = 0;
            return false;
        }

        public synchronized boolean writeFinished(boolean ok,
                                                  boolean fallbackTried) {
            return writeFinished(pendingToken, ok, fallbackTried);
        }

        /** Invalida la peticion en vuelo sin salir del modo
         *  historico (restaurar en vivo, v4.6): su callback tardio
         *  ya no libera ni reintenta nada. */
        public synchronized void invalidatePending() {
            pendingDataType = -1;
            pendingToken = 0;
            generation++;
        }

        /** Fin de la cola o de la sesion: modo y peticion fuera. */
        public synchronized void reset() {
            modeActive = false;
            pendingDataType = -1;
            pendingToken = 0;
            generation++;
        }
    }

    /** Identidad real de una trama: start_hour dentro de la sequence. */
    public static boolean sameFrame(int startA, int sequenceA,
                                    int startB, int sequenceB) {
        return startA == startB && sequenceA == sequenceB;
    }
}
