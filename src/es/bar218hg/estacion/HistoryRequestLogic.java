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

    /** Identidad real de una trama: start_hour dentro de la sequence. */
    public static boolean sameFrame(int startA, int sequenceA,
                                    int startB, int sequenceB) {
        return startA == startB && sequenceA == sequenceB;
    }
}
