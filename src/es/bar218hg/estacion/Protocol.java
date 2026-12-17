package es.bar218hg.estacion;

import java.util.Calendar;
import java.util.UUID;

/** Protocolo BLE de la BAR218HG, extraido de la app original de Oregon Scientific.
 *  Protocolo BLE de la BAR218HG. */
public final class Protocol {
    private Protocol() {}

    private static final String SUFFIX = "-c6a4-11e2-b7a9-0002a5d5c51b";
    public static final UUID SERVICE = UUID.fromString("74e7fe00" + SUFFIX);
    public static final UUID DEVICE_INFO = UUID.fromString("74e78e02" + SUFFIX);
    public static final UUID COMMAND = UUID.fromString("74e78e03" + SUFFIX);
    public static final UUID LOGGER = UUID.fromString("74e78e04" + SUFFIX);
    public static final UUID TH_INDOOR_CH1_3 = UUID.fromString("74e78e10" + SUFFIX);
    public static final UUID TH_CH4_7 = UUID.fromString("74e78e14" + SUFFIX);
    public static final UUID TH_CH8_11 = UUID.fromString("74e78e18" + SUFFIX);
    public static final UUID PRESSURE = UUID.fromString("74e78e20" + SUFFIX);
    public static final UUID SETTINGS = UUID.fromString("74e78e2c" + SUFFIX);

    public static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    public static final UUID DIS_SERVICE = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb");
    public static final UUID MODEL = UUID.fromString("00002a24-0000-1000-8000-00805f9b34fb");
    public static final UUID FIRMWARE = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb");
    public static final UUID HARDWARE = UUID.fromString("00002a27-0000-1000-8000-00805f9b34fb");
    public static final UUID MANUFACTURER = UUID.fromString("00002a29-0000-1000-8000-00805f9b34fb");
    public static final UUID BATTERY_SERVICE = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    public static final UUID BATTERY = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");

