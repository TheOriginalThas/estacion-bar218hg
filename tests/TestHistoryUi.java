import es.bar218hg.estacion.Archive;
import es.bar218hg.estacion.HistoryUi;
import es.bar218hg.estacion.UiTextLogic;
import java.io.File;
import java.time.Instant;
import java.util.Arrays;

/**
 * Tests sintéticos v3.3: tarjeta de descarga clara (chips con
 * nombre y ✓, «Todos» por defecto, progreso y resultado en
 * lenguaje llano) y editor de puntos (cambiar un valor, borrar un
 * punto dejando hueco, no tocar otros puntos/series/estaciones,
 * validación de rangos con coma decimal).
 */
public class TestHistoryUi {
    static int checks = 0;

    static void check(boolean c, String msg) {
        checks++;
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    static int[] at(Archive ar, String station, int series, long tMin) {
        Archive.Series s = ar.view(station, series);
        for (int i = 0; i < s.n; i++) {
            if (s.tMin[i] == tMin) return new int[]{s.a[i], s.b[i]};
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        // ---- Chips y botón ----
        check(HistoryUi.ALL == -1, "Todos es la seleccion por defecto (-1)");
        check(HistoryUi.chipLabel(null, HistoryUi.ALL, true, true)
                        .equals("✓ Todos (recomendado)"),
                "chip Todos seleccionado con marca");
        check(HistoryUi.chipLabel("Casa", 0, true, false)
                        .equals("Casa · interior + presión"),
                "chip interior con nombre editable");
        check(HistoryUi.chipLabel("Exterior", 1, true, true)
                        .equals("✓ Exterior · canal 1"),
                "chip Exterior seleccionado con nombre y canal");
        check(HistoryUi.chipLabel(null, 3, false, false)
                        .equals("Canal 3 · sin sensor"),
                "canal sin sensor se ve atenuado y explicable");
        check(HistoryUi.chipLabel("Dormitorio", 2, true, false)
                        .equals("Dormitorio · canal 2"),
                "chip Dormitorio sin seleccionar");
        check(HistoryUi.buttonLabel(HistoryUi.ALL, null)
                        .equals("Descargar histórico de todos"),
                "boton Todos");
        check(HistoryUi.buttonLabel(1, "Exterior")
                        .equals("Descargar histórico de Exterior"),
                "boton de un canal con su nombre");

        // ---- Progreso en vivo ----
        String p = HistoryUi.progressText("Exterior", 2, 3, 84,
                HistoryUi.PHASE_RECEIVING, false);
        check(p.contains("Exterior") && p.contains("2 de 3")
                        && p.contains("84 de 168 horas"),
                "progreso: canal, posicion y horas recibidas");
        check(HistoryUi.progressText("Casa", 1, 3, 0,
                        HistoryUi.PHASE_ASKING, true)
                        .contains("Descargando solo"),
                "progreso automatico se anuncia como tal");
        check(HistoryUi.progressText("Casa", 1, 1, 40,
                        HistoryUi.PHASE_PRESSURE, false)
                        .contains("presión"),
                "progreso: fase de presion");
        check(HistoryUi.progressText("Casa", 1, 1, 168,
                        HistoryUi.PHASE_SAVING, false)
                        .contains("guardando"),
                "progreso: fase de guardado");

        // ---- Resultado en lenguaje llano ----
        String r = HistoryUi.resultText("Exterior", false, 12, 156, 0, "");
        check(r.contains("12 datos nuevos guardados")
                        && r.contains("156 ya estaban")
                        && r.contains("0 descartados por conflicto"),
                "resultado con nuevos, ya estaban y conflictos");
        check(HistoryUi.resultText("Exterior", false, 0, 168, 0, "")
                        .contains("Ya estaba todo guardado, nada nuevo"),
                "resultado sin nada nuevo");
        check(HistoryUi.resultText("Dormitorio", false, 0, 0, 0, "")
                        .contains("no tenía datos"),
                "resultado sin datos en la estacion");
        check(HistoryUi.resultText("Casa y Exterior", true, 5, 300, 2,
                        "Dormitorio").contains("No llegó el histórico de "
                        + "Dormitorio"),
                "resultado Todos con un canal fallido");
        // v3.18: línea corta de abajo en En vivo
        check("Hist. hoy 19:51 · 40 datos".equals(
                HistoryUi.shortLastDownloadText(
                    HistoryUi.lastDownloadText("15/12 19:51",
                        "Interior, Exterior y Dormitorio", 40),
                    "15/12")),
                "línea corta histórico de hoy");
        check("Hist. 14/12 19:51 · 1 dato".equals(
                HistoryUi.shortLastDownloadText(
                    HistoryUi.lastDownloadText("14/12 19:51",
                        "Interior", 1),
                    "15/12")),
                "línea corta histórico de otro día");
        check(HistoryUi.shortLastDownloadText(null, "15/12") == null
                && HistoryUi.shortLastDownloadText("otra cosa",
                    "15/12") == null,
                "línea corta sin descarga es null");
        check(HistoryUi.lastDownloadText("13/12 19:05",
                        "Casa, Exterior y Dormitorio", 12)
                        .equals("Última descarga del histórico: 13/12 19:05"
                                + " · Casa, Exterior y Dormitorio"
                                + " · 12 datos nuevos"),
                "linea de ultima descarga");
        check(HistoryUi.joinNames(Arrays.asList("Casa", "Exterior",
                        "Dormitorio")).equals("Casa, Exterior y Dormitorio"),
                "nombres unidos en espanol");

        // ---- Conteos de la fusion para el resumen ----
        File dir = new File(args[0]);
        dir.mkdirs();
        File[] kids = dir.listFiles();
        if (kids != null) for (File f : kids) deleteTree(f);
        Archive ar = new Archive(dir);
        String st = ar.currentStation();
        long t0 = Instant.parse("2026-12-13T17:00:00Z")
                .getEpochSecond() / 60;
        ar.merge(1, new long[]{t0, t0 + 60}, new int[]{81, 82},
                new int[]{70, 71}, true, false);
        Archive.MergeResult mr = ar.mergeWithReport(1,
                new long[]{t0, t0 + 60, t0 + 120, t0 + 180},
                new int[]{81, 999, 83, Archive.NO_TEMP},
                new int[]{70, 71, 72, Archive.NO_HUM}, true, false);
        check(mr.unchanged == 1, "fusion: 1 ya estaba igual");
        check(mr.conflicts == 1, "fusion: 1 conflicto descartado");
        check(mr.addedWithData == 1,
                "fusion: 1 nuevo con dato (el sin-dato no cuenta)");

        // ---- Editor: cambiar un valor ----
        ar.merge(2, new long[]{t0}, new int[]{200}, new int[]{50},
                true, false);
        Archive.EditResult er = ar.editPoint(st, 1, t0, 90, 65);
        check(er.found && er.written && er.oldA == 81 && er.oldB == 70,
                "editor: cambiar devuelve el valor anterior");
        check(at(ar, st, 1, t0)[0] == 90 && at(ar, st, 1, t0)[1] == 65,
                "editor: valor cambiado guardado");
        check(at(ar, st, 1, t0 + 60)[0] == 82,
                "editor: el punto siguiente no se toca");
        check(at(ar, st, 2, t0)[0] == 200,
                "editor: otra serie no se toca");
        // La fecha y el origen no cambian; releer de disco lo confirma.
        Archive ar2 = new Archive(dir);
        Archive.Series s1 = ar2.view(st, 1);
        boolean histKept = false;
        for (int i = 0; i < s1.n; i++) {
            if (s1.tMin[i] == t0) histKept = s1.hist[i];
        }
        check(histKept && at(ar2, st, 1, t0)[0] == 90,
                "editor: fecha y origen intactos tras releer");

        // ---- Editor: borrar un punto deja hueco ----
        er = ar.deletePoint(st, 1, t0);
        check(er.found && er.written && er.oldA == 90,
                "editor: borrar devuelve el valor borrado");
        check(at(ar, st, 1, t0) == null, "editor: hueco tras borrar");
        check(at(ar, st, 1, t0 + 60) != null
                        && at(ar, st, 2, t0) != null,
                "editor: borrar no toca otros puntos ni series");
        Archive ar3 = new Archive(dir);
        check(at(ar3, st, 1, t0) == null,
                "editor: el hueco persiste tras releer");

        // Punto inexistente: no se toca nada.
        er = ar.editPoint(st, 1, t0 + 9999, 100, 50);
        check(!er.found && !er.written,
                "editor: punto inexistente no se crea");
        er = ar.deletePoint(st, 1, t0 + 9999);
        check(!er.found && !er.written,
                "editor: borrar inexistente no hace nada");

        // Otra estacion no se toca.
        ar.merge("otra_estacion", 1, new long[]{t0}, new int[]{150},
                new int[]{40}, true, false);
        ar.editPoint(st, 1, t0 + 60, 85, 71);
        check(at(ar, "otra_estacion", 1, t0)[0] == 150,
                "editor: otra estacion intacta");

        // Presion: cambiar conserva los bits de corregida si se pasan.
        ar.merge(Archive.SERIES_PRESSURE, new long[]{t0},
                new int[]{9500}, new int[]{10206}, true, false);
        er = ar.editPoint(st, Archive.SERIES_PRESSURE, t0, 9510, 10206);
        check(er.written
                        && at(ar, st, Archive.SERIES_PRESSURE, t0)[0] == 9510
                        && at(ar, st, Archive.SERIES_PRESSURE, t0)[1] == 10206,
                "editor: presion cambiada, corregida intacta");

        // ---- Validacion y coma decimal ----
        check(HistoryUi.parseDecimal("8,1") == 8.1,
                "coma decimal espanola aceptada");
        check(HistoryUi.parseDecimal("8.1") == 8.1,
                "punto decimal aceptado");
        check(HistoryUi.parseDecimal("-3,5") == -3.5,
                "negativo con coma aceptado");
        check(Double.isNaN(HistoryUi.parseDecimal("abc")),
                "texto no numerico rechazado");
        check(Double.isNaN(HistoryUi.parseDecimal("")),
                "vacio rechazado");
        check(HistoryUi.validTemp(-40) && HistoryUi.validTemp(60)
                        && !HistoryUi.validTemp(60.1)
                        && !HistoryUi.validTemp(-40.1),
                "temperatura -40..60");
        check(HistoryUi.validHum(0) && HistoryUi.validHum(100)
                        && !HistoryUi.validHum(101)
                        && !HistoryUi.validHum(-1),
                "humedad 0..100");
        check(HistoryUi.validPressure(800)
                        && HistoryUi.validPressure(1100)
                        && !HistoryUi.validPressure(799)
                        && !HistoryUi.validPressure(1101),
                "presion 800..1100");
        check(HistoryUi.fmt1(8.1).equals("8,1"), "formato con coma");

        // ---- Navegacion por los puntos del editor (v3.5) ----
        // Indices de la serie: 0 = mas antigua, n-1 = mas reciente.
        // Anterior = mas antiguo (-1), Siguiente = mas reciente (+1).
        check(HistoryUi.EDITOR_WINDOW == 48, "ventana del editor: 48");
        check(HistoryUi.editorNeighborIndex(10, 100, -1) == 9,
                "Anterior va al punto mas antiguo");
        check(HistoryUi.editorNeighborIndex(10, 100, 1) == 11,
                "Siguiente va al punto mas reciente");
        check(HistoryUi.editorNeighborIndex(0, 100, -1) == 0
                        && !HistoryUi.editorHasOlder(0, 100),
                "en el mas antiguo no hay Anterior");
        check(HistoryUi.editorNeighborIndex(99, 100, 1) == 99
                        && !HistoryUi.editorHasNewer(99, 100),
                "en el mas reciente no hay Siguiente");
        check(HistoryUi.editorHasOlder(50, 100)
                        && HistoryUi.editorHasNewer(50, 100),
                "en el medio hay Anterior y Siguiente");
        check(HistoryUi.editorNeighborIndex(-1, 100, 1) == -1
                        && HistoryUi.editorNeighborIndex(0, 0, 1) == -1
                        && !HistoryUi.editorHasOlder(-1, 0)
                        && !HistoryUi.editorHasNewer(-1, 0),
                "sin serie o sin elegido no se navega");
        // Recorrer toda la serie de uno en uno llega a los extremos.
        int pos = 99;
        for (int i = 0; i < 200; i++) {
            pos = HistoryUi.editorNeighborIndex(pos, 100, -1);
        }
        check(pos == 0, "Anterior repetido llega al mas antiguo");
        for (int i = 0; i < 200; i++) {
            pos = HistoryUi.editorNeighborIndex(pos, 100, 1);
        }
        check(pos == 99, "Siguiente repetido llega al mas reciente");

        // Ventana de la lista: al abrir, las ultimas 48.
        check(HistoryUi.editorWindowFrom(-1, 100, 99, 48) == 52,
                "ventana inicial: ultimas 48");
        check(HistoryUi.editorWindowFrom(-1, 30, 29, 48) == 0
                        && HistoryUi.editorWindowCount(30, 0, 48) == 30,
                "serie corta: ventana entera");
        check(HistoryUi.editorWindowFrom(-1, 0, -1, 48) == 0
                        && HistoryUi.editorWindowCount(0, 0, 48) == 0,
                "serie vacia: ventana vacia");
        // Dentro de la ventana, esta no se mueve al navegar.
        check(HistoryUi.editorWindowFrom(52, 100, 60, 48) == 52,
                "navegar dentro no mueve la ventana");
        check(HistoryUi.editorWindowFrom(52, 100, 52, 48) == 52,
                "el mas antiguo de la ventana sigue dentro");
        // Al salir por abajo (mas antiguo), la ventana se recentra
        // y el elegido queda dentro, con margen para seguir.
        int fromOlder = HistoryUi.editorWindowFrom(52, 100, 51, 48);
        check(fromOlder == 27
                        && HistoryUi.editorListPosition(fromOlder, 48, 51)
                                == 24,
                "salir por Anterior recentra la ventana");
        // Al salir por arriba (mas reciente), igual, sin pasar del fin.
        int fromNewer = HistoryUi.editorWindowFrom(0, 100, 60, 48);
        check(fromNewer == 36
                        && HistoryUi.editorListPosition(fromNewer, 48, 60)
                                == 24,
                "salir por Siguiente recentra la ventana");
        check(HistoryUi.editorWindowFrom(0, 100, 99, 48) == 52,
                "ventana nunca pasa del final de la serie");
        check(HistoryUi.editorWindowFrom(90, 100, 99, 48) == 52,
                "ventana caducada se ajusta al encoger la serie");
        // Busqueda por fecha de un punto antiguo: ventana centrada.
        check(HistoryUi.editorWindowFrom(-1, 100, 10, 48) == 0,
                "punto antiguo buscado: ventana desde el principio");

        // Posicion en la lista: 1 arriba (mas reciente de la ventana).
        check(HistoryUi.editorListPosition(52, 48, 99) == 1,
                "el mas reciente es el punto 1 de la lista");
        check(HistoryUi.editorListPosition(52, 48, 52) == 48,
                "el mas antiguo de la ventana es el 48");
        check(HistoryUi.editorListPosition(52, 48, 88) == 12,
                "posicion intermedia en la lista");
        check(HistoryUi.editorListPosition(52, 48, 10) == -1
                        && HistoryUi.editorListPosition(52, 48, -1) == -1,
                "fuera de la ventana no hay posicion");
        check(HistoryUi.editorPositionText(12, 48, "01/01/2026 16:00")
                        .equals("Punto 12 de 48 en la lista"
                                + " · 01/01/2026 16:00"),
                "texto de posicion con fecha");
        check(HistoryUi.editorPositionText(-1, 0, "")
                        .equals("Sin puntos en la lista."),
                "texto de posicion sin puntos");

        // Ventana propia del editor (v3.6): filas completas segun
        // el alto de pantalla, nunca menos de 5 ni mas de 9.
        check(HistoryUi.editorListRows(800) == 7,
                "ventana editor: pantalla alta, 7 filas");
        check(HistoryUi.editorListRows(700) == 6,
                "ventana editor: pantalla media, 6 filas");
        check(HistoryUi.editorListRows(400) == 5
                        && HistoryUi.editorListRows(0) == 5,
                "ventana editor: horizontal o sin dato, minimo 5");
        check(HistoryUi.editorListRows(1400) == 9,
                "ventana editor: pantalla muy alta, maximo 9");

        // ---- Desplegable de serie del editor (v3.7) ----
        check(HistoryUi.editorDropdownLabel(null, 0, true)
                        .equals("Serie: ✓ Interior ▾"),
                "desplegable cerrado: una fila con la serie elegida");
        check(HistoryUi.editorDropdownLabel("Exterior", 1, true)
                        .equals("Serie: ✓ Exterior · canal 1 ▾"),
                "desplegable cerrado: nombre editable y canal");
        check(HistoryUi.editorSeriesLabel("Dormitorio", 2, true, false)
                        .equals("Dormitorio · canal 2"),
                "desplegable: serie con sensor sin marcar");
        check(HistoryUi.editorSeriesLabel(null, 3, false, false)
                        .equals("Canal 3 · sin sensor"),
                "desplegable: canal sin sensor atenuado y explicable");
        check(HistoryUi.editorSeriesLabel(null,
                        HistoryUi.EDITOR_PRESSURE_SERIES, true, true)
                        .equals("✓ Presión"),
                "desplegable: presion elegida con marca");
        boolean[] has = new boolean[12];
        has[0] = true; has[1] = true; has[2] = true;
        int[] order = HistoryUi.editorSeriesOrder(has);
        check(order.length == 4 && order[0] == 0 && order[1] == 1
                        && order[2] == 2
                        && order[3] == HistoryUi.EDITOR_PRESSURE_SERIES,
                "desplegable v3.16: sin canales vacios, presion al final");
        boolean[] none = new boolean[12];
        int[] orderNone = HistoryUi.editorSeriesOrder(none);
        check(orderNone.length == 2 && orderNone[0] == 0
                        && orderNone[1] == HistoryUi.EDITOR_PRESSURE_SERIES,
                "desplegable v3.16: sin sensores, solo interior y presion");
        boolean[] all = new boolean[12];
        java.util.Arrays.fill(all, true);
        int[] orderAll = HistoryUi.editorSeriesOrder(all);
        check(orderAll[11] == 11
                        && orderAll[12] == HistoryUi.EDITOR_PRESSURE_SERIES,
                "desplegable: todos con sensor, presion al final");
        check(HistoryUi.editorDropdownRows(800) == 6
                        && HistoryUi.editorDropdownRows(700) == 5
                        && HistoryUi.editorDropdownRows(400) == 4
                        && HistoryUi.editorDropdownRows(0) == 6
                        && HistoryUi.editorDropdownRows(1400) == 8,
                "desplegable: filas visibles segun alto de pantalla");

        // ---- Visor v3.8: linea corta y desplegables ----
        check(HistoryUi.archiveSummaryText(762, 3174)
                        .equals("762 muestras · 3,1 KB"),
                "archivo: una linea corta con muestras y tamano");
        check(HistoryUi.archiveSummaryText(1, 512)
                        .equals("1 muestra · 512 B"),
                "archivo: singular y bytes");
        check(HistoryUi.archiveSummaryText(0, 0)
                        .equals("0 muestras · 0 B"),
                "archivo vacio en una linea");
        check(HistoryUi.archiveSummaryText(100000, 1572864)
                        .equals("100000 muestras · 1,50 MB"),
                "archivo grande en MB con coma");
        check(HistoryUi.viewerSensorsDropdownLabel(
                        Arrays.asList("Interior", "Exterior", "Dormitorio"))
                        .equals("Sensores: Interior, Exterior, Dormitorio ▾"),
                "desplegable sensores: los tres en una fila");
        check(HistoryUi.viewerSensorsDropdownLabel(
                        Arrays.asList("Interior"))
                        .equals("Sensores: Interior ▾"),
                "desplegable sensores: uno solo");
        check(HistoryUi.viewerSensorsDropdownLabel(
                        new java.util.ArrayList<String>())
                        .equals("Sensores: ninguno ▾"),
                "desplegable sensores: ninguno");
        String many = HistoryUi.viewerSensorsDropdownLabel(Arrays.asList(
                "Interior", "Exterior", "Dormitorio", "Canal 3",
                "Canal 4", "Canal 5"));
        check(many.contains("Canal 5") && !many.contains("más")
                        && many.endsWith("▾"),
                "desplegable sensores: todos enteros, sin resumir");
        String longName = HistoryUi.viewerSensorsDropdownLabel(
                Arrays.asList("Nombre larguisimo del sensor de la cocina"));
        check(longName.contains("Nombre larguisimo del sensor de la cocina")
                        && !longName.contains("…"),
                "desplegable sensores: nombre largo entero, sin recorte");
        check(HistoryUi.viewerStationDropdownLabel("IDTW218H")
                        .equals("Estación: IDTW218H ▾"),
                "desplegable estacion en una fila");
        check(HistoryUi.viewerRangeDropdownLabel("Semana")
                        .equals("Rango: Semana ▾"),
                "desplegable rango: Semana entera, sin Sem...");
        // ---- Selector de presión v3.28 ----
        check(HistoryUi.pressureShowsStation(HistoryUi.PRESSURE_STATION)
                        && !HistoryUi.pressureShowsSea(
                                HistoryUi.PRESSURE_STATION),
                "presion: modo estacion solo curva de estacion");
        check(!HistoryUi.pressureShowsStation(HistoryUi.PRESSURE_SEA)
                        && HistoryUi.pressureShowsSea(
                                HistoryUi.PRESSURE_SEA),
                "presion: modo nivel del mar solo esa curva");
        check(HistoryUi.pressureShowsStation(HistoryUi.PRESSURE_BOTH)
                        && HistoryUi.pressureShowsSea(
                                HistoryUi.PRESSURE_BOTH),
                "presion: modo las dos, ambas curvas");
        check(HistoryUi.pressureModeOrDefault(HistoryUi.PRESSURE_SEA)
                        == HistoryUi.PRESSURE_SEA
                        && HistoryUi.pressureModeOrDefault(99)
                                == HistoryUi.PRESSURE_BOTH
                        && HistoryUi.pressureModeOrDefault(-1)
                                == HistoryUi.PRESSURE_BOTH,
                "presion: modo guardado invalido vuelve a las dos");
        check(HistoryUi.pressureNeedsAltitudeNotice(
                        HistoryUi.PRESSURE_SEA, false, false)
                        && HistoryUi.pressureNeedsAltitudeNotice(
                                HistoryUi.PRESSURE_BOTH, false, false),
                "presion: sin altitud ni corregida, aviso");
        check(!HistoryUi.pressureNeedsAltitudeNotice(
                        HistoryUi.PRESSURE_STATION, false, false)
                        && !HistoryUi.pressureNeedsAltitudeNotice(
                                HistoryUi.PRESSURE_BOTH, true, false)
                        && !HistoryUi.pressureNeedsAltitudeNotice(
                                HistoryUi.PRESSURE_SEA, false, true),
                "presion: sin aviso si no se pide o se puede calcular");
        float sea = HistoryUi.seaLevelPressure(999.0f, 120, Float.NaN);
        check(sea > 1011f && sea < 1016f,
                "presion: nivel del mar a 120 m suma unos 14 hPa");
        check(HistoryUi.seaLevelPressure(1013.2f, 0, 15f) == 1013.2f,
                "presion: a 0 m nivel del mar es la de estacion");
        check(Float.isNaN(HistoryUi.seaLevelPressure(
                        999.0f, Integer.MIN_VALUE, Float.NaN))
                        && Float.isNaN(HistoryUi.seaLevelPressure(
                                Float.NaN, 120, Float.NaN)),
                "presion: sin altitud o hueco, NaN sin inventar");
        int[] vOrder = HistoryUi.viewerSensorOrder(has);
        check(vOrder.length == 3 && vOrder[0] == 0 && vOrder[1] == 1
                        && vOrder[2] == 2,
                "desplegable sensores v3.16: sin canales vacios");
        int[] vOrderNone = HistoryUi.viewerSensorOrder(none);
        check(vOrderNone.length == 1 && vOrderNone[0] == 0,
                "desplegable sensores v3.16: sin sensores, solo interior");
        int[] vis = HistoryUi.visibleDownloadChannels(has);
        check(vis.length == 3 && vis[0] == 0 && vis[1] == 1 && vis[2] == 2,
                "selector descarga v3.16: interior, exterior y dormitorio");
        int[] visNone = HistoryUi.visibleDownloadChannels(none);
        check(visNone.length == 1 && visNone[0] == 0,
                "selector descarga v3.16: sin sensores, solo interior");

        // ---- Indicador rojo de descarga (v3.8) ----
        check(HistoryUi.downloadRemainingHours(84) == 84
                        && HistoryUi.downloadRemainingHours(0) == 168
                        && HistoryUi.downloadRemainingHours(168) == 0
                        && HistoryUi.downloadRemainingHours(999) == 0
                        && HistoryUi.downloadRemainingHours(-5) == 168,
                "descarga: quedan 168 menos recibidas, acotado");
        // v4.20 (propuesta C): título y detalle separados para
        // la banda centrada con barra; unidades sin partir.
        check(HistoryUi.downloadBannerTitle("Exterior", 2, 3,
                        HistoryUi.PHASE_RECEIVING)
                        .equals("● Bajando histórico · Exterior"
                                + " (2\u00A0de\u00A03)")
                        && HistoryUi.downloadBannerDetail(84,
                                HistoryUi.PHASE_RECEIVING)
                        .equals("quedan 84\u00A0de\u00A0168"),
                "v4.20 banda: titulo y detalle de la serie");
        check(HistoryUi.downloadBannerTitle("Interior", 1, 1,
                        HistoryUi.PHASE_ASKING)
                        .equals("● Bajando histórico · Interior")
                        && HistoryUi.downloadBannerDetail(0,
                                HistoryUi.PHASE_ASKING)
                        .equals("quedan 168\u00A0de\u00A0168"),
                "v4.20 banda: un solo canal, sin posicion");
        check(HistoryUi.downloadBannerDetail(100,
                        HistoryUi.PHASE_PRESSURE)
                        .equals("presión: quedan 68\u00A0de\u00A0168"),
                "v4.20 banda: fase de presion aparte");
        check(HistoryUi.downloadBannerTitle("Dormitorio", 3, 3,
                        HistoryUi.PHASE_SAVING)
                        .equals("● Guardando histórico · Dormitorio"
                                + " (3\u00A0de\u00A03)"),
                "v4.20 banda: guardando al final del canal");
        check(HistoryUi.downloadProgressPermille(0) == 0
                        && HistoryUi.downloadProgressPermille(84) == 500
                        && HistoryUi.downloadProgressPermille(168) == 1000
                        && HistoryUi.downloadProgressPermille(999) == 1000
                        && HistoryUi.downloadProgressPermille(-5) == 0,
                "v4.20 banda: barra = recibidas de 168, acotada");
        check(HistoryUi.downloadDrainText(1)
                        .equals("● Bajando histórico: queda 1 canal…")
                        && HistoryUi.downloadDrainText(2)
                        .equals("● Bajando histórico: quedan 2 canales…"),
                "aviso rojo: entre canales cuenta los que quedan");

        // ---- Estadísticas del visor (v3.9) ----
        check(HistoryUi.viewerStatsRangeText("05/12/2026 23:34",
                        "13/12/2026 23:58")
                        .equals("05/12/2026 23:34 — 13/12/2026 23:58"),
                "v4.12 estadisticas: fechas completas en una linea");
        String interior = HistoryUi.viewerStatsSensorText("Interior",
                true, 18.7, 23.0, 20.9, "°C", 179);
        check(interior.equals("Interior:\n  mín 18,7 · máx 23,0 "
                        + "· media 20,9 °C · 179 muestras"),
                "estadisticas: enter tras los dos puntos, datos en una linea");
        check(interior.split("\n").length == 2
                        && interior.split("\n")[1].startsWith("  mín"),
                "estadisticas: datos sangrados en una sola linea");
        String exterior = HistoryUi.viewerStatsSensorText("Exterior",
                true, 2.7, 12.0, 6.8, "°C", 178);
        check(exterior.equals("Exterior:\n  mín 2,7 · máx 12,0 "
                        + "· media 6,8 °C · 178 muestras"),
                "estadisticas: exterior igual, sin muestras sueltas");
        check(HistoryUi.viewerStatsSensorText("Dormitorio", false,
                        0, 0, 0, "°C", 0)
                        .equals("Dormitorio:\n  sin datos"),
                "estadisticas: sin datos tras el enter");
        String presion = HistoryUi.viewerStatsSensorText("Presión",
                true, 948.0, 951.0, 950.5, "hPa", 179);
        check(presion.split("\n").length == 2
                        && presion.contains("media 950,5 hPa · 179 muestras"),
                "estadisticas: presion tambien en una linea de datos");
        check(HistoryUi.viewerStatsSensorText("Interior", true,
                        20.0, 20.0, 20.0, "°C", 1)
                        .endsWith("· 1 muestra"),
                "estadisticas: singular con una muestra");


        // ---- Ajuste medido de estadísticas (v3.10) ----
        // La v3.9 fiaba el ajuste al autoSize y en el móvil del
        // usuario «muestras» seguía suelto: con alto libre el texto
        // envuelve antes de encoger. Ahora se mide de verdad.
        // Medidor sintético conservador: 0,52 em por carácter.
        HistoryUi.TextMeasurer measurer =
                new HistoryUi.TextMeasurer() {
            public float measure(String text, float textPx) {
                return text.length() * 0.52f * textPx;
            }
        };
        String block = HistoryUi.viewerStatsRangeText(
                        "06/12/2026 09:36", "14/12/2026 10:00")
                + "\n" + HistoryUi.viewerStatsSensorText("Interior",
                        true, 18.7, 23.0, 20.9, "°C", 184)
                + "\n" + HistoryUi.viewerStatsSensorText("Exterior",
                        true, 2.7, 12.0, 6.8, "°C", 184)
                + "\n" + HistoryUi.viewerStatsSensorText("Dormitorio",
                        true, 19.8, 21.4, 20.5, "°C", 5);
        // Pantalla de referencia: ~360 dp menos raíz/página/tarjeta/
        // barra = ~232 dp útiles; densidad 2.
        HistoryUi.StatsFit fitPhone = HistoryUi.fitViewerStats(
                block, 232f * 2f, 2f, 2f, measurer);
        check(statsFitOk(fitPhone, 232f * 2f, 2f, measurer),
                "ajuste: en 232 dp cada dato cabe en una linea");
        check(fitPhone.level == 2
                        && fitPhone.text.contains(
                                "mín 18,7 máx 23,0 med 20,9 °C (184)")
                        && !fitPhone.text.contains("\nmuestras")
                        && !fitPhone.text.contains(" muestras"),
                "ajuste: formato corto sin muestras sueltas");
        check(fitPhone.textPx / 2f >= 10.5f
                        && fitPhone.textPx / 2f <= 13f,
                "ajuste: letra legible en el movil de referencia");
        // Pantalla ancha: formato completo a 13 sp.
        HistoryUi.StatsFit fitWide = HistoryUi.fitViewerStats(
                block, 420f * 2f, 2f, 2f, measurer);
        check(fitWide.level == 0 && fitWide.text.contains("184 muestras")
                        && statsFitOk(fitWide, 420f * 2f, 2f, measurer),
                "ajuste: en pantalla ancha, formato completo");
        // Estrecha y muy estrecha: acorta más, nunca corta.
        HistoryUi.StatsFit fitNarrow = HistoryUi.fitViewerStats(
                block, 180f * 2f, 2f, 2f, measurer);
        check(fitNarrow.level == 4
                        && statsFitOk(fitNarrow, 180f * 2f, 2f, measurer)
                        && fitNarrow.text.startsWith(
                                "06/12/2026 09:36 — 14/12/2026 10:00\n"),
                "v4.12 ajuste: en 180 dp el rango sigue en una linea");
        HistoryUi.StatsFit fitTiny = HistoryUi.fitViewerStats(
                block, 140f * 2f, 2f, 2f, measurer);
        check(fitTiny.level == 4
                        && statsFitOk(fitTiny, 140f * 2f, 2f, measurer),
                "ajuste: en 140 dp ultimo formato, sigue cabiendo");
        // Presión, el caso peor por dígitos y unidad.
        String blockP = HistoryUi.viewerStatsRangeText(
                        "06/12/2026 09:36", "14/12/2026 10:00")
                + "\n" + HistoryUi.viewerStatsSensorText("Presión",
                        true, 948.0, 951.0, 950.5, "hPa", 8760);
        HistoryUi.StatsFit fitP = HistoryUi.fitViewerStats(
                blockP, 232f * 2f, 2f, 2f, measurer);
        check(statsFitOk(fitP, 232f * 2f, 2f, measurer)
                        && fitP.text.contains("950,5")
                        && fitP.text.contains("8760"),
                "ajuste: presion con 8760 muestras cabe entera");
        // Letra grande del sistema (x1,5 y x2): cabe igual.
        HistoryUi.StatsFit fitBig = HistoryUi.fitViewerStats(
                block, 232f * 2f, 2f, 3f, measurer);
        check(statsFitOk(fitBig, 232f * 2f, 2f, measurer),
                "ajuste: letra grande x1,5 sigue en una linea");
        HistoryUi.StatsFit fitHuge = HistoryUi.fitViewerStats(
                block, 232f * 2f, 2f, 4f, measurer);
        check(statsFitOk(fitHuge, 232f * 2f, 2f, measurer)
                        && fitHuge.textPx / 2f >= 8.5f,
                "ajuste: letra enorme x2 cabe sin bajar de 8,5 dp");
        // Nombre larguísimo: envuelve el nombre, no los datos.
        String blockLong = HistoryUi.viewerStatsRangeText(
                        "06/12/2026 09:36", "14/12/2026 10:00")
                + "\n" + HistoryUi.viewerStatsSensorText(
                        "Sensor de la cocina de arriba del todo",
                        true, 18.7, 23.0, 20.9, "°C", 184);
        HistoryUi.StatsFit fitLong = HistoryUi.fitViewerStats(
                blockLong, 232f * 2f, 2f, 2f, measurer);
        check(statsFitOk(fitLong, 232f * 2f, 2f, measurer)
                        && fitLong.text.contains(
                                "Sensor de la cocina de arriba del todo:"),
                "ajuste: nombre largo no rompe la linea de datos");
        // Negativos y singular en los niveles cortos.
        check(HistoryUi.viewerStatsLineAtLevel(
                        "  mín -2,7 · máx 3,0 · media 0,1 °C · 1 muestra",
                        2).equals("  mín -2,7 máx 3,0 med 0,1 °C (1)"),
                "ajuste: negativos y singular al acortar");
        check(HistoryUi.viewerStatsLineAtLevel("  sin datos", 4)
                        .equals("  sin datos"),
                "ajuste: sin datos no se toca");

        // ---- Panel superpuesto en horizontal (v3.14) ----
        String blockOverlay = HistoryUi.viewerStatsRangeText(
                        "05/12/2026 21:07", "14/12/2026 15:12")
                + "\n" + HistoryUi.viewerStatsSensorText("Interior",
                        true, 18.7, 23.0, 20.8, "°C", 195)
                + "\n" + HistoryUi.viewerStatsSensorText("Exterior",
                        true, 2.7, 12.0, 6.7, "°C", 194)
                + "\n" + HistoryUi.viewerStatsSensorText("Dormitorio",
                        true, 19.8, 23.1, 20.7, "°C", 15);
        String compact = HistoryUi.compactViewerStats(blockOverlay);
        check(compact.equals(
                "05/12/2026 21:07 — 14/12/2026 15:12\n"
                + "Interior: mín 18,7 · máx 23,0 · media 20,8 °C"
                + " · 195 muestras\n"
                + "Exterior: mín 2,7 · máx 12,0 · media 6,7 °C"
                + " · 194 muestras\n"
                + "Dormitorio: mín 19,8 · máx 23,1 · media 20,7 °C"
                + " · 15 muestras"),
                "superpuesto: rango y una linea por serie, sin perder datos");
        // Horizontal de referencia: 800 dp de ancho, panel hasta 540 dp
        // utiles; densidad 3 (2400x1080).
        HistoryUi.StatsFit fitOverlay =
                HistoryUi.fitCompactViewerStats(
                        blockOverlay, 540f * 3f, 3f, 3f, measurer);
        check(fitOverlay.level == 0
                        && fitOverlay.text.equals(compact)
                        && fitOverlay.textPx / 3f <= 12f
                        && fitOverlay.textPx / 3f >= 10.5f,
                "superpuesto: formato completo en letra pequena");
        boolean overlayLinesFit = true;
        for (String line : fitOverlay.text.split("\n", -1)) {
            if (measurer.measure(line, fitOverlay.textPx)
                    > 540f * 3f * 0.985f - 3f) overlayLinesFit = false;
        }
        check(overlayLinesFit,
                "superpuesto: cada linea cabe entera en el panel");
        // Panel estrecho: acorta sin partir palabras ni perder valores.
        HistoryUi.StatsFit fitOverlayNarrow =
                HistoryUi.fitCompactViewerStats(
                        blockOverlay, 300f * 3f, 3f, 3f, measurer);
        boolean narrowLinesFit = true;
        for (String line : fitOverlayNarrow.text.split("\n", -1)) {
            if (measurer.measure(line, fitOverlayNarrow.textPx)
                    > 300f * 3f * 0.985f - 3f) narrowLinesFit = false;
        }
        check(narrowLinesFit
                        && fitOverlayNarrow.text.contains("Interior:")
                        && fitOverlayNarrow.text.contains("195")
                        && fitOverlayNarrow.text.contains("Dormitorio:"),
                "superpuesto estrecho: acorta y conserva valores");
        check(HistoryUi.compactViewerStats(
                HistoryUi.viewerStatsRangeText(
                        "13/12/2026 20:30", "14/12/2026 20:30")
                + "\n" + HistoryUi.viewerStatsSensorText(
                        "Dormitorio", false, 0, 0, 0, "°C", 0))
                .endsWith("Dormitorio: sin datos"),
                "superpuesto: sin datos en una linea");

        // ---- Altitud y estado restaurado (v3.28) ----
        check(HistoryUi.altitudeButtonLabel(
                        HistoryUi.ALTITUDE_NONE)
                        .equals("Introducir altitud"),
                "altitud: boton sin valor invita a introducirla");
        check(HistoryUi.altitudeButtonLabel(120)
                        .equals("Altitud: 120 m"),
                "altitud: boton muestra el valor guardado");
        check(HistoryUi.altitudeButtonLabel(121)
                        .equals("Altitud: 121 m"),
                "altitud: al cambiarla el texto cambia con ella");
        check(HistoryUi.parseAltitude("") == HistoryUi.ALTITUDE_NONE
                && HistoryUi.parseAltitude("  ")
                        == HistoryUi.ALTITUDE_NONE
                && HistoryUi.parseAltitude(null)
                        == HistoryUi.ALTITUDE_NONE,
                "altitud: vacio la quita");
        check(HistoryUi.parseAltitude("120") == 120
                && HistoryUi.parseAltitude(" 120,4 ") == 120
                && HistoryUi.parseAltitude("120.6") == 121
                && HistoryUi.parseAltitude("-12") == -12,
                "altitud: entero y decimal con coma redondean");
        check(HistoryUi.parseAltitude("abc")
                        == HistoryUi.ALTITUDE_INVALID
                && HistoryUi.parseAltitude("9001")
                        == HistoryUi.ALTITUDE_INVALID
                && HistoryUi.parseAltitude("-501")
                        == HistoryUi.ALTITUDE_INVALID
                && HistoryUi.parseAltitude("64a0")
                        == HistoryUi.ALTITUDE_INVALID,
                "altitud: texto y fuera de rango no valen");
        check(HistoryUi.indexOrDefault(0, 3, 1) == 0
                && HistoryUi.indexOrDefault(2, 3, 1) == 2
                && HistoryUi.indexOrDefault(3, 3, 1) == 1
                && HistoryUi.indexOrDefault(-1, 3, 1) == 1,
                "estado restaurado fuera de rango vuelve al defecto");

        check(HistoryUi.unsavedText("Exterior")
                        .contains("no se pudo guardar")
                && HistoryUi.unsavedText("Exterior")
                        .contains("No se da por descargado")
                && HistoryUi.unsavedText("Exterior")
                        .contains("reintentarlo"),
                "v4.3: aviso recibido sin guardar, reintentable");


        // v4.6 resultado/altitud
        check(!HistoryUi.resultText("", false, 0, 0, 0, "",
                "Interior").contains("✓"),
                "v4.6 incompleta sin nombre no lleva check");
        check(HistoryUi.parseAltitude("7000")
                == HistoryUi.ALTITUDE_INVALID,
                "v4.6 altitud fuera de rango plausible rechazada");
        check(HistoryUi.parseAltitude("120,6") == 121,
                "v4.6 altitud decimal redondea (avisado en UI)");


        // v4.7 M5/L6: diagnostico acotado/deduplicado, caducidad
        check(HistoryUi.capText("1234567890", 4).startsWith("1234")
                && HistoryUi.capText("1234567890", 4).length() < 80,
                "v4.7 M5 texto diagnostico acotado");
        java.util.List<String> dup47 = HistoryUi.dedupeConsecutive(
                java.util.Arrays.asList("a", "a", "a", "b", "b", "c"));
        check(dup47.size() == 3 && dup47.get(0).contains("(x3)")
                && dup47.get(1).contains("(x2)"),
                "v4.7 M5 registro deduplicado con contador");
        {
            es.bar218hg.estacion.StationState st47 =
                    new es.bar218hg.estacion.StationState();
            long now47 = 100000000L;
            st47.slots[1].temp = 2f; st47.slots[1].hum = 80f;
            st47.slots[1].updatedAt = now47 - 14 * 60000L;
            check(st47.sensorRecent(1, now47),
                    "v4.7 L6 dato de 14 min reciente");
            st47.slots[1].updatedAt = now47 - 16 * 60000L;
            check(!st47.sensorRecent(1, now47),
                    "v4.7 L6 caducado >15 min sin dato reciente");
            st47.slots[1].updatedAt = now47;
            st47.linkMask = 1; // canal 1 sin enlace segun estacion
            check(st47.sensorStale(1)
                    && !st47.sensorRecent(1, now47),
                    "v4.7 L6 sensorStale consultado (hielo/prevision)");
            st47.pressure = 1000f;
            st47.pressureAt = now47 - 16 * 60000L;
            check(!st47.pressureRecent(now47),
                    "v4.7 L6 presion caducada >15 min");
        }

        // ---- Auditoria seguridad v4.8 (M2/B2/B5) ----
        {
            StringBuilder diag = new StringBuilder();
            boolean allFit = true;
            for (int i = 0; i < 5000; i++) {
                allFit &= HistoryUi.appendCapped(diag,
                        "trama tardia numero " + i + "\n", 60000);
            }
            check(!allFit && diag.length() <= 60000
                    && diag.toString().contains("acotado"),
                    "M2 appendCapped acota diagnostico: "
                            + diag.length());
            check(HistoryUi.validSalt("0123456789abcdef0123456789abcdef")
                    && !HistoryUi.validSalt("")
                    && !HistoryUi.validSalt("abcd")
                    && !HistoryUi.validSalt(null)
                    && !HistoryUi.validSalt(
                            "0123456789abcdef0123456789abcdeg"),
                    "B5 sal valida solo 32 hex");
            StringBuilder h64 = new StringBuilder();
            for (int i = 0; i < 64; i++) h64.append('a');
            check(HistoryUi.validHash(h64.toString())
                    && !HistoryUi.validHash("abc")
                    && !HistoryUi.validHash(null),
                    "B5 huella valida solo 64 hex");
            check(HistoryUi.altitudeOrNone(650) == 650
                    && HistoryUi.altitudeOrNone(99999)
                            == HistoryUi.ALTITUDE_NONE
                    && HistoryUi.altitudeOrNone(Integer.MAX_VALUE)
                            == HistoryUi.ALTITUDE_NONE,
                    "B2 altitud cargada fuera de rango descartada");
            check(Float.isNaN(HistoryUi.seaLevelPressure(
                    Float.POSITIVE_INFINITY, 650, 15))
                    && Float.isNaN(HistoryUi.seaLevelPressure(
                            950, 99999, 15))
                    && Float.isFinite(HistoryUi.seaLevelPressure(
                            950, 650, Float.POSITIVE_INFINITY)),
                    "B2 presion nivel mar sin Infinity ni altitud imposible");
        }

        // ---- v4.11 textos nunca cortados ----
        {
            String conf = UiTextLogic.confidence("alta", 85, 48);
            check(conf.contains("85\u00A0%")
                    && conf.contains("48\u00A0min")
                    && !conf.contains("85 %"),
                    "v4.11 confianza: numero y unidad inseparables");
            // v4.17: la edad del sensor va una sola vez, arriba
            // («· hace 3 h 16 min»); sin linea duplicada debajo.
            check(UiTextLogic.ageText(196).equals("3 h 16 min"),
                    "v4.17 edad arriba: 3 h 16 min una sola vez");
            check(UiTextLogic.ageText(10).equals("10 min"),
                    "v4.17 edad arriba: 10 min una sola vez");
            float[] mm = UiTextLogic.decodeMinMax(
                    UiTextLogic.encodeMinMax(7.4f, 10.9f, 64f, 75f));
            check(mm[0] == 7.4f && mm[1] == 10.9f
                    && mm[2] == 64f && mm[3] == 75f,
                    "v4.17 min/max restaurados al reabrir");
            float[] bad = UiTextLogic.decodeMinMax("99,1,200,-5");
            check(Float.isNaN(bad[0]) && Float.isNaN(bad[2])
                    && Float.isNaN(UiTextLogic.decodeMinMax(null)[0])
                    && Float.isNaN(UiTextLogic.decodeMinMax(
                            "basura")[1]),
                    "v4.17 min/max corruptos no se inventan");
            check(HistoryUi.viewerStatsRangeText(
                            "06/12/2026 07:32", "18/12/2026 03:27")
                    .equals("06/12/2026 07:32 — 18/12/2026 03:27"),
                    "v4.12 rango de fechas en una sola linea");
            check(UiTextLogic.fittedSp(16, 10.5f, 200, 400) == 10.5f
                    && UiTextLogic.fittedSp(16, 10.5f, 400, 200) == 16f,
                    "v4.11 autoajuste acotado y legible");
            String units = UiTextLogic.keepUnitsTogether(
                    "936,0 hPa en casa · +2,7 hPa en 6 h · 68 % HR");
            check(units.contains("936,0\u00A0hPa")
                    && units.contains("6\u00A0h")
                    && units.contains("68\u00A0% HR"),
                    "v4.11 unidades inseparables en motivos");
            // v4.15 edad de la ultima prevision, entera y legible
            String heldConf = UiTextLogic.forecastConfidence(
                    "alta", 85, 170, true, 170);
            check(heldConf.equals("Confianza alta · 85\u00A0%\n"
                            + "Previsión de hace "
                            + "2\u00A0h 50\u00A0min"),
                    "v4.15 de hace 2 h 50 min en su linea: " + heldConf);
            // v4.16: la linea amarilla no envuelve ni tapa el
            // subtitulo; corta y con el caso visto en el movil.
            check(UiTextLogic.forecastConfidence(
                            "alta", 77, 90, true, 90)
                            .equals("Confianza alta · 77\u00A0%\n"
                                    + "Previsión de hace "
                                    + "1\u00A0h 30\u00A0min")
                    && heldConf.split("\n")[1].length() <= 30,
                    "v4.16 linea amarilla corta en una linea");
            check(UiTextLogic.ageText(48).equals("48 min")
                    && UiTextLogic.ageText(120).equals("2 h")
                    && UiTextLogic.ageText(1500).equals("1 d 1 h")
                    && UiTextLogic.forecastConfidence(
                            "media", 60, 5, true, 0)
                            .contains("Previsión de hace 1\u00A0min"),
                    "v4.15 edades legibles sin truncar");
            check(UiTextLogic.confidence("alta", 85, 170)
                            .contains("Datos de hace 2\u00A0h 50\u00A0min"),
                    "v4.15 datos viejos tambien en h y min");
        }

        // ---- v4.13 icono bateria: tres estados ----
        check(UiTextLogic.batteryState(false, false)
                        == UiTextLogic.BATTERY_UNKNOWN
                    && UiTextLogic.batteryState(false, true)
                        == UiTextLogic.BATTERY_UNKNOWN,
                "v4.13 bateria sin trama reciente: desconocida «?»");
        check(UiTextLogic.batteryState(true, false)
                        == UiTextLogic.BATTERY_OK,
                "v4.13 bateria bit 0: correcta verde sin «?»");
        check(UiTextLogic.batteryState(true, true)
                        == UiTextLogic.BATTERY_LOW,
                "v4.13 bateria bit 1: baja roja con «!»");

        // ---- v4.14 bateria persistida sin caducidad ----
        int[] saved = UiTextLogic.decodeBattery(
                UiTextLogic.encodeBattery(0x3FF, 0x002));
        check(saved[0] == 0x3FF && saved[1] == 0x002
                    && UiTextLogic.batteryState(
                            (saved[0] & 1) != 0,
                            (saved[1] & 1) != 0)
                        == UiTextLogic.BATTERY_OK
                    && UiTextLogic.batteryState(
                            (saved[0] & 2) != 0,
                            (saved[1] & 2) != 0)
                        == UiTextLogic.BATTERY_LOW,
                "v4.14 ultimo estado guardado se recupera tal cual");
        check(UiTextLogic.decodeBattery(null)[0] == 0
                    && UiTextLogic.decodeBattery("basura")[0] == 0
                    && UiTextLogic.decodeBattery("2048:0")[0] == 0
                    && UiTextLogic.decodeBattery("1:2")[0] == 0,
                "v4.14 sin dato o corrupto: desconocida «?», no inventa");

        // ---- v4.18 bateria de la base (Interior) ----
        int[] base = UiTextLogic.decodeBattery(
                UiTextLogic.encodeBattery(
                        UiTextLogic.BATTERY_BASE_BIT | 1,
                        UiTextLogic.BATTERY_BASE_BIT));
        check((base[0] & UiTextLogic.BATTERY_BASE_BIT) != 0
                    && UiTextLogic.batteryState(true, true)
                        == UiTextLogic.BATTERY_LOW
                    && (base[0] & 1) != 0 && (base[1] & 1) == 0,
                "v4.18 base persistida sin pisar sensores");
        check(UiTextLogic.decodeBattery("1023:2")[0] == 1023,
                "v4.18 mascaras de versiones anteriores legibles");

        System.out.println("TestHistoryUi: " + checks
                + " comprobaciones en verde");
    }


    /** ¿Caben fechas y datos en una línea al tamaño elegido? */
    static boolean statsFitOk(HistoryUi.StatsFit fit, float availablePx,
                              float density,
                              HistoryUi.TextMeasurer measurer) {
        float usable = availablePx * 0.985f - density;
        String[] lines = fit.text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            boolean mustFit = i == 0 || lines[i].startsWith(" ");
            if (mustFit
                    && measurer.measure(lines[i], fit.textPx) > usable) {
                return false;
            }
        }
        return true;
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
