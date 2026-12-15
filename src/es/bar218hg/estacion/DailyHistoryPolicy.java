package es.bar218hg.estacion;

import java.util.Calendar;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regla v3.15 de el usuario: el historico solo se intenta descargar
 * automaticamente en la primera conexion de cada dia natural local,
 * por estacion. Despues solo con el boton manual, que ademas
 * reconecta si hace falta. La unica excepcion automatica posterior
 * es el cambio de pilas/reloj perdido ya existente: ajustar la hora
 * y descargar sin que el usuario pulse nada.
 *
 * Clase pura sin Android: MainActivity persiste el intento antes de
 * pedir la primera trama, de modo que reiniciar la app, reconectar o
 * cortar la descarga no convierte el mismo dia en otro intento
 * automatico. Los reintentos internos de una cola son el mismo
 * intento.
 */
public final class DailyHistoryPolicy {
    private DailyHistoryPolicy() {}

    // Origen de una cola de descarga.
    public static final int ORIGIN_AUTO_DAILY = 0;
    public static final int ORIGIN_MANUAL = 1;
    public static final int ORIGIN_BATTERY_EXCEPTION = 2;

    // Estado persistido del intento de hoy.
    public static final String STATE_RUNNING = "en_curso";
    public static final String STATE_COMPLETE = "completa";
    public static final String STATE_INCOMPLETE = "incompleta";
    public static final String STATE_NO_DATA = "sin_datos";
    public static final String STATE_INTERRUPTED = "interrumpida";
    public static final String STATE_MIGRATED = "migrada";

    // Que hacer al pulsar el boton manual.
    public static final int MANUAL_DOWNLOAD_NOW = 0;
    public static final int MANUAL_RECONNECT_THEN_DOWNLOAD = 1;
    public static final int MANUAL_WAIT_FOR_CONNECTION = 2;
    public static final int MANUAL_NO_KNOWN_STATION = 3;
    public static final int MANUAL_WAIT_FOR_CLOCK = 4;

    private static final Pattern DETAIL_DATE = Pattern.compile(
            "(\\d{2})/(\\d{2})/(\\d{4})\\s+\\d{2}:\\d{2}");
    private static final Pattern SUMMARY_DATE = Pattern.compile(
            "histórico:\\s*(\\d{2})/(\\d{2})\\s+\\d{2}:\\d{2}");

    /** Fecha local yyyy-MM-dd de un instante en la zona del movil. */
    public static String localDate(long epochMs, TimeZone zone) {
        Calendar cal = Calendar.getInstance(
                zone == null ? TimeZone.getDefault() : zone);
        cal.setTimeInMillis(epochMs);
        return String.format(java.util.Locale.ROOT, "%04d-%02d-%02d",
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH));
    }

    /** Clave de preferencias del intento, separada por estacion. */
    public static String attemptKey(String stationKey) {
        return "historico_intento_dia_" + safeStation(stationKey);
    }

    /** Clave de preferencias del estado del intento. */
    public static String stateKey(String stationKey) {
        return "historico_intento_estado_" + safeStation(stationKey);
    }

    private static String safeStation(String stationKey) {
        if (stationKey == null || stationKey.length() == 0) {
            return "sin_identificar";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < stationKey.length() && sb.length() < 40; i++) {
            char c = stationKey.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "sin_identificar" : sb.toString();
    }

    /** ¿Ya consta un intento de descarga en este dia local? */
    public static boolean attemptedToday(String attemptDate, String today) {
        return today != null && today.equals(attemptDate);
    }

    /**
     * ¿Debe arrancar ahora la descarga automatica ordinaria?
     * Solo si hoy aun no consta intento. El cambio de pilas es la
     * excepcion expresa y descarga aunque ya hubiera intento hoy.
     * Si hay una descarga manual pendiente de reconexion, esa es la
     * unica cola de esta conexion y no debe duplicarse con la
     * automatica ordinaria.
     */
    public static boolean shouldAutoDownload(String attemptDate,
                                             String today,
                                             boolean batteryException,
                                             boolean manualPending) {
        if (batteryException) return true;
        if (manualPending) return false;
        return !attemptedToday(attemptDate, today);
    }

    /** El boton manual siempre puede forzar otra descarga. */
    public static boolean shouldManualDownload(boolean alreadyAttemptedToday) {
        return true;
    }

    /**
     * Decision al pulsar «Descargar historico»: conectado y con la
     * hora ya comprobada descarga ya; conectado pero aun comprobando
     * hora/ajustandola espera a esa decision; desconectado con
     * estacion conocida reconecta y despues descarga sin otro toque;
     * si ya estaba reconectando, se engancha a esa reconexion.
     */
    public static int manualAction(boolean connected,
                                   boolean clockDecisionPending,
                                   boolean knownStation,
                                   boolean reconnectInProgress) {
        if (connected) {
            return clockDecisionPending
                    ? MANUAL_WAIT_FOR_CLOCK : MANUAL_DOWNLOAD_NOW;
        }
        if (reconnectInProgress) return MANUAL_WAIT_FOR_CONNECTION;
        return knownStation
                ? MANUAL_RECONNECT_THEN_DOWNLOAD
                : MANUAL_NO_KNOWN_STATION;
    }

    /**
     * Migracion al actualizar a v3.15: si el detalle persistido de la
     * ultima descarga (v3.11+) o, en su defecto, el resumen visible
     * ya constan de hoy, hoy no se hace otra automatica innecesaria.
     * Devuelve el estado a persistir, o null si no consta de hoy.
     */
    public static String migratedStateForToday(String summary,
                                               String detail,
                                               String today) {
        if (today == null || today.length() != 10) return null;
        String detailDate = dateFromDetail(detail);
        if (detailDate != null) {
            if (!today.equals(detailDate)) return null;
            return stateFromDetail(detail);
        }
        if (summary != null) {
            Matcher m = SUMMARY_DATE.matcher(summary);
            if (m.find()) {
                String ddMm = m.group(1) + "/" + m.group(2);
                String todayDdMm = today.substring(8, 10) + "/"
                        + today.substring(5, 7);
                if (todayDdMm.equals(ddMm)) {
                    return summary.contains("INCOMPLETA")
                            ? STATE_INCOMPLETE : STATE_MIGRATED;
                }
            }
        }
        return null;
    }

    /** Primera fecha dd/MM/yyyy del detalle, como yyyy-MM-dd. */
    public static String dateFromDetail(String detail) {
        if (detail == null) return null;
        Matcher m = DETAIL_DATE.matcher(detail);
        if (!m.find()) return null;
        return m.group(3) + "-" + m.group(2) + "-" + m.group(1);
    }

    private static String stateFromDetail(String detail) {
        String d = detail == null ? "" : detail;
        if (d.contains("Cola interrumpida")
                || d.contains("interrumpida:")) {
            return STATE_INTERRUPTED;
        }
        if (d.contains("INCOMPLETA") || d.contains("incompletos:")
                && !d.contains("incompletos: -")) {
            return STATE_INCOMPLETE;
        }
        return STATE_MIGRATED;
    }

    /** ¿El estado de hoy exige avisar de que no se reintentara solo? */
    public static boolean needsManualRetryWarning(String state) {
        return STATE_INCOMPLETE.equals(state)
                || STATE_INTERRUPTED.equals(state)
                || STATE_NO_DATA.equals(state)
                || STATE_RUNNING.equals(state);
    }
}