    public static String shortUuid(UUID u) {
        if (u == null) return "(sin uuid)";
        String s = u.toString();
        if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805f9b34fb")) {
            return s.substring(4, 8);
        }
        if (s.endsWith(SUFFIX)) {
            return s.substring(0, 8);
        }
        return s;
    }

    public static String knownName(UUID u) {
        if (u == null) return "";
        if (u.equals(DEVICE_INFO)) return "device-info";
        if (u.equals(COMMAND)) return "command/historico";
        if (u.equals(LOGGER)) return "logger";
        if (u.equals(TH_INDOOR_CH1_3)) return "T/H interior+CH1-3";
        if (u.equals(TH_CH4_7)) return "T/H CH4-7";
        if (u.equals(TH_CH8_11)) return "T/H CH8-11";
        if (u.equals(PRESSURE)) return "presion";
        if (u.equals(SETTINGS)) return "settings/hora";
        if (u.equals(MODEL)) return "modelo";
        if (u.equals(FIRMWARE)) return "firmware";
        if (u.equals(HARDWARE)) return "hardware";
        if (u.equals(MANUFACTURER)) return "fabricante";
        if (u.equals(BATTERY)) return "bateria";
        String s = u.toString();
        if (s.startsWith("74e78e11")) return "extra-temp int+CH1-3";
        if (s.startsWith("74e78e15")) return "extra-temp CH4-7";
        if (s.startsWith("74e78e19")) return "extra-temp CH8-11";
        if (s.startsWith("74e78e24")) return "viento";
        if (s.startsWith("74e78e28")) return "lluvia";
        if (s.startsWith("74e78e30")) return "suelo";
        return "";
    }

    public static int i16le(byte[] b, int off) {
        return (short) ((b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8));
    }

    public static int u16le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    /** Temperatura int16 LE /10, NaN si centinela (sin datos / fuera de rango / vacio). */
    public static float decodeTemp(byte[] b, int off) {
        int u = u16le(b, off);
        if (u == 0x7FFF || u == 0x7FFE || u == 0x7FFD || u == 0xFFFF) return Float.NaN;
        int s = i16le(b, off);
        if (s == -1000) return Float.NaN;
        // v4.4: rango fisico plausible; un sensor averiado o un
        // centinela no catalogado no debe quedar archivado como
        // dato real permanente.
        if (s < -600 || s > 700) return Float.NaN;
        return s / 10f;
    }

    /** Humedad 1 byte %, NaN si centinela. */
    public static float decodeHum(byte[] b, int off) {
        int v = b[off] & 0xFF;
        if (v > 100) return Float.NaN; // centinelas e imposibles
        return v;
    }

    /** Presion int16 LE /10 hPa, NaN si centinela. */
    public static float decodePressureLe(byte[] b, int off) {
        int s = i16le(b, off);
        if (s == -1 || s == -2 || s == -3 || s == -1000) return Float.NaN;
        if (s < 3000 || s > 12000) return Float.NaN;
        return s / 10f;
    }

    /** Presion interpretada big-endian (la app original lo hace asi con la
     *  presion corregida por altitud; posible bug, a validar contra hardware). */
    public static float decodePressureBe(byte[] b, int off) {
        int s = (short) (((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF));
        if (s == -1 || s == -2 || s == -3 || s == -1000) return Float.NaN;
        if (s < 3000 || s > 12000) return Float.NaN;
        return s / 10f;
    }

    public static String forecast(int v) {
        switch (v) {
            case 0: return "Parcialmente nuboso";
            case 1: return "Nuboso";
            case 2: return "Lluvia";
            case 3: return "Soleado";
            case 4: return "Nieve";
            case 5: return "Sin datos";
            case 127: return "Sin datos";
            default: return "Desconocido (" + v + ")";
        }
    }

    /** data_type del comando de historico para T/H: interior 0, CH1-10 -> 16..25. */
    public static int historyDataTypeTh(int channel) {
        if (channel == 0) return 0;
        if (channel >= 1 && channel <= 10) return 16 + (channel - 1);
        return -1; // v4.4: nunca aliasar un canal invalido a interior
    }

    public static final int HISTORY_DATA_TYPE_PRESSURE = 1;

    /**
     * Trama SETTINGS de 20 bytes para sincronizar la hora: bytes 1-6 =
     * ano mod 100, mes, dia, hora, minuto, segundo (hora local del movil).
     * Si base es la trama leida de la estacion (20 bytes), se parte de una
     * copia y se sustituyen SOLO esos bytes, preservando status, fase
     * lunar, longitud, latitud y salida/puesta de sol y luna tal cual
     * estuvieran. Si base es null o no mide 20, el resto va a cero, como
     * hacia la app original: eso solo debe usarse tras confirmacion
     * explicita del usuario, porque podria alterar otros ajustes.
     */
    public static byte[] buildSettingsFrame(byte[] base, Calendar cal) {
        byte[] b = new byte[20];
        if (base != null && base.length == 20) {
            System.arraycopy(base, 0, b, 0, 20);
        }
        b[1] = (byte) (cal.get(Calendar.YEAR) % 100);
        b[2] = (byte) (cal.get(Calendar.MONTH) + 1);
        b[3] = (byte) cal.get(Calendar.DAY_OF_MONTH);
        b[4] = (byte) cal.get(Calendar.HOUR_OF_DAY);
        b[5] = (byte) cal.get(Calendar.MINUTE);
        b[6] = (byte) cal.get(Calendar.SECOND);
        return b;
    }

    /**
     * Compara dos tramas SETTINGS fuera de los bytes de fecha/hora
     * (1-6) y del byte 0, que es estado de la estacion y cambia solo
     * (observado en real el 2026-12-16: aviso rojo falso «han cambiado
     * los bytes 0» con la hora bien escrita): devuelve los indices que
     * difieren, para verificar tras
     * sincronizar que el resto de ajustes quedo intacto. Si alguna
     * trama no mide 20 bytes devuelve null (no comparable).
     */
    public static int[] settingsDiffOutsideTime(byte[] before, byte[] after) {
        if (before == null || after == null
                || before.length != 20 || after.length != 20) {
            return null;
        }
        int[] tmp = new int[13];
        int n = 0;
        for (int i = 0; i < 20; i++) {
            if (i <= 6) continue; // 0=estado, 1-6=fecha/hora
            if (before[i] != after[i]) tmp[n++] = i;
        }
        int[] out = new int[n];
        System.arraycopy(tmp, 0, out, 0, n);
        return out;
    }

    /** True si la fecha/hora de la trama (bytes 1-6) coincide con
     *  ahora dentro de la tolerancia (v4.4: verificar la hora
     *  escrita, no solo que el resto no cambio). */
    public static boolean settingsTimeMatchesNow(byte[] b,
                                                 long toleranceMs) {
        if (b == null || b.length != 20) return false;
        int year = 2000 + (b[1] & 0xFF);
        int month = b[2] & 0xFF, day = b[3] & 0xFF;
        int hour = b[4] & 0xFF, min = b[5] & 0xFF, sec = b[6] & 0xFF;
        if (month < 1 || month > 12 || day < 1 || day > 31
                || hour > 23 || min > 59 || sec > 60) return false;
        Calendar cal = Calendar.getInstance();
        cal.setLenient(false);
        try {
            cal.set(year, month - 1, day, hour, min, sec);
            cal.set(Calendar.MILLISECOND, 0);
            long diff = Math.abs(cal.getTimeInMillis()
                    - System.currentTimeMillis());
            return diff <= toleranceMs;
        } catch (Exception e) {
            return false;
        }
    }

    /** Hex de una trama SETTINGS para texto compartible (diagnostico
     *  copiable, registro, tramas crudas): enmascara los bytes 8-19
     *  (longitud, latitud y salida/puesta de sol y luna, de donde se
     *  podria inferir la ubicacion de la estacion). La trama real no
     *  se toca: dentro de la app se conserva entera para sincronizar
     *  la hora preservando el resto de ajustes. */
    public static String hexSettingsMasked(byte[] b) {
        if (b == null) return "(null)";
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(b.length, 64);
        for (int i = 0; i < shown; i++) {
            if (i > 0) sb.append(' ');
            if (i >= 8 && i <= 19) sb.append("XX");
            else sb.append(String.format("%02X", b[i] & 0xFF));
        }
        if (b.length > shown) {
            sb.append(" …(").append(b.length).append(" bytes)");
        }
        return sb.toString();
    }

    /** Hex para diagnostico segun la caracteristica: SETTINGS va
     *  siempre enmascarada; el resto, tal cual. */
    public static String hexDiagnostic(UUID uuid, byte[] b) {
        return uuid != null && SETTINGS.equals(uuid)
                ? hexSettingsMasked(b) : hex(b);
    }

    /** ¿La lista de servicios descubiertos incluye el servicio
     *  propietario de la BAR218HG? Solo entonces el dispositivo se
     *  guarda como estacion conocida. */
    public static boolean hasStationService(java.util.Collection<UUID> services) {
        return services != null && services.contains(SERVICE);
    }

    /**
     * Perfil esperado dentro del servicio propietario (M1).
     * El protocolo no tiene autenticacion ni bonding posible:
     * un dispositivo cercano puede anunciar la misma MAC y
     * clonar estos UUID y la app no puede distinguirlo de la
     * estacion real. Esto es una limitacion inherente del
     * protocolo, documentada aqui dentro; no se puede cerrar
     * sin que la estacion firme nada. Lo razonable que si se
     * hace: exigir el conjunto completo de caracteristicas
     * esenciales dentro del servicio propietario, sin
     * duplicados, antes de guardar identidad, descargar o
     * sincronizar la hora; ignorar UUID propietarios que
     * aparezcan en otros servicios; y casar callbacks por
     * instancia, no solo por UUID. Un clon completo seguiria
     * pasando: la defensa real es fisica (quien esta cerca).
     */
    public static final UUID[] REQUIRED_CHARS = {
        DEVICE_INFO, COMMAND, TH_INDOOR_CH1_3, PRESSURE, SETTINGS
    };

    /** counts: UUID -> veces que aparece en el servicio
     *  propietario. True solo si estan todas las esenciales
     *  exactamente una vez. */
    public static boolean stationProfileOk(
            java.util.Map<UUID, Integer> counts) {
        if (counts == null) return false;
        for (UUID required : REQUIRED_CHARS) {
            Integer n = counts.get(required);
            if (n == null || n.intValue() != 1) return false;
        }
        return true;
    }

    /** ¿UUID propietario? Solo vale dentro de SERVICE. */
    public static boolean isProprietary(UUID uuid) {
        return uuid != null && uuid.toString().endsWith(SUFFIX);
    }

    /** Direccion Bluetooth para registro/diagnostico: nunca en claro. */
    public static String maskedAddress(String address) {
        return address == null ? "(sin direccion)" : "XX:XX:XX:XX:XX:XX";
    }

    public static String hex(byte[] b) {
        if (b == null) return "(null)";
        // Acotado: una trama enorme de un dispositivo ajeno no
        // infla el diagnostico (M2/M3).
        int shown = Math.min(b.length, 64);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < shown; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format("%02X", b[i] & 0xFF));
        }
        if (b.length > shown) {
            sb.append(" …(").append(b.length).append(" bytes)");
        }
        return sb.toString();
    }
}
