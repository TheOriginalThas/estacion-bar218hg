package es.bar218hg.estacion;

import java.util.Locale;

/**
 * Alerta de hielo equivalente al ICE ALERT de la estación (v3.27),
 * calculada solo con Exterior reciente (temperatura y punto de
 * rocío). Sin dato reciente no se muestra: no se inventa.
 */
public final class IceAlert {

    private IceAlert() { }

    /**
     * Estado con histéresis: se enciende si Exterior <= 3,0 °C con
     * rocío <= 1,0 °C (humedad suficiente para escarcha/hielo) o si
     * Exterior <= 0 °C aunque el rocío sea bajo o falte; se apaga
     * cuando Exterior supera 3,5 °C. Entre 3,0 y 3,5 °C mantiene el
     * estado anterior para no parpadear en el límite. NaN (sin dato
     * reciente) apaga.
     */
    public static boolean active(boolean previous, double extTemp,
                                 double dew) {
        if (Double.isNaN(extTemp)) return false;
        if (extTemp > 3.5) return false;
        if (extTemp <= 0.0) return true;
        if (extTemp <= 3.0 && !Double.isNaN(dew) && dew <= 1.0) {
            return true;
        }
        // Entre 3,0 y 3,5 °C mantiene el estado anterior.
        return previous && extTemp > 3.0;
    }

    /** Motivo breve para la banda: «Exterior 1,2 °C · rocío -0,6 °C · escarcha». */
    public static String reason(double extTemp, double dew) {
        return reason(false, extTemp, dew);
    }

    /** Motivo veraz con histéresis (v4.6): entre 3,0 y 3,5 °C la
     *  banda se mantiene, y el motivo lo dice en vez de afirmar
     *  escarcha con 3,4 °C. */
    public static String reason(boolean previous, double extTemp,
                                double dew) {
        StringBuilder sb = new StringBuilder("Exterior ");
        sb.append(fmt1(extTemp)).append(" °C");
        if (!Double.isNaN(dew)) {
            sb.append(" · rocío ").append(fmt1(dew)).append(" °C");
        }
        if (previous && extTemp > 3.0 && extTemp <= 3.5) {
            sb.append(" · se mantiene por histéresis (apaga >3,5 °C)");
        } else {
            sb.append(extTemp <= 0.0 ? " · helada" : " · escarcha");
        }
        return sb.toString();
    }

    private static String fmt1(double v) {
        return String.format(Locale.ROOT, "%.1f", v).replace('.', ',');
    }
}
