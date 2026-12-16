import es.bar218hg.estacion.HistoryGuard;
import java.util.Calendar;
import java.util.TimeZone;

/** Tests sintéticos v3.1: detección de reloj perdido tras cambio de
 *  pilas. Solo informa en diagnóstico; ya no pausa el histórico
 *  (la protección es muestra a muestra, ver TestHistoryMerge). */
public class TestHistoryGuard {
    static void check(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    /** Trama SETTINGS de 20 bytes con la fecha/hora dada en bytes 1-6. */
    static byte[] frame(int year, int month, int day,
                        int hour, int minute, int second) {
        byte[] b = new byte[20];
        b[1] = (byte) (year % 100);
        b[2] = (byte) month;
        b[3] = (byte) day;
        b[4] = (byte) hour;
        b[5] = (byte) minute;
        b[6] = (byte) second;
        return b;
    }

    static byte[] frameAt(long ms, TimeZone zone) {
        Calendar cal = Calendar.getInstance(zone);
        cal.setTimeInMillis(ms);
        return frame(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND));
    }

    public static void main(String[] args) {
        // Diagnostico compartible: coordenadas enmascaradas (v3.22).
        byte[] sf = frame(2026, 12, 15, 23, 0, 0);
        for (int i = 8; i < 20; i++) sf[i] = (byte) (0xA0 + i);
        String masked = es.bar218hg.estacion.Protocol.hexSettingsMasked(sf);
        check(masked.contains("XX"), "settings enmascarada lleva XX");
        check(!masked.contains("A8") && !masked.contains("A9")
                && !masked.contains("AA") && !masked.contains("AB"),
                "longitud/latitud no salen en el diagnostico");
        check(masked.startsWith("00 1A 0C 0F 17 00 00 00 XX"),
                "fecha/hora visibles, coordenadas no: " + masked);
        check(es.bar218hg.estacion.Protocol.hexDiagnostic(
                es.bar218hg.estacion.Protocol.SETTINGS, sf).equals(masked),
                "hexDiagnostic enmascara SETTINGS");
        check(es.bar218hg.estacion.Protocol.hexDiagnostic(
                es.bar218hg.estacion.Protocol.PRESSURE, sf)
                .contains("A8"),
                "hexDiagnostic no toca otras caracteristicas");
        check(sf[8] == (byte) 0xA8 && sf[11] == (byte) 0xAB,
                "la trama real no se modifica al enmascarar");
        // Regresion v3.22->v3.23: el detalle de una operacion de
        // descriptor CCCD no tiene caracteristica en op.chr; el hex de
        // diagnostico no debe lanzar NPE ni impedir la suscripcion.
        check(es.bar218hg.estacion.Protocol.hexDiagnostic(null,
                new byte[]{1, 0}).equals("01 00"),
                "hexDiagnostic sin uuid no lanza NPE (CCCD)");
        // Regresion v3.24: la direccion Bluetooth nunca sale en claro
        // en registro ni diagnostico copiable.
        String maskedAddr = es.bar218hg.estacion.Protocol.maskedAddress(
                "AA:BB:CC:DD:EE:FF");
        check(!maskedAddr.contains("AA") && !maskedAddr.contains("FF")
                && maskedAddr.contains("XX"),
                "direccion Bluetooth enmascarada: " + maskedAddr);
        check(es.bar218hg.estacion.Protocol.maskedAddress(null)
                .contains("sin direccion"),
                "direccion nula sin NPE");
        // Validacion de estacion por servicio propietario (v3.22).
        java.util.List<java.util.UUID> withStation =
                java.util.Arrays.asList(
                        es.bar218hg.estacion.Protocol.DIS_SERVICE,
                        es.bar218hg.estacion.Protocol.SERVICE);
        java.util.List<java.util.UUID> withoutStation =
                java.util.Arrays.asList(
                        es.bar218hg.estacion.Protocol.DIS_SERVICE,
                        es.bar218hg.estacion.Protocol.BATTERY_SERVICE);
        check(es.bar218hg.estacion.Protocol.hasStationService(withStation),
                "servicio BAR218HG presente: es la estacion");
        check(!es.bar218hg.estacion.Protocol.hasStationService(
                withoutStation),
                "sin servicio BAR218HG: no se guarda como estacion");
        check(!es.bar218hg.estacion.Protocol.hasStationService(null),
                "sin servicios: no es la estacion");
        TimeZone mad = TimeZone.getTimeZone("Europe/Madrid");
        Calendar cal = Calendar.getInstance(mad);
        cal.clear();
        cal.set(2026, Calendar.DECEMBER, 13, 16, 31, 0);
        long now = cal.getTimeInMillis();
        long hour = 3600000L;
        
        // Hora correcta: importa
        check(!HistoryGuard.clockLost(frameAt(now, mad), now, mad),
                "hora exacta: reloj bien");
        // Desfase de 1 h en ambos sentidos: importa
        check(!HistoryGuard.clockLost(frameAt(now - hour, mad), now, mad),
                "desfase de 1 h atrás: importa");
        check(!HistoryGuard.clockLost(frameAt(now + hour, mad), now, mad),
                "desfase de 1 h adelante: importa");
        // Exactamente 2 h: importa (tiene que ser MÁS de 2 horas)
        check(!HistoryGuard.clockLost(frameAt(now - 2 * hour, mad), now, mad),
                "desfase de 2 h exactas atrás: importa");
        check(!HistoryGuard.clockLost(frameAt(now + 2 * hour, mad), now, mad),
                "desfase de 2 h exactas adelante: importa");
        // 2 h + 1 min: pausa, en ambos sentidos
        check(HistoryGuard.clockLost(frameAt(now - 2 * hour - 60000, mad), now, mad),
                "desfase de 2 h 1 min atrás: reloj perdido");
        check(HistoryGuard.clockLost(frameAt(now + 2 * hour + 60000, mad), now, mad),
                "desfase de 2 h 1 min adelante: reloj perdido");
        // Reloj a cero tras cambio de pilas (fecha por defecto antigua)
        check(HistoryGuard.clockLost(frame(2020, 1, 1, 0, 0, 0), now, mad),
                "fecha antigua de reloj reiniciado: reloj perdido");
        // Fechas absurdas/inválidas: pausa
        check(HistoryGuard.clockLost(frame(2026, 0, 13, 16, 31, 0), now, mad),
                "mes 0: reloj perdido");
        check(HistoryGuard.clockLost(frame(2026, 13, 13, 16, 31, 0), now, mad),
                "mes 13: reloj perdido");
        check(HistoryGuard.clockLost(frame(2026, 12, 0, 16, 31, 0), now, mad),
                "día 0: reloj perdido");
        check(HistoryGuard.clockLost(frame(2026, 12, 32, 16, 31, 0), now, mad),
                "día 32: reloj perdido");
        check(HistoryGuard.clockLost(frame(2026, 2, 31, 16, 31, 0), now, mad),
                "31 de febrero: reloj perdido");
        check(HistoryGuard.clockLost(frame(2026, 12, 13, 24, 31, 0), now, mad),
                "hora 24: reloj perdido");
        check(HistoryGuard.clockLost(frame(2026, 12, 13, 16, 60, 0), now, mad),
                "minuto 60: reloj perdido");
        check(HistoryGuard.clockLost(new byte[19], now, mad),
                "trama de 19 bytes: reloj perdido");

        // Decisión automática v3.1: cambio de pilas siempre, ajuste
        // diario solo en la primera conexión del día.
        check(HistoryGuard.syncDecision(frameAt(now, mad), now, mad,
                        null, "2026-12-13") == HistoryGuard.SYNC_DAILY,
                "primera conexión del día: ajuste diario");
        check(HistoryGuard.syncDecision(frameAt(now, mad), now, mad,
                        "2026-12-12", "2026-12-13")
                        == HistoryGuard.SYNC_DAILY,
                "día nuevo: ajuste diario");
        check(HistoryGuard.syncDecision(frameAt(now, mad), now, mad,
                        "2026-12-13", "2026-12-13")
                        == HistoryGuard.SYNC_NONE,
                "segunda conexión del mismo día: no repetir");
        check(HistoryGuard.syncDecision(frameAt(now - 3 * hour, mad),
                        now, mad, "2026-12-13", "2026-12-13")
                        == HistoryGuard.SYNC_BATTERY,
                "cambio de pilas: sincroniza aunque ya se ajustara hoy");
        check(HistoryGuard.syncDecision(frame(2020, 1, 1, 0, 0, 0),
                        now, mad, "2026-12-13", "2026-12-13")
                        == HistoryGuard.SYNC_BATTERY,
                "fecha absurda: cambio de pilas siempre");
        check(HistoryGuard.syncDecision(null, now, mad,
                        null, "2026-12-13") == HistoryGuard.SYNC_DAILY,
                "sin trama y primera conexión: intento diario");
        check(HistoryGuard.syncDecision(null, now, mad,
                        "2026-12-13", "2026-12-13")
                        == HistoryGuard.SYNC_NONE,
                "sin trama y ya ajustado hoy: nada");
        check(HistoryGuard.dailySyncDue(null, "2026-12-13")
                        && !HistoryGuard.dailySyncDue("2026-12-13",
                                "2026-12-13"),
                "dailySyncDue: nunca sincronizado sí, hoy no");

        // Escritura segura: nunca a ciegas con ceros automáticamente.
        check(HistoryGuard.safeSyncDecision(true)
                        == HistoryGuard.WRITE_PRESERVING,
                "con configuración actual: escribir preservando ajustes");
        check(HistoryGuard.safeSyncDecision(false)
                        == HistoryGuard.ASK_USER_NEVER_ZEROS_AUTO,
                "sin configuración: preguntar, nunca ceros automático");

        System.out.println("TestHistoryGuard: todos los tests en verde");
    }
}
