package es.bar218hg.estacion;

/** Reglas puras de texto de interfaz: nada cortado ni partido. */
public final class UiTextLogic {
    private UiTextLogic() {}

    /** Une numero y unidad con espacio inseparable. */
    public static String keepUnitsTogether(String s) {
        if (s == null) return "";
        return s.replaceAll("([0-9]) (%|°C|hPa|mm|km/h|min|h|d)(?![A-Za-zÁÉÍÓÚáéíóú])",
                "$1\u00A0$2")
                .replaceAll("([0-9]) (% HR)(?![A-Za-z])", "$1\u00A0$2");
    }

    /** Edad legible: 48 min, 2 h 50 min, 1 d 3 h. */
    public static String ageText(long ageMin) {
        long min = Math.max(0, ageMin);
        if (min < 60) return min + " min";
        if (min < 1440) {
            long h = min / 60;
            long m = min % 60;
            return m == 0 ? h + " h" : h + " h " + m + " min";
        }
        long d = min / 1440;
        long h = (min % 1440) / 60;
        return h == 0 ? d + " d" : d + " d " + h + " h";
    }

    public static String confidence(String label, int pct, long ageMin) {
        String s = "Confianza " + label + " · " + pct + " %";
        if (ageMin > 30) s += "\nDatos de hace " + ageText(ageMin);
        else if (ageMin < 0) s += "\nSin datos recientes";
        return keepUnitsTogether(s);
    }

    /**
     * v4.15: si se muestra la ultima prevision valida retenida,
     * su edad va en amarillo, en su propia linea y entera:
     * «Prevision de hace 2 h 50 min», corta para caber
     * en una linea sin envolver ni tapar el subtitulo (v4.16).
     */
    public static String forecastConfidence(String label, int pct,
            long dataAgeMin, boolean held, long forecastAgeMin) {
        if (!held) return confidence(label, pct, dataAgeMin);
        String age = ageText(Math.max(1, forecastAgeMin));
        return keepUnitsTogether("Confianza " + label + " · " + pct
                + " %\nPrevisión de hace " + age);
    }


    /** Tamano que cabe; nunca por debajo del minimo legible. */
    public static float fittedSp(float baseSp, float minSp,
                                 float availablePx, float widthAtBasePx) {
        if (availablePx <= 0 || widthAtBasePx <= availablePx) return baseSp;
        return Math.max(minSp, baseSp * availablePx / widthAtBasePx);
    }

    // Icono de bateria del sensor: la estacion solo da un bit
    // de baja, no porcentaje. Tres estados, sin inventar nivel.
    public static final int BATTERY_UNKNOWN = 0; // nunca se supo: «?»
    public static final int BATTERY_OK = 1;      // bit 0: verde lleno
    public static final int BATTERY_LOW = 2;     // bit 1: rojo con «!»

    // v4.14: el ultimo estado conocido no caduca; aguanta
    // hasta conectar de nuevo. Solo «?» si nunca llego la
    // trama de info del dispositivo para ese canal.
    public static int batteryState(boolean known, boolean low) {
        if (!known) return BATTERY_UNKNOWN;
        return low ? BATTERY_LOW : BATTERY_OK;
    }

    /** Mascara de canales 1-10 cuyo bit de bateria se conoce. */
    public static final int BATTERY_CHANNELS_MASK = 0x3FF;
    // v4.18: bit 10 = bateria de la base (tarjeta Interior),
    // mismo criterio que los sensores. Las mascaras guardadas
    // por versiones anteriores se siguen leyendo igual.
    public static final int BATTERY_BASE_BIT = 1 << 10;
    public static final int BATTERY_ALL_MASK =
            BATTERY_CHANNELS_MASK | BATTERY_BASE_BIT;

    /** Codifica conocido/baja para persistir entre aperturas. */
    public static String encodeBattery(int knownMask, int lowMask) {
        knownMask &= BATTERY_ALL_MASK;
        lowMask &= knownMask;
        return knownMask + ":" + lowMask;
    }

    /** Devuelve {conocido, baja}; texto corrupto = nada conocido. */
    public static int[] decodeBattery(String s) {
        int[] out = {0, 0};
        if (s == null) return out;
        int colon = s.indexOf(':');
        if (colon <= 0 || colon != s.lastIndexOf(':')) return out;
        try {
            int known = Integer.parseInt(s.substring(0, colon));
            int low = Integer.parseInt(s.substring(colon + 1));
            if (known < 0 || low < 0
                    || (known & ~BATTERY_ALL_MASK) != 0
                    || (low & ~known) != 0) return out;
            out[0] = known;
            out[1] = low;
            return out;
        } catch (NumberFormatException e) {
            return out;
        }
    }

    // v4.17: ultimos min/max de la estacion por sensor, para
    // que las lineas «Temp min/max» y «Hum. min/max» sigan
    // saliendo al reabrir sin conectar. Sin inventar: lo que
    // no se supo o viene corrupto queda NaN y no se pinta.
    public static String encodeMinMax(float tMin, float tMax,
                                      float hMin, float hMax) {
        return enc(tMin) + "," + enc(tMax) + ","
                + enc(hMin) + "," + enc(hMax);
    }

    private static String enc(float v) {
        return Float.isNaN(v) || Float.isInfinite(v)
                ? "" : String.valueOf(v);
    }

    /** Devuelve {tMin,tMax,hMin,hMax}; NaN si no se sabe. */
    public static float[] decodeMinMax(String s) {
        float[] out = {Float.NaN, Float.NaN,
                Float.NaN, Float.NaN};
        if (s == null) return out;
        String[] parts = s.split(",", -1);
        if (parts.length != 4) return out;
        try {
            for (int i = 0; i < 4; i++) {
                if (parts[i].length() == 0) continue;
                float v = Float.parseFloat(parts[i]);
                float lo = i < 2 ? -60f : 0f;
                float hi = i < 2 ? 60f : 100f;
                if (Float.isNaN(v) || Float.isInfinite(v)
                        || v < lo || v > hi) return out;
                out[i] = v;
            }
        } catch (NumberFormatException e) {
            return new float[]{Float.NaN, Float.NaN,
                    Float.NaN, Float.NaN};
        }
        if (!Float.isNaN(out[0]) && !Float.isNaN(out[1])
                && out[0] > out[1]) {
            out[0] = Float.NaN; out[1] = Float.NaN;
        }
        if (!Float.isNaN(out[2]) && !Float.isNaN(out[3])
                && out[2] > out[3]) {
            out[2] = Float.NaN; out[3] = Float.NaN;
        }
        return out;
    }

    /** true si a ese ancho el texto cabe en una linea sin partir. */
    public static boolean fitsOneLine(float availablePx, float widthPx) {
        return availablePx > 0 && widthPx <= availablePx;
    }
}
