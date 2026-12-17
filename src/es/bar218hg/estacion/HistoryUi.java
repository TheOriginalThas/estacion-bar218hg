package es.bar218hg.estacion;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Textos y decisiones puras de la tarjeta de descarga de histórico
 * (v3.3), sin dependencias de Android para poder probarlos con
 * tests sintéticos: etiquetas de chips, botón, progreso, resultado
 * en lenguaje llano y validación del editor de puntos.
 */
public class HistoryUi {

    /** Selección «Todos»: interior+presión y sensores registrados. */
    public static final int ALL = -1;

    /**
     * Añade a un diagnóstico en curso sin pasar de maxChars
     * (M2): una ráfaga de tramas tardías/duplicadas de un
     * dispositivo ajeno no hace crecer la memoria sin cota
     * durante la descarga. Devuelve true si cupo entero; si
     * no, deja una sola marca de recorte y descarta el resto.
     */
    public static boolean appendCapped(StringBuilder sb,
                                       String text, int maxChars) {
        if (sb == null || text == null) return false;
        if (sb.length() >= maxChars) return false;
        if (sb.length() + text.length() <= maxChars) {
            sb.append(text);
            return true;
        }
        int room = maxChars - sb.length();
        String mark = "\n… (diagnóstico acotado a " + maxChars
                + " caracteres)\n";
        if (room > mark.length()) {
            sb.append(text.substring(0, room - mark.length()));
            sb.append(mark);
        } else if (maxChars > mark.length()) {
            sb.setLength(maxChars - mark.length());
            sb.append(mark);
        }
        return false;
    }

    /** Sal de identidad válida: 16 bytes en hex (B5). Una sal
     *  vacía/corta hace la huella de la MAC adivinable por
     *  fuerza bruta sobre el espacio de direcciones. */
    public static boolean validSalt(String salt) {
        return isHex(salt, 32);
    }

    /** Huella SHA-256 válida: 64 hex (B5). */
    public static boolean validHash(String hash) {
        return isHex(hash, 64);
    }

