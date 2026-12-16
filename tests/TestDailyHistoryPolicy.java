import es.bar218hg.estacion.DailyHistoryPolicy;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;
import java.util.TimeZone;

/**
 * Tests v3.15: historico automatico solo en la primera conexion
 * del dia natural local por estacion; despues boton manual, que
 * reconecta si hace falta. Excepcion: cambio de pilas.
 */
public class TestDailyHistoryPolicy {
    static int checks = 0;

    static void check(boolean c, String msg) {
        checks++;
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    static long at(TimeZone zone, int year, int month, int day,
                   int hour, int minute) {
        Calendar cal = Calendar.getInstance(zone);
        cal.clear();
        cal.set(year, month - 1, day, hour, minute, 0);
        return cal.getTimeInMillis();
    }

    public static void main(String[] args) {
        TimeZone mad = TimeZone.getTimeZone("Europe/Madrid");
        String today = "2026-12-15";
        String yesterday = "2026-12-14";

        // Primera conexion descarga; segunda no; reiniciar la app
        // lee la misma fecha persistida y tampoco repite.
        Map<String, String> prefs = new HashMap<String, String>();
        String stationA = "est_0123456789abcdef";
        String stationB = "est_fedcba9876543210";
        check(DailyHistoryPolicy.shouldAutoDownload(
                        prefs.get(DailyHistoryPolicy.attemptKey(stationA)),
                        today, false, false),
                "primera conexion del dia: descarga automatica");
        prefs.put(DailyHistoryPolicy.attemptKey(stationA), today);
        prefs.put(DailyHistoryPolicy.stateKey(stationA),
                DailyHistoryPolicy.STATE_COMPLETE);
        check(!DailyHistoryPolicy.shouldAutoDownload(
                        prefs.get(DailyHistoryPolicy.attemptKey(stationA)),
                        today, false, false),
                "segunda conexion del dia: solo datos en vivo");
        Map<String, String> afterRestart =
                new HashMap<String, String>(prefs);
        check(!DailyHistoryPolicy.shouldAutoDownload(
                        afterRestart.get(
                                DailyHistoryPolicy.attemptKey(stationA)),
                        today, false, false),
                "reinicio de app el mismo dia: no repite automatica");
        check(DailyHistoryPolicy.shouldAutoDownload(
                        prefs.get(DailyHistoryPolicy.attemptKey(stationA)),
                        "2026-12-16", false, false),
                "cambio de dia: vuelve a descargar automaticamente");
        check(DailyHistoryPolicy.shouldAutoDownload(
                        yesterday, today, false, false),
                "intento de ayer no bloquea hoy");

        // Dos estaciones separadas: el intento de A no bloquea B.
        check(!DailyHistoryPolicy.attemptKey(stationA).equals(
                        DailyHistoryPolicy.attemptKey(stationB)),
                "claves de intento separadas por estacion");
        check(DailyHistoryPolicy.shouldAutoDownload(
                        prefs.get(DailyHistoryPolicy.attemptKey(stationB)),
                        today, false, false),
                "otra estacion: su primera conexion del dia descarga");
        prefs.put(DailyHistoryPolicy.attemptKey(stationB), today);
        check(!DailyHistoryPolicy.shouldAutoDownload(
                        prefs.get(DailyHistoryPolicy.attemptKey(stationB)),
                        today, false, false),
                "otra estacion: segunda conexion no repite");

        // Boton manual: segunda y tercera vez siempre puede forzar.
        check(DailyHistoryPolicy.shouldManualDownload(true),
                "boton manual tras automatica: descarga");
        check(DailyHistoryPolicy.shouldManualDownload(true),
                "boton manual tercera vez: descarga");
        check(DailyHistoryPolicy.shouldManualDownload(false),
                "boton manual antes de automatica: descarga");

        // Incompleta/interrumpida/sin datos/en curso al cortarse:
        // no reintento automatico al reconectar; aviso y boton.
        String[] badStates = {
                DailyHistoryPolicy.STATE_INCOMPLETE,
                DailyHistoryPolicy.STATE_INTERRUPTED,
                DailyHistoryPolicy.STATE_NO_DATA,
                DailyHistoryPolicy.STATE_RUNNING};
        for (int i = 0; i < badStates.length; i++) {
            check(!DailyHistoryPolicy.shouldAutoDownload(
                            today, today, false, false)
                            && DailyHistoryPolicy
                                    .needsManualRetryWarning(badStates[i]),
                    "estado " + badStates[i]
                            + ": no reintenta sola y avisa");
        }
        check(!DailyHistoryPolicy.needsManualRetryWarning(
                        DailyHistoryPolicy.STATE_COMPLETE),
                "completa: sin aviso de reintento manual");

        // Excepcion cambio de pilas: descarga aunque ya hubiera
        // intento hoy, tambien si habia manual pendiente (una cola).
        check(DailyHistoryPolicy.shouldAutoDownload(
                        today, today, true, false),
                "cambio de pilas: excepcion descarga aunque ya conste hoy");
        check(DailyHistoryPolicy.shouldAutoDownload(
                        today, today, true, true),
                "cambio de pilas con manual pendiente: una sola cola");
        check(!DailyHistoryPolicy.shouldAutoDownload(
                        yesterday, today, false, true),
                "manual pendiente: no duplicar con automatica ordinaria");

        // Boton manual segun conexion.
        check(DailyHistoryPolicy.manualAction(true, false, true, false)
                        == DailyHistoryPolicy.MANUAL_DOWNLOAD_NOW,
                "boton conectado: descarga directo");
        check(DailyHistoryPolicy.manualAction(true, true, true, false)
                        == DailyHistoryPolicy.MANUAL_WAIT_FOR_CLOCK,
                "boton conectado comprobando hora: espera y descarga");
        check(DailyHistoryPolicy.manualAction(false, false, true, false)
                        == DailyHistoryPolicy
                                .MANUAL_RECONNECT_THEN_DOWNLOAD,
                "boton desconectado con conocida: reconecta y descarga");
        check(DailyHistoryPolicy.manualAction(false, false, true, true)
                        == DailyHistoryPolicy
                                .MANUAL_WAIT_FOR_CONNECTION,
                "boton ya reconectando: se engancha sin duplicar");
        check(DailyHistoryPolicy.manualAction(false, false, false, false)
                        == DailyHistoryPolicy.MANUAL_NO_KNOWN_STATION,
                "boton sin estacion conocida: error claro");
        check(DailyHistoryPolicy.manualAction(false, false, false, true)
                        == DailyHistoryPolicy
                                .MANUAL_WAIT_FOR_CONNECTION,
                "boton buscando ya: espera a esa busqueda");

        // Dia natural local, medianoche y DST Europe/Madrid.
        check("2026-12-14".equals(DailyHistoryPolicy.localDate(
                        at(mad, 2026, 12, 14, 23, 59), mad)),
                "23:59 sigue siendo el mismo dia local");
        check("2026-12-15".equals(DailyHistoryPolicy.localDate(
                        at(mad, 2026, 12, 15, 0, 0), mad)),
                "00:00 ya es el dia siguiente local");
        check("2026-03-29".equals(DailyHistoryPolicy.localDate(
                        at(mad, 2026, 3, 29, 1, 59), mad))
                        && "2026-03-29".equals(
                                DailyHistoryPolicy.localDate(
                                        at(mad, 2026, 3, 29, 3, 0), mad)),
                "DST primavera: salto 02:00 no cambia el dia");
        check("2026-10-25".equals(DailyHistoryPolicy.localDate(
                        at(mad, 2026, 10, 25, 1, 59), mad))
                        && "2026-10-25".equals(
                                DailyHistoryPolicy.localDate(
                                        at(mad, 2026, 10, 25, 3, 0), mad)),
                "DST otono: hora repetida sigue en el mismo dia");
        check("2026-10-26".equals(DailyHistoryPolicy.localDate(
                        at(mad, 2026, 10, 26, 0, 1), mad)),
                "DST otono: tras medianoche es otro dia");

        // Migracion al actualizar: detalle/resumen de hoy evitan
        // otra automatica; de ayer no.
        String detailToday = "Descarga automática iniciada "
                + "15/12/2026 00:10:00\nFin de cola: 15/12/2026 "
                + "00:11:00 · completos: Interior · incompletos: - "
                + "· sin datos: -";
        check(DailyHistoryPolicy.STATE_MIGRATED.equals(
                        DailyHistoryPolicy.migratedStateForToday(
                                null, detailToday, today)),
                "migracion: detalle de hoy evita automatica extra");
        String detailIncomplete = "Descarga manual iniciada "
                + "15/12/2026 00:10:00\nFin de cola: 15/12/2026 "
                + "00:11:00 · completos: Interior · incompletos: "
                + "Exterior · sin datos: -";
        check(DailyHistoryPolicy.STATE_INCOMPLETE.equals(
                        DailyHistoryPolicy.migratedStateForToday(
                                null, detailIncomplete, today)),
                "migracion: detalle incompleto de hoy se conserva");
        String detailInterrupted = "Descarga automática iniciada "
                + "15/12/2026 00:10:00\nCola interrumpida: se perdió "
                + "la conexión";
        check(DailyHistoryPolicy.STATE_INTERRUPTED.equals(
                        DailyHistoryPolicy.migratedStateForToday(
                                null, detailInterrupted, today)),
                "migracion: interrumpida de hoy no reintenta sola");
        check(DailyHistoryPolicy.migratedStateForToday(
                        null, detailToday.replace("15/12/2026",
                                "14/12/2026"), today) == null,
                "migracion: detalle de ayer no bloquea hoy");
        check(DailyHistoryPolicy.STATE_MIGRATED.equals(
                        DailyHistoryPolicy.migratedStateForToday(
                                "Última descarga del histórico: 15/12 "
                                        + "00:10 · Interior · 3 datos "
                                        + "nuevos", null, today)),
                "migracion: resumen de hoy evita automatica extra");
        check(DailyHistoryPolicy.migratedStateForToday(
                        "Última descarga del histórico: 14/12 23:10 "
                                + "· Interior · 3 datos nuevos",
                        null, today) == null,
                "migracion: resumen de ayer no bloquea hoy");
        check(DailyHistoryPolicy.migratedStateForToday(
                        null, null, today) == null,
                "migracion: sin constancia, primera conexion descarga");

        System.out.println("TestDailyHistoryPolicy: " + checks
                + " comprobaciones en verde");
    }
}
