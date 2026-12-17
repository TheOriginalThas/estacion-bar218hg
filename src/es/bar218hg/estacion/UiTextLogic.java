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

    public static String confidence(String label, int pct, long ageMin) {
        String s = "Confianza " + label + " · " + pct + " %";
        if (ageMin > 30) s += "\nDatos de hace " + ageMin + " min";
        else if (ageMin < 0) s += "\nSin datos recientes";
        return keepUnitsTogether(s);
    }

    /** Linea de edad sin contradiccion. */
    public static String sensorAgeLine(long updatedAtMs, long nowMs) {
        if (updatedAtMs <= 0) return "Sin datos recientes.";
        long min = Math.max(0, (nowMs - updatedAtMs) / 60000L);
        if (min < 2) return "Valores de ahora.";
        if (min < 60) return "Valores de hace " + min + "\u00A0min, no actuales.";
        if (min < 1440) return "Valores de hace " + (min / 60)
                + "\u00A0h " + (min % 60) + "\u00A0min, no actuales.";
        return "Valores de hace " + (min / 1440) + "\u00A0d, no actuales.";
    }

    /** La estacion solo da bit de bateria baja, no porcentaje. */
    public static String batteryLine(boolean known, boolean low) {
        if (!known) return "";
        return low ? "Batería del sensor: baja. Cambia las pilas."
                : "Batería del sensor: correcta.";
    }

    /** Tamano que cabe; nunca por debajo del minimo legible. */
    public static float fittedSp(float baseSp, float minSp,
                                 float availablePx, float widthAtBasePx) {
        if (availablePx <= 0 || widthAtBasePx <= availablePx) return baseSp;
        return Math.max(minSp, baseSp * availablePx / widthAtBasePx);
    }

    /** true si a ese ancho el texto cabe en una linea sin partir. */
    public static boolean fitsOneLine(float availablePx, float widthPx) {
        return availablePx > 0 && widthPx <= availablePx;
    }
}