    private static boolean isHex(String text, int length) {
        if (text == null || text.length() != length) return false;
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (!((c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F'))) return false;
        }
        return true;
    }

    /** Acota un texto de diagnostico (v4.7, M5). */
    public static String capText(String text, int maxChars) {
        if (text == null) return null;
        if (maxChars <= 0 || text.length() <= maxChars) return text;
        return text.substring(0, maxChars)
                + "\n… (diagnóstico acotado a " + maxChars
                + " caracteres)";
    }

    /**
     * Deduplica lineas consecutivas iguales del registro con
     * contador «(xN)» (v4.7, M5): un fallo repetido no hace
     * crecer el diagnostico sin limite.
     */
    public static java.util.List<String> dedupeConsecutive(
            java.util.List<String> lines) {
        java.util.List<String> out =
                new java.util.ArrayList<String>();
        String prev = null;
        int count = 0;
        for (String line : lines) {
            if (line != null && line.equals(prev)) {
                count++;
                out.set(out.size() - 1, line + " (x" + count + ")");
            } else {
                out.add(line);
                prev = line;
                count = 1;
            }
        }
        return out;
    }

    /**
     * Canales que se enseñan en el selector de descarga (v3.16,
     * el usuario: «no mostrar los canales sin datos»): interior siempre
     * y, de 1 a 10, solo los que tienen sensor, nombre o datos.
     * Un canal nuevo con datos aparece solo en cuanto consta.
     */
    public static int[] visibleDownloadChannels(
            boolean[] hasSensorByChannel) {
        int count = 1;
        for (int ch = 1; ch <= 10; ch++) {
            if (hasSensorByChannel != null
                    && ch < hasSensorByChannel.length
                    && hasSensorByChannel[ch]) count++;
        }
        int[] visible = new int[count];
        int k = 0;
        visible[k++] = 0;
        for (int ch = 1; ch <= 10; ch++) {
            if (hasSensorByChannel != null
                    && ch < hasSensorByChannel.length
                    && hasSensorByChannel[ch]) {
                visible[k++] = ch;
            }
        }
        return visible;
    }

    // Fases de una descarga de canal.
    public static final int PHASE_ASKING = 0;
    public static final int PHASE_RECEIVING = 1;
    public static final int PHASE_PRESSURE = 2;
    public static final int PHASE_SAVING = 3;

    /** Nombre visible de un canal, con el nombre editable si lo hay. */
    public static String channelLabel(String customName, int channel) {
        if (customName != null && customName.trim().length() > 0) {
            return customName.trim();
        }
        return channel == 0 ? "Interior" : "Canal " + channel;
    }

    /**
     * Etiqueta del chip de descarga: nombre y número de canal para
     * que se sepa qué se elige; ✓ si está seleccionado; «sin sensor»
     * si ese canal no tiene sensor registrado ni datos.
     */
    public static String chipLabel(String customName, int channel,
                                   boolean hasSensor, boolean selected) {
        String base;
        if (channel == ALL) {
            base = "Todos (recomendado)";
        } else if (channel == 0) {
            String name = channelLabel(customName, 0);
            base = "Interior".equals(name) ? "Interior + presión"
                    : name + " · interior + presión";
        } else {
            String name = channelLabel(customName, channel);
            base = ("Canal " + channel).equals(name)
                    ? name : name + " · canal " + channel;
            if (!hasSensor) base += " · sin sensor";
        }
        return selected ? "✓ " + base : base;
    }

    /** Texto del botón de descarga según la selección. */
    public static String buttonLabel(int selection, String customName) {
        if (selection == ALL) return "Descargar histórico de todos";
        return "Descargar histórico de "
                + channelLabel(customName, selection);
    }

    /**
     * Estado en vivo de la descarga: qué canal, de cuántos, en qué
     * fase y cuántas horas han llegado. Nada de silencio.
     */
    public static String progressText(String channelName, int index,
                                      int total, int receivedHours,
                                      int phase, boolean automatic) {
        StringBuilder sb = new StringBuilder();
        sb.append(automatic ? "Descargando solo: " : "Descargando: ");
        sb.append(channelName);
        if (total > 1) {
            sb.append(" (").append(index).append(" de ").append(total)
                    .append(")");
        }
        sb.append("… ");
        if (phase == PHASE_ASKING) {
            sb.append("pidiendo el histórico a la estación");
        } else if (phase == PHASE_PRESSURE) {
            sb.append("recibiendo la presión");
            if (receivedHours > 0) {
                sb.append(" (").append(receivedHours)
                        .append(" de 168 horas)");
            }
        } else if (phase == PHASE_SAVING) {
            sb.append("guardando en el archivo");
        } else {
            sb.append("recibidas ").append(receivedHours)
                    .append(" de 168 horas");
        }
        return sb.toString();
    }

    private static String datos(int n, String singular, String plural) {
        return n + " " + (n == 1 ? singular : plural);
    }

    /**
     * Resultado final en lenguaje llano, en el mismo sitio donde se
     * pulsó. newData = datos con valor que no estaban (nuevos +
     * completados), already = ya estaban igual, conflicts =
     * descartados porque el archivo tenía otro valor.
     */
    public static String resultText(String names, boolean all,
                                    int newData, int already,
                                    int conflicts, String failedNames) {
        return resultText(names, all, newData, already, conflicts,
                failedNames, null);
    }

    /** v4.6: sin nombres completos no hay ✓; una cola solo
     *  incompleta se anuncia como incompleta, no como exito con
     *  el nombre vacio. */
    public static String resultText(String names, boolean all,
                                    int newData, int already,
                                    int conflicts, String failedNames,
                                    String incompleteNames) {
        boolean hasNames = names != null && names.length() > 0;
        boolean hasIncomplete = incompleteNames != null
                && incompleteNames.length() > 0;
        if (!hasNames && hasIncomplete) {
            return "⚠ Histórico INCOMPLETO de " + incompleteNames
                    + ": lo recibido se ha guardado, pero no se da "
                    + "por descargado.";
        }
        if (!hasNames) {
            return "No se descargó ningún canal completo.";
        }
        StringBuilder sb = new StringBuilder();
        if (newData == 0 && already == 0 && conflicts == 0
                && (failedNames == null || failedNames.length() == 0)) {
            sb.append("La estación no tenía datos de ").append(names)
                    .append(" en los últimos 7 días; no se ha guardado ")
                    .append("nada nuevo.");
            return sb.toString();
        }
        if (newData == 0 && conflicts == 0 && already > 0
                && (failedNames == null || failedNames.length() == 0)) {
            sb.append("✓ Ya estaba todo guardado, nada nuevo: ")
                    .append(datos(already, "dato ya estaba",
                            "datos ya estaban"))
                    .append(" en el archivo (").append(names).append(").");
            return sb.toString();
        }
        sb.append("✓ Histórico de ").append(names).append(" actualizado: ")
                .append(datos(newData, "dato nuevo guardado",
                        "datos nuevos guardados"))
                .append(", ")
                .append(datos(already, "ya estaba", "ya estaban"))
                .append(", ")
                .append(datos(conflicts, "descartado por conflicto",
                        "descartados por conflicto"))
                .append(".");
        if (failedNames != null && failedNames.length() > 0) {
            sb.append(" No llegó el histórico de ").append(failedNames)
                    .append(": inténtalo otra vez cerca de la estación.");
        }
        return sb.toString();
    }

    /** Línea de última descarga para En vivo e Histórico. */
    public static String lastDownloadText(String when, String names,
                                          int newData) {
        return lastDownloadText(when, names, newData, null);
    }

    /** Igual, pero sin disfrazar una descarga parcial de completa. */
    public static String lastDownloadText(String when, String names,
                                          int newData,
                                          String incompleteNames) {
        String s = "Última descarga del histórico: " + when + " · "
                + names + " · "
                + datos(newData, "dato nuevo", "datos nuevos");
        if (incompleteNames != null && incompleteNames.length() > 0) {
            s += " · INCOMPLETA (" + incompleteNames
                    + "): vuelve a descargar; si se repite, copia "
                    + "el diagnóstico";
        }
        return s;
    }

    /**
     * v3.18: resumen en una línea corta para abajo en En vivo,
     * a partir del texto completo guardado. «Hist. hoy
     * 19:51 · 40 datos»; si no es de hoy, con su fecha.
     * null si no hay descarga registrada o no se reconoce.
     */
    public static String shortLastDownloadText(String summary,
                                               String todayDdMm) {
        if (summary == null) return null;
        String prefix = "Última descarga del histórico: ";
        if (!summary.startsWith(prefix)) return null;
        String rest = summary.substring(prefix.length());
        // rest: "15/12 19:51 · Interior... · 40 datos nuevos[ · INCOMPLETA...]"
        if (rest.length() < 11) return null;
        String date = rest.substring(0, 5);
        String time = rest.substring(6, 11);
        int datos = rest.lastIndexOf(" dato");
        if (datos < 0) return null;
        int numStart = datos;
        while (numStart > 0
                && Character.isDigit(rest.charAt(numStart - 1))) {
            numStart--;
        }
        if (numStart == datos) return null;
        String tail = rest.substring(numStart)
                .replace(" datos nuevos", " datos")
                .replace(" dato nuevo", " dato"); // v3.19 línea corta
        int incomplete = tail.indexOf(" · INCOMPLETA");
        String count = incomplete >= 0
                ? tail.substring(0, incomplete) + " · INCOMPLETA" : tail;
        String when = date.equals(todayDdMm)
                ? "hoy " + time : date + " " + time;
        return "Hist. " + when + " · " + count;
    }

    /** Aviso de reintento por descarga parcial. */
    public static String retryText(String channelName, int attempt,
                                   int maxAttempts, String detail) {
        return "Descarga incompleta de " + channelName + " (" + detail
                + "). Reintentando (" + attempt + " de " + maxAttempts
                + ") sin perder lo ya recibido…";
    }

    /** Aviso final si tras los reintentos sigue faltando histórico. */
    public static String incompleteText(String names) {
        return "⚠ Descarga INCOMPLETA de " + names + ": no llegaron "
                + "todas las tramas. Lo recibido se ha guardado, pero "
                + "el hueco no se da por bueno: pulsa «Descargar "
                + "histórico» otra vez y, si se repite, copia el "
                + "diagnóstico de Ajustes. Lo que siga en la memoria "
                + "de 7 días de la estación rellenará el hueco.";
    }

    /** v4.3: llego, pero no se pudo guardar en el archivo. */
    public static String unsavedText(String names) {
        return "⚠ El histórico de " + names + " se recibió, pero no "
                + "se pudo guardar en el archivo (fallo de "
                + "almacenamiento). No se da por descargado: pulsa "
                + "«Descargar histórico» otra vez para reintentarlo y, "
                + "si se repite, copia el diagnóstico de Ajustes.";
    }

    public static String joinNames(List<String> names) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append(i == names.size() - 1 ? " y " : ", ");
            sb.append(names.get(i));
        }
        return sb.toString();
    }

