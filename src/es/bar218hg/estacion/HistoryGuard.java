package es.bar218hg.estacion;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Hora de la estacion segun la trama SETTINGS (bytes 1-6: ano mod 100,
 * mes, dia, hora, minuto, segundo, hora local).
 *
 * En la v3.0, si esa hora diferia de la del movil en mas de 2 horas
 * (cambio de pilas, reloj perdido), se pausaba la importacion de
 * historico durante 8 dias. el usuario lo corrigio en la v3.1: esa pausa
 * era excesiva, porque si no se entraba justo a los 8 dias se perdian
 * datos. Ahora no se pausa nada: la proteccion esta en la fusion
 * muestra a muestra de Archive, donde un valor historico nunca pisa
 * otro diferente ya guardado. Ademas (v3.1) la app actua sola al
 * detectar el cambio de pilas (mantiene la conexion, sincroniza la
 * hora de forma segura y descarga el historico) y ajusta la hora en
 * la primera conexion de cada dia natural, para que el reloj no
 * vaya mal.
 *
 * Clase pura sin Android para poder probarla con tests sinteticos.
 */
public final class HistoryGuard {
    private HistoryGuard() {}

    /** Desfase que delata un reloj perdido: mas de 2 horas. */
    public static final long MAX_OFFSET_MS = 2L * 60 * 60 * 1000;

    /**
     * Instante (epoch ms) de la fecha/hora de una trama SETTINGS de
     * 20 bytes, interpretada como hora local en la zona dada.
     * Devuelve Long.MIN_VALUE si la trama no mide 20 bytes o la fecha
     * es absurda/invalida (mes 0 o 13, dia 0 o 32, hora 24+, minuto
     * o segundo 60+, 31 de febrero, etc.).
     */
    public static long settingsTimeMillis(byte[] frame, TimeZone zone) {
        if (frame == null || frame.length != 20) return Long.MIN_VALUE;
        int year = 2000 + (frame[1] & 0xFF);
        int month = frame[2] & 0xFF;   // 1-12
        int day = frame[3] & 0xFF;     // 1-31
        int hour = frame[4] & 0xFF;    // 0-23
        int minute = frame[5] & 0xFF;  // 0-59
        int second = frame[6] & 0xFF;  // 0-59
        if (month < 1 || month > 12 || day < 1 || day > 31
                || hour > 23 || minute > 59 || second > 59) {
            return Long.MIN_VALUE;
        }
        Calendar cal = Calendar.getInstance(zone);
        cal.setLenient(false);
        cal.clear();
        try {
            cal.set(year, month - 1, day, hour, minute, second);
            return cal.getTimeInMillis();
        } catch (IllegalArgumentException e) {
            // Fecha inexistente (31 de febrero, 29 de febrero no bisiesto...)
            return Long.MIN_VALUE;
        }
    }

    /**
     * ¿La hora de la estacion esta desfasada mas de 2 horas respecto
     * al movil (en cualquier sentido) o es absurda/invalida?
     */
    public static boolean clockLost(byte[] frame, long phoneNowMs,
                                    TimeZone zone) {
        long stationMs = settingsTimeMillis(frame, zone);
        if (stationMs == Long.MIN_VALUE) return true;
        return Math.abs(stationMs - phoneNowMs) > MAX_OFFSET_MS;
    }

    /** Decision al conectar: no sincronizar, ajuste diario o cambio
     *  de pilas. */
    public static final int SYNC_NONE = 0;
    public static final int SYNC_DAILY = 1;
    public static final int SYNC_BATTERY = 2;

    /** ¿Toca ajuste diario? Primera conexion de un dia natural
     *  distinto del ultimo dia sincronizado (fechas locales
     *  yyyy-MM-dd; null/vacio = nunca). */
    public static boolean dailySyncDue(String lastSyncDate, String today) {
        return today != null && !today.equals(lastSyncDate);
    }

    /**
     * ¿Hay que corregir la hora automaticamente en esta conexion?
     * Cambio de pilas (desfase >2 h o fecha absurda): siempre, sea o
     * no la primera conexion del dia. Sin desfase: solo si es la
     * primera conexion del dia natural. Sin trama SETTINGS no se
     * puede saber el desfase; el ajuste diario se intenta igualmente
     * (la sincronizacion segura espera la indicacion).
     */
    public static int syncDecision(byte[] frame, long phoneNowMs,
                                   TimeZone zone, String lastSyncDate,
                                   String today) {
        if (frame != null && clockLost(frame, phoneNowMs, zone)) {
            return SYNC_BATTERY;
        }
        if (dailySyncDue(lastSyncDate, today)) return SYNC_DAILY;
        return SYNC_NONE;
    }

    public static boolean shouldAutoFix(byte[] frame, long phoneNowMs,
                                        TimeZone zone) {
        return frame != null && clockLost(frame, phoneNowMs, zone);
    }

    /**
     * Corte quirurgico tras un cambio de pilas (v3.4), sin pausa de
     * 8 dias: las posiciones del historico de la estacion anteriores
     * a la hora siguiente a detectar/ajustar el reloj perdido no se
     * importan nunca, porque se grabaron o se indexaron con el reloj
     * mal y al fecharlas con la hora del movil caen sobre horas que
     * no son las suyas. Lo posterior al ajuste entra con normalidad
     * en cuanto la estacion lo tiene, y lo ya guardado en el archivo
     * no se toca. Devuelve el primer minuto epoch importable: el
     * inicio de la hora siguiente al instante dado.
     */
    public static long historyCutoffMinute(long detectOrSyncMs) {
        return (detectOrSyncMs / 3600000L + 1) * 60L;
    }

    /** ¿Se puede importar una posicion historica de ese minuto? */
    public static boolean historyPositionAllowed(long epochMinute,
                                                 long cutoffMinute) {
        return cutoffMinute <= 0 || epochMinute >= cutoffMinute;
    }

    /** Decision de escritura segura: con la configuracion actual de
     *  la estacion se escribe preservando el resto de ajustes; sin
     *  ella NUNCA se escribe a ciegas con ceros automaticamente: hay
     *  que pedir confirmacion explicita al usuario. */
    public static final int WRITE_PRESERVING = 0;
    public static final int ASK_USER_NEVER_ZEROS_AUTO = 1;

    public static int safeSyncDecision(boolean hasCurrentConfig) {
        return hasCurrentConfig ? WRITE_PRESERVING
                : ASK_USER_NEVER_ZEROS_AUTO;
    }
}