    // ---------- Editor de puntos (v3.3) ----------

    /**
     * Lee un número como se escribe con coma decimal: acepta coma o punto
     * decimal y signo. Devuelve NaN si no es un número.
     */
    public static double parseDecimal(String text) {
        if (text == null) return Double.NaN;
        String t = text.trim().replace(',', '.').replace(" ", "");
        if (t.length() == 0) return Double.NaN;
        try {
            double v = Double.parseDouble(t);
            if (Double.isInfinite(v)) return Double.NaN;
            return v;
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** Temperatura plausible: -40..60 °C. */
    public static boolean validTemp(double v) {
        return !Double.isNaN(v) && v >= -40 && v <= 60;
    }

    /** Humedad plausible: 0..100 %. */
    public static boolean validHum(double v) {
        return !Double.isNaN(v) && v >= 0 && v <= 100;
    }

    /** Presión plausible: 800..1100 hPa. */
    public static boolean validPressure(double v) {
        return !Double.isNaN(v) && v >= 800 && v <= 1100;
    }

    /** Formato español con una décima: 8,1. */
    public static String fmt1(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v)
                .replace('.', ',');
    }

    // ---------- Navegación por los puntos del editor (v3.5) ----------
    // La lista muestra una ventana de muestras, la más reciente
    // arriba. Los índices de la serie van de la más antigua (0) a la
    // más reciente (n-1): «Anterior» es el punto más antiguo
    // (índice -1) y «Siguiente» el más reciente (índice +1).

    /** Muestras que enseña la lista del editor de una vez. */
    public static final int EDITOR_WINDOW = 48;

    /**
     * Índice del punto vecino al navegar: delta -1 = anterior (más
     * antiguo), +1 = siguiente (más reciente). Sin vecino en ese
     * sentido, o sin punto elegido, devuelve el mismo índice (o -1
     * si no hay serie), para que el botón se pueda deshabilitar.
     */
    public static int editorNeighborIndex(int index, int n, int delta) {
        if (n <= 0 || index < 0 || index >= n) return -1;
        int next = index + delta;
        if (next < 0) return 0;
        if (next > n - 1) return n - 1;
        return next;
    }

    /** ¿Hay un punto anterior (más antiguo) al elegido? */
    public static boolean editorHasOlder(int index, int n) {
        return n > 0 && index > 0;
    }

    /** ¿Hay un punto siguiente (más reciente) al elegido? */
    public static boolean editorHasNewer(int index, int n) {
        return n > 0 && index >= 0 && index < n - 1;
    }

    /**
     * Primera muestra (la más antigua) de la ventana que enseña la
     * lista. La ventana no se mueve mientras el punto elegido siga
     * dentro; si la navegación o la búsqueda por fecha lo sacan, la
     * ventana se recentra en él para poder seguir navegando en
     * ambos sentidos sin saltos a cada paso. currentFrom < 0 =
     * ventana inicial: las últimas muestras, con la más reciente
     * arriba.
     */
    public static int editorWindowFrom(int currentFrom, int n,
                                       int selected, int window) {
        if (n <= window || window <= 0) return 0;
        int maxFrom = n - window;
        if (selected < 0) return maxFrom;
        if (currentFrom < 0) {
            // Al abrir, las últimas; si el elegido es antiguo
            // (búsqueda por fecha), centrarlo en la ventana.
            if (selected >= maxFrom) return maxFrom;
            return clamp(selected - window / 2, 0, maxFrom);
        }
        int from = clamp(currentFrom, 0, maxFrom);
        if (selected >= from && selected < from + window) return from;
        return clamp(selected - window / 2, 0, maxFrom);
    }

    /** Muestras que enseña la ventana que empieza en from. */
    public static int editorWindowCount(int n, int from, int window) {
        if (n <= 0 || window <= 0) return 0;
        int f = clamp(from, 0, n - 1);
        return Math.min(window, n - f);
    }

    /**
     * Posición del punto elegido dentro de la lista visible, de 1
     * (arriba, la más reciente de la ventana) a count (abajo, la
     * más antigua). -1 si el elegido no está en la ventana.
     */
    public static int editorListPosition(int from, int count,
                                         int selected) {
        if (count <= 0 || selected < from || selected >= from + count) {
            return -1;
        }
        return from + count - selected;
    }

    /**
     * Filas completas que enseña la lista del editor en su propia
     * ventana (v3.6): aprovecha el alto de la pantalla sin cortar
     * ninguna fila. En pantallas bajas o en horizontal se queda en
     * 5 y el resto de controles se alcanza con el scroll de la
     * ventana del editor, ya sin página detrás que resbale.
     */
    public static int editorListRows(int screenHeightDp) {
        if (screenHeightDp <= 0) return 5;
        return clamp(screenHeightDp / 110, 5, 9);
    }

    // ---------- Desplegable de serie del editor (v3.7) ----------
    // La rejilla de 13 botones ocupaba media pantalla y obligaba a
    // bajar arrastrando todo el editor. Ahora la serie se elige en
    // un desplegable de una sola fila fija arriba: «Serie: ✓
    // Interior ▾». Al abrirlo, primero las series con sensor,
    // nombre o datos y la presión; los canales sin sensor van
    // agrupados al final, atenuados.

    /** Serie de presión en el archivo (Archive.SERIES_PRESSURE). */
    public static final int EDITOR_PRESSURE_SERIES = 12;

    /**
     * Etiqueta de una serie en el desplegable: nombre editable y
     * canal si lo tiene, «sin sensor» si ese canal no tiene sensor
     * registrado ni datos, y ✓ si es la elegida.
     */
    public static String editorSeriesLabel(String customName, int series,
                                           boolean hasSensor,
                                           boolean selected) {
        String base;
        if (series == EDITOR_PRESSURE_SERIES) {
            base = "Presión";
        } else if (series == 0) {
            base = channelLabel(customName, 0);
        } else {
            String name = channelLabel(customName, series);
            base = ("Canal " + series).equals(name)
                    ? name : name + " · canal " + series;
            if (!hasSensor) base += " · sin sensor";
        }
        return selected ? "✓ " + base : base;
    }

    /** Fila fija del desplegable cerrado: «Serie: ✓ Interior ▾». */
    public static String editorDropdownLabel(String customName, int series,
                                             boolean hasSensor) {
        return "Serie: "
                + editorSeriesLabel(customName, series, hasSensor, true)
                + " ▾";
    }

    /**
     * Orden de las series al desplegar (v3.16): interior, canales
     * con sensor/nombre/datos en orden y presión. Los canales sin
     * datos no se muestran (el usuario); las series con archivo cuentan
     * como con datos y siguen saliendo. hasSensorByChannel va
     * indexado por canal (0..11).
     */
    public static int[] editorSeriesOrder(boolean[] hasSensorByChannel) {
        int count = 2; // interior + presión
        for (int ch = 1; ch <= 11; ch++) {
            if (hasSensorByChannel != null
                    && ch < hasSensorByChannel.length
                    && hasSensorByChannel[ch]) count++;
        }
        int[] order = new int[count];
        int k = 0;
        order[k++] = 0;
        for (int ch = 1; ch <= 11; ch++) {
            if (hasSensorByChannel != null
                    && ch < hasSensorByChannel.length
                    && hasSensorByChannel[ch]) {
                order[k++] = ch;
            }
        }
        order[k++] = EDITOR_PRESSURE_SERIES;
        return order;
    }

    /**
     * Filas visibles del desplegable abierto según el alto de
     * pantalla: flota sobre el editor sin empujarlo, con su propia
     * barra, y nunca tapa las acciones de abajo del todo.
     */
    public static int editorDropdownRows(int screenHeightDp) {
        if (screenHeightDp <= 0) return 6;
        return clamp(screenHeightDp / 120, 4, 8);
    }

    // ---------- Visor sin muros de texto ni scroll lateral (v3.8) ----
    // el usuario, con captura de Histórico: el bloque bajo «Archivo y
    // visor» tenía mucho texto y la fila de chips de sensores se
    // desplazaba hacia los lados cortando «Dormitorio». Ahora arriba
    // va una sola línea corta y los sensores a comparar se eligen en
    // un desplegable de una fila fija, como el de serie del editor.

    /**
     * Línea corta del archivo: «762 muestras · 3,1 KB». Nada de
     * párrafo: el detalle (total de estaciones, almacenamiento
     * privado) ya está en Ajustes y Diagnóstico.
     */
    public static String archiveSummaryText(long samples, long bytes) {
        String size;
        if (bytes < 1024) {
            size = bytes + " B";
        } else if (bytes < 1048576) {
            size = fmt1(bytes / 1024.0) + " KB";
        } else {
            size = String.format(java.util.Locale.ROOT, "%.2f MB",
                    bytes / 1048576.0).replace('.', ',');
        }
        return samples + " " + (samples == 1 ? "muestra" : "muestras")
                + " · " + size;
    }

    /**
     * Fila fija del desplegable de sensores a comparar:
     * «Sensores: Interior, Exterior, Dormitorio ▾». Si hay muchos o
     * nombres largos, se resume con «+N más» para que la fila quepa
     * a lo ancho y el ▾ nunca quede cortado.
     */
    public static String viewerSensorsDropdownLabel(
            List<String> selectedNames) {
        if (selectedNames == null || selectedNames.isEmpty()) {
            return "Sensores: ninguno ▾";
        }
        StringBuilder sb = new StringBuilder("Sensores: ");
        int shown = 0;
        for (int i = 0; i < selectedNames.size(); i++) {
            String name = selectedNames.get(i);
            int rest = selectedNames.size() - i - 1;
            String tail = rest > 0 ? ", +" + rest + " más ▾" : " ▾";
            String piece = (shown > 0 ? ", " : "") + name;
            // Presupuesto de caracteres para una fila en vertical.
            if (sb.length() + piece.length() + tail.length() > 44
                    && shown > 0) {
                sb.append(", +").append(selectedNames.size() - shown)
                        .append(" más ▾");
                return sb.toString();
            }
            if (sb.length() + piece.length() + tail.length() > 44) {
                int room = 44 - sb.length() - tail.length() - 1;
                if (room < 4) room = 4;
                String cut = name.length() > room
                        ? name.substring(0, room) + "…" : name;
                sb.append(cut).append(tail);
                return sb.toString();
            }
            sb.append(piece);
            shown++;
        }
        sb.append(" ▾");
        return sb.toString();
    }

    /** Fila fija del desplegable de estación: «Estación: IDTW218H ▾». */
    public static String viewerStationDropdownLabel(String stationName) {
        return "Estación: " + stationName + " ▾";
    }

    /** Fila fija del desplegable de rango: «Rango: Semana ▾». */
    public static String viewerRangeDropdownLabel(String rangeName) {
        return "Rango: " + rangeName + " ▾";
    }

    // ---------- Selector de presión del visor (v3.28) ----------
    // Solo al elegir «Presión»: la fila de sensores (que ahí no
    // sirve) se sustituye por Estación / Nivel del mar / Las dos.
    // El archivo guarda la presión de la estación; la de nivel del
    // mar se calcula al mostrarla (corregida archivada si la hay,
    // si no fórmula barométrica con la altitud configurada), así
    // el histórico existente se ve sin migración y los huecos
    // siguen siendo huecos.

    public static final int PRESSURE_STATION = 0;
    public static final int PRESSURE_SEA = 1;
    public static final int PRESSURE_BOTH = 2;

    /** ¿Se dibuja la curva de la estación en este modo? */
    public static boolean pressureShowsStation(int mode) {
        return mode == PRESSURE_STATION || mode == PRESSURE_BOTH;
    }

    /** ¿Se dibuja la curva a nivel del mar en este modo? */
    public static boolean pressureShowsSea(int mode) {
        return mode == PRESSURE_SEA || mode == PRESSURE_BOTH;
    }

    // ---------- Altitud y estado restaurado (v3.28) ----------
    // El botón de Ajustes mostraba la altitud antigua tras
    // guardarla: el texto se fijaba al construir la pantalla y
    // nadie lo refrescaba. Etiqueta y lectura en lógica pura
    // para poder probarlas sin Android.

    /** Sin altitud configurada (quitarla con el campo vacío). */
    public static final int ALTITUDE_NONE = Integer.MIN_VALUE;
    /** Valor escrito que no se puede guardar. */
    public static final int ALTITUDE_INVALID = Integer.MAX_VALUE;

    /** Altitud guardada validada al cargar (B2): un valor de
     *  preferencias corrupto fuera de -500..6000 se trata como
     *  no configurada, nunca entra en la fórmula. */
    public static int altitudeOrNone(int altitudeM) {
        return altitudeM >= -500 && altitudeM <= 6000
                ? altitudeM : ALTITUDE_NONE;
    }

    /** Texto del botón de altitud en Ajustes, según el valor. */
    public static String altitudeButtonLabel(int altitudeM) {
        int valid = altitudeOrNone(altitudeM);
        return valid == ALTITUDE_NONE
                ? "Introducir altitud"
                : "Altitud: " + valid + " m";
    }

    /**
     * Lee la altitud escrita: vacío = quitarla
     * (ALTITUDE_NONE), decimal con coma o punto redondeado al
     * metro, entero entre -500 y 9000. Cualquier otra cosa,
     * ALTITUDE_INVALID: quien llama avisa sin cerrar el
     * diálogo, nunca en silencio.
     */
    public static int parseAltitude(String text) {
        if (text == null || text.trim().length() == 0) {
            return ALTITUDE_NONE;
        }
        double v = parseDecimal(text);
        // v4.6: rango plausible de una casa, no de un avion.
        if (!Double.isFinite(v) || v < -500 || v > 6000) {
            return ALTITUDE_INVALID;
        }
        return (int) Math.round(v);
    }

    /**
     * Índice guardado (pestaña, parámetro, rango, modo) dentro
     * de 0..count-1; fuera de rango vuelve al valor por
     * defecto en vez de romper la pantalla al restaurar.
     */
    public static int indexOrDefault(int value, int count,
                                     int fallback) {
        return value >= 0 && value < count ? value : fallback;
    }

    /** Modo válido guardado en preferencias; si no, «Las dos». */
    public static int pressureModeOrDefault(int mode) {
        return mode == PRESSURE_STATION || mode == PRESSURE_SEA
                || mode == PRESSURE_BOTH ? mode : PRESSURE_BOTH;
    }

    /**
     * ¿Hay que avisar de que falta la altitud? Solo si el modo
     * pide nivel del mar, no hay ningún valor de nivel del mar
     * que mostrar y no hay altitud configurada: sin altitud no
     * se inventa la corrección. Si la estación archivó presión
     * corregida, hay valores y no hace falta aviso.
     */
    public static boolean pressureNeedsAltitudeNotice(int mode,
            boolean anySeaValue, boolean altitudeSet) {
        return pressureShowsSea(mode) && !anySeaValue && !altitudeSet;
    }

    /**
     * Presión a nivel del mar por la fórmula barométrica.
     * altitudeM = Integer.MIN_VALUE (sin configurar) o presión
     * NaN (hueco) devuelven NaN: no se inventa ningún valor.
     * tempC NaN usa 15 °C, como hasta ahora.
     */
    public static float seaLevelPressure(float p, int altitudeM,
                                         float tempC) {
        // B2: ni Infinity ni una altitud imposible cargada de
        // preferencias entran en la fórmula.
        if (!Float.isFinite(p) || p < 300 || p > 1200
                || altitudeOrNone(altitudeM) == ALTITUDE_NONE) {
            return Float.NaN;
        }
        double t = Float.isFinite(tempC)
                && tempC >= -80 && tempC <= 80 ? tempC : 15.0;
        double h = altitudeM;
        double factor = 1.0 - (0.0065 * h) / (t + 0.0065 * h + 273.15);
        if (!(factor > 0) || !Double.isFinite(factor)) {
            return Float.NaN;
        }
        double result = p * Math.pow(factor, -5.257);
        return Double.isFinite(result) && result >= 700
                && result <= 1200 ? (float) result : Float.NaN;
    }

    /**
     * Orden de los sensores al desplegar (v3.16): interior y
     * canales con sensor/nombre/datos en orden; los canales sin
     * datos no se muestran. Sin presión (la presión se elige con
     * el parámetro, no como sensor).
     */
    public static int[] viewerSensorOrder(boolean[] hasSensorByChannel) {
        int count = 1;
        for (int ch = 1; ch <= 11; ch++) {
            if (hasSensorByChannel != null
                    && ch < hasSensorByChannel.length
                    && hasSensorByChannel[ch]) count++;
        }
        int[] order = new int[count];
        int k = 0;
        order[k++] = 0;
        for (int ch = 1; ch <= 11; ch++) {
            if (hasSensorByChannel != null
                    && ch < hasSensorByChannel.length
                    && hasSensorByChannel[ch]) {
                order[k++] = ch;
            }
        }
        return order;
    }

    // ---------- Indicador superior de descarga (v3.8) ----------
    // el usuario: «en la parte superior, cuando esté conectada, estaría
    // bien que saliera el texto en rojo para advertirte de que está
    // bajando datos y cuantos quedan por bajar». Se cuenta lo que
    // la descarga ya cuenta: horas recibidas de 168 del canal en
    // curso y posición en la cola. Sin inventar un total exacto:
    // la presión del interior va aparte y un canal puede no traer
    // las 168 horas.

    /** Horas que quedan del canal en curso: 168 - recibidas. */
    public static int downloadRemainingHours(int receivedHours) {
        int r = 168 - receivedHours;
        return r < 0 ? 0 : (r > 168 ? 168 : r);
    }

    /**
     * Texto rojo de la parte superior mientras baja el histórico:
     * «● Bajando histórico de Exterior: quedan 84 de 168 (2 de 3)».
     */
    public static String downloadBannerText(String channelName, int index,
                                            int total, int receivedHours,
                                            int phase) {
        String pos = total > 1 ? " (" + index + " de " + total + ")" : "";
        if (phase == PHASE_SAVING) {
            return "● Guardando histórico de " + channelName + "…" + pos;
        }
        int remaining = downloadRemainingHours(receivedHours);
        if (phase == PHASE_PRESSURE) {
            return "● Bajando histórico de " + channelName
                    + ": presión, quedan " + remaining + " de 168" + pos;
        }
        return "● Bajando histórico de " + channelName
                + ": quedan " + remaining + " de 168" + pos;
    }

    /** Entre canal y canal, drenando tramas tardías (v3.4). */
    public static String downloadDrainText(int remainingChannels) {
        if (remainingChannels <= 1) {
            return "● Bajando histórico: queda 1 canal…";
        }
        return "● Bajando histórico: quedan " + remainingChannels
                + " canales…";
    }

    // ---------- Estadísticas del visor (v3.9, ajuste v3.10) ----
    // el usuario: «salto tras los dos puntos» y «que los
    // datos ocupen una línea. Ojo que no se corten las palabras».
    // La v3.9 fiaba el ajuste al autoSize de Android (11-13 sp),
    // pero con alto WRAP_CONTENT el texto envuelve a otra línea
    // antes de encoger: en su móvil «muestras» seguía suelto.
    // Además el ancho real es mucho menor que la pantalla:
    // raíz 16+16, página 16+26 (hueco de barra), tarjeta 18+18
    // y relleno del bloque dejan ~232 dp útiles en 360 dp, y la
    // línea completa mide ~286 dp a 13 sp. En la v3.10 se mide
    // de verdad con el Paint del TextView y el ancho ya
    // maquetado, se encoge la letra y, si ni al mínimo legible
    // cabe, se acorta el formato por niveles sin perder datos.

    /** Rango visible en dos líneas: fechas completas, sin cortar. */
    public static String viewerStatsRangeText(String start, String end) {
        return start + " —\n" + end;
    }

    /**
     * Un sensor en dos líneas: «Interior:» y debajo, sangrado,
     * «mín 18,7 · máx 23,0 · media 20,9 °C · 179 muestras»
     * (formato completo; fitViewerStats lo acorta si no cabe).
     * Sin datos, «Dormitorio:» y «sin datos» sangrado.
     */
    public static String viewerStatsSensorText(String label, boolean hasData,
                                               double min, double max,
                                               double mean, String unit,
                                               int count) {
        if (!hasData || count <= 0) {
            return label + ":\n  sin datos";
        }
        return label + ":\n  mín " + fmt1(min)
                + " · máx " + fmt1(max)
                + " · media " + fmt1(mean) + " " + unit
                + " · " + count + " "
                + (count == 1 ? "muestra" : "muestras");
    }


    /** Mide texto en píxeles a un tamaño dado (Paint en la app). */
    public interface TextMeasurer {
        float measure(String text, float textPx);
    }

    /** Resultado del ajuste: texto ya acortado y tamaño en px. */
    public static class StatsFit {
        public final String text;
        public final float textPx;
        public final int level;

        StatsFit(String text, float textPx, int level) {
            this.text = text;
            this.textPx = textPx;
            this.level = level;
        }
    }

    private static final Pattern STATS_DATA = Pattern.compile(
            "^\\s+mín (\\S+) · máx (\\S+) · media (\\S+) (\\S+)"
                    + " · (\\d+) muestras?$");

    /**
     * Acorta una línea de datos por niveles sin perder valores:
     * 0 completo, 1 sin separadores, 2 «med» y cuenta entre
     * paréntesis, 3 mín/máx con barra, 4 último recurso.
     * Las líneas que no son de datos quedan intactas.
     */
    public static String viewerStatsLineAtLevel(String line, int level) {
        if (level <= 0 || line == null) return line;
        Matcher m = STATS_DATA.matcher(line);
        if (!m.matches()) return line;
        String min = m.group(1), max = m.group(2), mean = m.group(3);
        String unit = m.group(4), count = m.group(5);
        boolean one = "1".equals(count);
        if (level == 1) {
            return "  mín " + min + " máx " + max + " media " + mean
                    + " " + unit + " (" + count + " "
                    + (one ? "muestra" : "muestras") + ")";
        }
        if (level == 2) {
            return "  mín " + min + " máx " + max + " med " + mean
                    + " " + unit + " (" + count + ")";
        }
        if (level == 3) {
            return "  " + min + "/" + max + " med " + mean
                    + " " + unit + " (" + count + ")";
        }
        return "  " + min + "/" + max + " " + mean + unit
                + " (" + count + ")";
    }

    private static String statsTextAtLevel(String raw, int level) {
        if (level <= 0) return raw;
        String[] lines = raw.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(viewerStatsLineAtLevel(lines[i], level));
        }
        return sb.toString();
    }

    private static boolean statsLinesFit(String text, float usablePx,
                                         float textPx,
                                         TextMeasurer measurer) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            // Deben caber en una línea las fechas (dos primeras)
            // y los datos (sangrados). El nombre del sensor puede
            // envolver entre palabras si es larguísimo; no manda.
            boolean mustFit = i < 2 || lines[i].startsWith(" ");
            if (mustFit && measurer.measure(lines[i], textPx) > usablePx) {
                return false;
            }
        }
        return true;
    }

    /**
     * Elige formato y tamaño para que cada línea de datos quepa
     * entera en availablePx (ancho real ya sin rellenos, con el
     * hueco de la barra lateral fuera). Primero encoge la letra
     * de 13 sp hasta el suelo de cada nivel; después acorta el
     * formato. Con letra grande del sistema, scaledDensity lo
     * refleja en la medición y el resultado sigue cabiendo:
     * el suelo final es en dp, no en sp. Margen de seguridad
     * del 1,5 % + 1 dp para que nada quede pegado al borde.
     */
    public static StatsFit fitViewerStats(String raw, float availablePx,
                                          float density,
                                          float scaledDensity,
                                          TextMeasurer measurer) {
        float maxPx = 13f * scaledDensity;
        if (raw == null || raw.length() == 0 || availablePx <= 0
                || measurer == null) {
            return new StatsFit(raw == null ? "" : raw, maxPx, 0);
        }
        float usable = availablePx * 0.985f - density;
        float step = Math.max(0.5f * density, 1f);
        float[] floorsSp = {11f, 11f, 10.5f, 10f, 10f};
        for (int level = 0; level < floorsSp.length; level++) {
            String text = statsTextAtLevel(raw, level);
            float floor = floorsSp[level] * scaledDensity;
            for (float px = maxPx; px >= floor - 0.01f; px -= step) {
                if (statsLinesFit(text, usable, px, measurer)) {
                    return new StatsFit(text, px, level);
                }
            }
        }
        // Último recurso (pantalla estrechísima o letra enorme):
        // formato más corto encogiendo hasta 8,5 dp reales.
        String text = statsTextAtLevel(raw, 4);
        float floor = 8.5f * density;
        for (float px = 10f * scaledDensity; px >= floor - 0.01f;
             px -= step) {
            if (statsLinesFit(text, usable, px, measurer)) {
                return new StatsFit(text, px, 4);
            }
        }
        return new StatsFit(text, floor, 4);
    }

    /**
     * v3.14: el mismo rango y estadísticas, compactos para
     * superponerlos abajo a la izquierda del gráfico horizontal:
     * rango en una línea y una línea por serie. No se pierde
     * ningún dato; fitCompactViewerStats acorta el formato solo
     * si la línea no cabe.
     */
    public static String compactViewerStats(String raw) {
        if (raw == null || raw.length() == 0) return "";
        String[] lines = raw.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int i = 0;
        if (lines.length >= 2 && lines[0].trim().endsWith("—")) {
            sb.append(lines[0].trim()).append(' ')
                    .append(lines[1].trim());
            i = 2;
        }
        while (i < lines.length) {
            String line = lines[i].trim();
            if (line.length() == 0) {
                i++;
                continue;
            }
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
            // Nombre en una línea y datos sangrados en la siguiente:
            // se unen con un espacio («Interior: mín …»).
            if (line.endsWith(":") && i + 1 < lines.length
                    && lines[i + 1].startsWith(" ")) {
                sb.append(' ').append(lines[i + 1].trim());
                i += 2;
            } else {
                i++;
            }
        }
        return sb.toString();
    }

    private static String compactStatsTextAtLevel(String raw, int level) {
        String compact = compactViewerStats(raw);
        if (level <= 0) return compact;
        String[] lines = compact.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            String line = lines[i];
            int colon = line.indexOf(": ");
            if (colon > 0) {
                String data = line.substring(colon + 2);
                String shortened = viewerStatsLineAtLevel(
                        "  " + data, level).trim();
                sb.append(line.substring(0, colon + 1)).append(' ')
                        .append(shortened);
            } else {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    /**
     * Ajusta el panel superpuesto: letra pequeña (12 sp como
     * máximo), encogiendo y acortando por niveles hasta que cada
     * línea quepa entera sin partir palabras.
     */
    public static StatsFit fitCompactViewerStats(String raw,
            float availablePx, float density, float scaledDensity,
            TextMeasurer measurer) {
        float maxPx = 12f * scaledDensity;
        if (raw == null || raw.length() == 0 || availablePx <= 0
                || measurer == null) {
            return new StatsFit(compactViewerStats(raw), maxPx, 0);
        }
        float usable = availablePx * 0.985f - density;
        float step = Math.max(0.5f * density, 1f);
        float[] floorsSp = {10.5f, 10.5f, 10f, 9.5f, 9.5f};
        for (int level = 0; level < floorsSp.length; level++) {
            String text = compactStatsTextAtLevel(raw, level);
            float floor = floorsSp[level] * scaledDensity;
            for (float px = maxPx; px >= floor - 0.01f; px -= step) {
                boolean fits = true;
                String[] lines = text.split("\n", -1);
                for (int i = 0; i < lines.length; i++) {
                    if (measurer.measure(lines[i], px) > usable) {
                        fits = false;
                        break;
                    }
                }
                if (fits) return new StatsFit(text, px, level);
            }
        }
        String text = compactStatsTextAtLevel(raw, 4);
        float floor = 8.5f * density;
        for (float px = 9.5f * scaledDensity; px >= floor - 0.01f;
             px -= step) {
            boolean fits = true;
            String[] lines = text.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (measurer.measure(lines[i], px) > usable) {
                    fits = false;
                    break;
                }
            }
            if (fits) return new StatsFit(text, px, 4);
        }
        return new StatsFit(text, floor, 4);
    }

    /** «Punto 12 de 48 en la lista · 01/01/2026 16:00». */
    public static String editorPositionText(int position, int count,
                                            String when) {
        if (position < 1 || count <= 0) return "Sin puntos en la lista.";
        return "Punto " + position + " de " + count + " en la lista"
                + (when == null || when.length() == 0 ? "" : " · " + when);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
