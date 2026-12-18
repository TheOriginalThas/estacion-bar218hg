package es.bar218hg.estacion;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Previsión local de 12 h calculada por la app (v3.17), sin
 * Internet y sin usar el código de pronóstico de la estación.
 * Solo entran presión (actual e histórico horario) y el sensor
 * Exterior (temperatura/humedad actuales e histórico). Interior
 * y Dormitorio no se usan: son datos de interior.
 *
 * Modelo transparente por puntuaciones: nivel y tendencia de la
 * presión a nivel del mar (1/3/6/12/24 h y aceleración), humedad,
 * punto de rocío (Magnus), distancia temperatura-rocío y sus
 * tendencias, con hora/época para niebla y helada. No mide
 * lluvia ni viento: es una estimación local, no un servicio oficial.
 *
 * v4.8: a las puntuaciones se suma un modelo logístico pequeño
 * (4 salidas de 12 h: lluvia, empeora, mejora, helada; 26 rasgos
 * solo de presión/Exterior/hora/época) con pesos preajustados
 * que se adaptan al entorno con el uso local acotado de abajo.
 * Sin Internet en la app: los pesos van embebidos. La niebla no
 * sale de ese modelo: se infiere por la señal humedad/rocío
 * (wetScores), que distingue saturación por enfriamiento
 * nocturno (niebla) de humedad que entra con presión cayendo
 * (lluvia). Si los datos propios no dan para previsión, se
 * muestra la de la estación (icono de la consola si el
 * protocolo lo da; si no, el equivalente por presión),
 * diciéndolo, en vez de «Datos insuficientes».
 *
 * Aprendizaje acotado y en mínimo espacio: NO se guarda log de
 * casos. Al entrenar retrospectivamente, cada caso se evalúa y
 * se descarta; solo quedan pesos/contadores/calibradores
 * agregados + marca de agua (<2 KB, no crece con los años).
 * Evaluación con etiquetas PROXY sacadas
 * de presión+Exterior (episodio húmedo, niebla/helada proxy,
 * estabilidad, mejora/empeoramiento de presión). La lluvia real
 * no se mide, así que la etiqueta nunca es verdad absoluta.
 * El ajuste es bayesiano/logístico suave: sesgo por régimen y
 * calibración de confianza, con mínimo de muestras, decay y
 * límites duros; un fallo no rompe el modelo base.
 */
public class ForecastModel {

    // Regímenes (salida)
    public static final int UNKNOWN = 0;
    public static final int STABLE_DRY = 1;
    public static final int STABLE_COLD = 2;
    public static final int CLOUDY = 3;
    public static final int WORSEN_RAIN = 4;
    public static final int RAIN = 5;
    public static final int SNOW = 6;
    public static final int IMPROVE = 7;
    public static final int FOG_FROST = 8;
    public static final int UNSTABLE = 9;
    public static final int REGIMES = 10;

    // Iconos: mismos códigos que IconView (5 = niebla, nuevo)
    public static final int ICON_PARTIAL = 0;
    public static final int ICON_CLOUD = 1;
    public static final int ICON_RAIN = 2;
    public static final int ICON_SUN = 3;
    public static final int ICON_SNOW = 4;
    public static final int ICON_FOG = 5;
    public static final int ICON_UNKNOWN = -1;

    public static class Input {
        public long nowMs;
        public int hourLocal;      // 0..23
        public int month;          // 1..12
        public double seaPressure = Double.NaN;   // hPa nivel del mar
        public double homePressure = Double.NaN;  // hPa en casa
        public double dp1 = Double.NaN;
        public double dp3 = Double.NaN, dp6 = Double.NaN;
        public double dp12 = Double.NaN, dp24 = Double.NaN;
        public double extTemp = Double.NaN, extHum = Double.NaN;
        public double dHum1 = Double.NaN, dHum3 = Double.NaN;
        public double dHum6 = Double.NaN;
        public double dDew1 = Double.NaN, dDew3 = Double.NaN;
        public double dDew6 = Double.NaN;
        public double dTemp3 = Double.NaN, dTemp6 = Double.NaN;
        public double dSpread3 = Double.NaN, dSpread6 = Double.NaN;
        public int dayOfYear = 1;  // 1..366
        /** Icono de previsión de la consola: 0..4, -1 sin dato. */
        public int stationForecast = -1;
        public long stationForecastAgeMin = -1;
        /** Solo en vivo: si falta dato propio, enseñar la de la
         *  estación. En entrenamiento retrospectivo va a false
         *  para no aprender de la previsión ajena. */
        public boolean allowStationFallback = false;
        /** 0..1: cantidad/recencia de datos usados. */
        public double quality = 0;
        /** Edad (min) del dato Exterior/presion usado; -1 sin dato. */
        public long extAgeMin = -1;
        public long pressureAgeMin = -1;
    }

    public static final int SOURCE_APP = 0;
    public static final int SOURCE_STATION = 1;
    public static final int SOURCE_STATION_EQUIV = 2;
    // v4.10: sin prevision (datos insuficientes/viejos). Antes
    // el defecto era SOURCE_APP y una salida UNKNOWN parecia
    // prevision propia a quien mirara solo source.
    public static final int SOURCE_NONE = 3;
    // Señal húmeda inferida por humedad/rocío (v4.8)
    public static final int WET_NONE = 0;
    public static final int WET_RAIN = 1;
    public static final int WET_FOG = 2;
    // Cabezas del modelo logístico de 12 h
    public static final int HEAD_RAIN = 0;
    public static final int HEAD_WORSEN = 1;
    public static final int HEAD_IMPROVE = 2;
    public static final int HEAD_FROST = 3;
    public static final int HEADS = 4;

    public static class Output {
        public int regime = UNKNOWN;
        public int icon = ICON_UNKNOWN;
        public String phrase = "Datos insuficientes";
        public String subphrase = "Sin previsión fiable";
        public int confidence = 35;
        public String confidenceLabel = "baja";
        public final List<String> reasons = new ArrayList<String>();
        public double dew = Double.NaN, spread = Double.NaN;
        public int source = SOURCE_NONE;
        public int wetSignal = WET_NONE;
        /** Probabilidades 12 h del modelo; NaN sin previsión. */
        public double pRain = Double.NaN, pWorsen = Double.NaN;
        public double pImprove = Double.NaN, pFrost = Double.NaN;
        /** Para la histéresis: margen y prob. de la categoría. */
        public double scoreMargin = 0, probBest = 0;
        /** v4.15: salida retenida (ultima valida), con su edad. */
        public boolean held = false;
        public long heldAgeMin = -1;
    }

    /** Punto de rocío Magnus (°C). NaN si faltan datos. */
    public static double dewPoint(double tempC, double humPct) {
        // B2: Infinity no es un dato; sin esto ok() lo dejaba
        // pasar y el rocio/prevision salian con valores absurdos.
        if (!Double.isFinite(tempC) || !Double.isFinite(humPct)
                || tempC < -100 || tempC > 80
                || humPct <= 0 || humPct > 100) return Double.NaN;
        double a = 17.27, b = 237.7;
        double alpha = (a * tempC) / (b + tempC)
                + Math.log(humPct / 100.0);
        double dew = (b * alpha) / (a - alpha);
        return Double.isFinite(dew) ? dew : Double.NaN;
    }

    private static boolean ok(double v) {
        return Double.isFinite(v);
    }
    private static double clamp(double v, double lo, double hi) {
        if (Double.isNaN(v)) return 0;
        return Math.max(lo, Math.min(hi, v));
    }
    private static String fmt1(double v) {
        return String.format(Locale.ROOT, "%.1f", v).replace('.', ',');
    }
    private static String fmtSigned1(double v) {
        return (v > 0 ? "+" : "") + fmt1(v);
    }

    // Pesos preajustados que se adaptan al entorno (v4.8):
    // 4 cabezas logísticas x 26 rasgos, embebidos, sin Internet.
    // El aprendizaje local solo mueve un desplazamiento acotado
    // por cabeza (Learning.headOffset), nunca estos pesos.
    private static final double[][] WEIGHTS = {
        // lluvia en 12 h
        {-0.8155, -1.7535, -0.1901, -0.3181, 0.1507, -0.6583,
         0.1519, -1.0084, 0.7893, 0.0864, 1.8499, -0.2728, 0.4455,
         0.0934, -0.3356, 0.5213, -0.2562, -0.0806, -0.3419,
         0.3601, 0.1776, -0.3773, -0.0340, -0.1823, -0.0721,
         0.0507},
        // empeora en 12 h
        {-0.4951, -0.7957, -0.3714, -0.2031, -0.7268, 0.3784,
         -0.5776, -1.8565, 0.1934, 0.2925, 1.9533, -0.3585,
         0.7552, 0.3296, -0.4271, 0.0914, 0.0337, 0.2483, -0.6179,
         0.2445, -0.2604, -0.7047, 1.5074, -0.0988, 0.0966,
         -0.2886},
        // mejora en 12 h
        {-2.8424, -0.8346, 1.3093, -0.1127, 0.7048, -0.1058,
         0.7403, 1.2208, 0.1042, 0.0106, -1.2368, 0.0525, -0.3706,
         0.0395, 0.0503, 0.1104, -0.0067, -1.8408, 0.3289,
         0.2738, 1.0222, 0.9712, -1.1867, 0.1743, -0.2668,
         -0.0004},
        // helada en 12 h
        {-8.2270, 0.7657, -0.2179, -0.0397, -0.5216, 0.3029,
         -0.0206, -4.2058, -0.3821, -0.4347, -3.5185, -0.0550,
         -0.6013, -0.2952, 0.7748, -0.0174, -0.0378, -1.9492,
         1.6049, 0.6142, 2.1129, 0.3960, -1.0965, -0.0018,
         0.6000, 1.7076},
    };

    private static double clipF(double v, double lo, double hi) {
        return !Double.isFinite(v) ? 0
                : Math.max(lo, Math.min(hi, v));
    }

    /** Valor aprendido saneado: NaN/Infinity no envenenan. */
    private static double sane(double v, double lo, double hi) {
        return Double.isFinite(v)
                ? Math.max(lo, Math.min(hi, v)) : 0;
    }

    /**
     * Rasgos del modelo, en el mismo orden y escala con que se
     * ajustaron los pesos. Solo presión + Exterior + hora/época.
     * Rasgo ausente = 0 (neutro), nunca inventado.
     */
    public static double[] features(Input in, double dew,
                                    double spread) {
        double sat = clipF((in.extHum - 80) / 20.0, 0, 1)
                * clipF((3 - spread) / 3.0, 0, 1);
        double night = (in.hourLocal >= 20 || in.hourLocal < 8)
                ? 1 : 0;
        double p = ok(in.seaPressure) ? in.seaPressure : Double.NaN;
        return new double[]{
            1.0,
            clipF((p - 1013) / 10.0, -3, 3),
            clipF(in.dp1, -2, 2),
            clipF(in.dp3 / 2.0, -2.5, 2.5),
            clipF(in.dp6 / 3.0, -2.5, 2.5),
            clipF(in.dp12 / 4.0, -2.5, 2.5),
            clipF(in.dp24 / 6.0, -2.5, 2.5),
            clipF((in.extTemp - 10) / 10.0, -2, 3),
            clipF((in.extHum - 70) / 20.0, -3, 1.5),
            clipF((spread - 4) / 3.0, -1.5, 3),
            clipF((dew - 5) / 10.0, -2.5, 2.5),
            clipF(in.dHum3 / 10.0, -3, 3),
            clipF(in.dHum6 / 15.0, -3, 3),
            clipF(in.dDew3 / 2.0, -2.5, 2.5),
            clipF(in.dDew6 / 3.0, -2.5, 2.5),
            clipF(in.dTemp6 / 3.0, -2.5, 2.5),
            clipF(in.dSpread3 / 2.0, -2.5, 2.5),
            Math.sin(2 * Math.PI * in.hourLocal / 24.0),
            Math.cos(2 * Math.PI * in.hourLocal / 24.0),
            Math.sin(2 * Math.PI * in.dayOfYear / 365.25),
            Math.cos(2 * Math.PI * in.dayOfYear / 365.25),
            night * sat,
            clipF(-in.dp6 / 4.0, 0, 1.5) * sat,
            clipF(in.dDew3 / 2.0, -1, 2)
                    * clipF(-in.dp3 / 2.0, -1, 2),
            clipF(in.dHum3 / 10.0, -2, 2)
                    * clipF((in.extHum - 70) / 30.0, 0, 1),
            clipF((3 - in.extTemp) / 5.0, -1, 1.5) * sat,
        };
    }

    /** Probabilidades 12 h [lluvia, empeora, mejora, helada]. */
    public static double[] probabilities(Input in, double dew,
            double spread, Learning learning) {
        double[] x = features(in, dew, spread);
        double[] out = new double[HEADS];
        for (int h = 0; h < HEADS; h++) {
            double z = learning != null
                    ? sane(learning.headOffset[h],
                            -Learning.MAX_HEAD_OFFSET,
                            Learning.MAX_HEAD_OFFSET) : 0;
            for (int i = 0; i < x.length; i++) {
                z += WEIGHTS[h][i] * x[i];
            }
            out[h] = 1.0 / (1.0 + Math.exp(
                    -Math.max(-30, Math.min(30, z))));
        }
        return out;
    }

    /**
     * Lluvia probable frente a niebla por humedad exterior
     * (v4.8). No basta la HR bruta: sube también al enfriarse el
     * aire. Lluvia: HR sube rápido hacia saturación Y el rocío
     * sube (entra humedad absoluta) con presión bajando. Niebla:
     * HR alta y T-rocío pequeño de noche/madrugada, presión
     * estable, temperatura bajando hacia el rocío y rocío casi
     * quieto (saturación por enfriamiento, no por humedad nueva).
     * Devuelve {puntuación lluvia, puntuación niebla}.
     */
    public static double[] wetScores(Input in, double spread) {
        double rain = 0, fog = 0;
        boolean night = in.hourLocal >= 20 || in.hourLocal < 8;
        // Entrada de humedad absoluta: el rocío sube.
        if (ok(in.dDew3) && in.dDew3 >= 0.8) rain += 1.2;
        if (ok(in.dDew6) && in.dDew6 >= 1.5) rain += 0.8;
        if (ok(in.dHum3) && in.dHum3 >= 6) rain += 1.0;
        if (ok(in.dHum1) && in.dHum1 >= 3) rain += 0.6;
        if (ok(in.dHum6) && in.dHum6 >= 12) rain += 0.6;
        if (in.extHum >= 85 && ok(spread) && spread <= 2.5) {
            rain += 0.8;
        }
        if (ok(in.dSpread3) && in.dSpread3 <= -0.8) rain += 0.5;
        // Frente entrando: presión bajando.
        if (ok(in.dp3) && in.dp3 <= -1) rain += 1.0;
        if (ok(in.dp6) && in.dp6 <= -2) rain += 0.8;
        // Niebla de radiación: saturación nocturna tranquila.
        if (in.extHum >= 92) fog += 1.2;
        else if (in.extHum >= 88) fog += 0.6;
        if (ok(spread) && spread <= 1.5) fog += 1.4;
        else if (ok(spread) && spread <= 2.5) fog += 0.6;
        if (night) fog += 1.0;
        if (ok(in.dp6) && in.dp6 > -1) fog += 0.8; // estable
        if (ok(in.dTemp6) && in.dTemp6 <= -1.5) fog += 0.8;
        if (ok(in.dTemp3) && in.dTemp3 <= -1) fog += 0.4;
        // Rocío quieto: la HR subió por enfriamiento.
        if (ok(in.dDew3) && Math.abs(in.dDew3) <= 0.5) fog += 0.6;
        if (ok(in.dp6) && in.dp6 <= -2.5) fog -= 1.5;
        if (ok(in.dDew3) && in.dDew3 >= 1.2) fog -= 1.0;
        return new double[]{rain, fog};
    }

    public static int wetSignal(Input in, double spread) {
        double[] sc = wetScores(in, spread);
        if (sc[0] >= 3.0 && sc[0] > sc[1] + 0.5) return WET_RAIN;
        if (sc[1] >= 3.5 && sc[1] >= sc[0]) return WET_FOG;
        return WET_NONE;
    }

    /**
     * Previsión de la estación cuando la propia no da (v4.8):
     * icono de la consola si el protocolo lo da y es reciente;
     * si no, equivalente por nivel/tendencia de presión a nivel
     * del mar. Siempre diciendo de quién es. Null si no hay ni
     * icono ni presión reciente: entonces sí, datos insuficientes.
     */
    private static Output stationFallback(Input in, double dew,
                                          double spread) {
        if (!in.allowStationFallback) return null;
        boolean codeOk = in.stationForecast >= 0
                && in.stationForecast <= 4
                && in.stationForecastAgeMin >= 0
                && in.stationForecastAgeMin <= 120;
        boolean pressureOk = ok(in.seaPressure)
                && in.pressureAgeMin >= 0
                && in.pressureAgeMin <= 120;
        if (!codeOk && !pressureOk) return null;
        Output o = new Output();
        o.dew = dew;
        o.spread = spread;
        o.confidence = codeOk ? 45 : 40;
        o.confidenceLabel = "baja";
        if (codeOk) {
            o.source = SOURCE_STATION;
            o.subphrase = "Previsión de la estación";
            switch (in.stationForecast) {
                case 0:
                    o.regime = CLOUDY;
                    o.phrase = "Parcialmente nuboso";
                    o.icon = ICON_PARTIAL;
                    break;
                case 1:
                    o.regime = CLOUDY;
                    o.phrase = "Nuboso";
                    o.icon = ICON_CLOUD;
                    break;
                case 2:
                    o.regime = RAIN;
                    o.phrase = "Lluvia";
                    o.icon = ICON_RAIN;
                    break;
                case 3:
                    o.regime = STABLE_DRY;
                    o.phrase = "Soleado";
                    o.icon = ICON_SUN;
                    break;
                default:
                    o.regime = SNOW;
                    o.phrase = "Nieve";
                    o.icon = ICON_SNOW;
                    break;
            }
            o.reasons.add("Icono de la consola, no de la app");
        } else {
            o.source = SOURCE_STATION_EQUIV;
            o.subphrase = "Equivalente al de la estación";
            double dp6 = ok(in.dp6) ? in.dp6
                    : (ok(in.dp3) ? in.dp3 * 2 : 0);
            double p = in.seaPressure;
            if ((p <= 1005 && dp6 <= -1.5) || dp6 <= -4) {
                o.regime = RAIN;
                o.phrase = "Lluvia probable";
                o.icon = ICON_RAIN;
            } else if (dp6 <= -2 || p <= 1008) {
                o.regime = WORSEN_RAIN;
                o.phrase = "Empeora: lluvia";
                o.icon = ICON_RAIN;
            } else if (p >= 1018 && dp6 >= -0.5) {
                o.regime = STABLE_DRY;
                o.phrase = "Soleado";
                o.icon = ICON_SUN;
            } else if (dp6 >= 2) {
                o.regime = IMPROVE;
                o.phrase = "Mejora";
                o.icon = ICON_PARTIAL;
            } else if (ok(in.extHum) && in.extHum >= 85) {
                o.regime = CLOUDY;
                o.phrase = "Nuboso";
                o.icon = ICON_CLOUD;
            } else {
                o.regime = CLOUDY;
                o.phrase = "Parcialmente nuboso";
                o.icon = ICON_PARTIAL;
            }
            o.reasons.add("Sin icono de consola: por presión");
        }
        o.reasons.add("Datos propios insuficientes aún");
        if (ok(in.seaPressure)) {
            o.reasons.add("Nivel del mar: "
                    + fmt1(in.seaPressure) + " hPa");
        } else if (ok(in.homePressure)) {
            o.reasons.add(fmt1(in.homePressure) + " hPa en casa");
        }
        return o;
    }

    /** Rangos fisicos: fuera de ellos el dato se trata como
     *  ausente, no como un valor extremo que mande en la
     *  prevision (B2: Infinity y valores imposibles). */
    private static void sanitize(Input in) {
        if (!ok(in.seaPressure) || in.seaPressure < 800
                || in.seaPressure > 1100) {
            in.seaPressure = Double.NaN;
        }
        if (!ok(in.homePressure) || in.homePressure < 400
                || in.homePressure > 1100) {
            in.homePressure = Double.NaN;
        }
        if (!ok(in.extTemp) || in.extTemp < -60
                || in.extTemp > 60) in.extTemp = Double.NaN;
        if (!ok(in.extHum) || in.extHum < 0 || in.extHum > 100) {
            in.extHum = Double.NaN;
        }
        in.dp1 = trendOrNaN(in.dp1, 50);
        in.dp3 = trendOrNaN(in.dp3, 80);
        in.dp6 = trendOrNaN(in.dp6, 120);
        in.dp12 = trendOrNaN(in.dp12, 160);
        in.dp24 = trendOrNaN(in.dp24, 200);
        in.dHum1 = trendOrNaN(in.dHum1, 100);
        in.dHum3 = trendOrNaN(in.dHum3, 100);
        in.dHum6 = trendOrNaN(in.dHum6, 100);
        in.dDew1 = trendOrNaN(in.dDew1, 60);
        in.dDew3 = trendOrNaN(in.dDew3, 60);
        in.dDew6 = trendOrNaN(in.dDew6, 60);
        in.dTemp3 = trendOrNaN(in.dTemp3, 60);
        in.dTemp6 = trendOrNaN(in.dTemp6, 60);
        in.dSpread3 = trendOrNaN(in.dSpread3, 60);
        in.dSpread6 = trendOrNaN(in.dSpread6, 60);
        if (!Double.isFinite(in.quality)) in.quality = 0;
    }

    private static double trendOrNaN(double v, double maxAbs) {
        return ok(v) && Math.abs(v) <= maxAbs ? v : Double.NaN;
    }

    public static Output predict(Input in, Learning learning) {
        sanitize(in);
        Output o = new Output();
        o.dew = dewPoint(in.extTemp, in.extHum);
        o.spread = ok(o.dew) && ok(in.extTemp)
                ? in.extTemp - o.dew : Double.NaN;

        boolean hasPressure = ok(in.seaPressure) || ok(in.homePressure);
        boolean hasExt = ok(in.extTemp) && ok(in.extHum);
        if (!hasPressure || !hasExt) {
            Output fb = stationFallback(in, o.dew, o.spread);
            if (fb != null) return fb;
            o.reasons.add("Faltan presión o Exterior recientes");
            o.reasons.add("No se inventa una previsión");
            if (ok(in.homePressure)) {
                o.reasons.add(fmt1(in.homePressure) + " hPa en casa");
            }
            return o;
        }

        // v4.6: sin tendencia real no se dice «estable»: no hay
        // previsión fiable. Y datos viejos no son actuales.
        if ((in.extAgeMin > 120) || (in.pressureAgeMin > 120)) {
            Output fb = stationFallback(in, o.dew, o.spread);
            if (fb != null) return fb;
            o.reasons.add("Datos de hace mas de 2 h: no son actuales");
            o.reasons.add("No se inventa una previsión");
            return o;
        }
        if (!ok(in.dp6) && !ok(in.dp3)) {
            Output fb = stationFallback(in, o.dew, o.spread);
            if (fb != null) return fb;
            o.reasons.add("Sin tendencia de presión suficiente");
            o.reasons.add("No se inventa una previsión");
            if (ok(in.homePressure)) {
                o.reasons.add(fmt1(in.homePressure) + " hPa en casa");
            }
            return o;
        }
        double p = ok(in.seaPressure) ? in.seaPressure : in.homePressure;
        double dp6 = ok(in.dp6) ? in.dp6 : in.dp3 * 2;
        double dp3 = ok(in.dp3) ? in.dp3 : dp6 / 2;
        double accel = dp3 - (dp6 - dp3); // >0 caída frena / subida acelera
        double hum = in.extHum, temp = in.extTemp;
        // Rocio NaN no inventa spread seco (v4.6): neutro.
        double spread = o.spread;
        double dHum = ok(in.dHum6) ? in.dHum6 : 0;
        double dDew = ok(in.dDew6) ? in.dDew6 : 0;
        boolean night = in.hourLocal >= 20 || in.hourLocal < 8;
        boolean winter = in.month == 12 || in.month <= 2;

        double wet = 0, stable = 0, improve = 0, fog = 0, cloud = 0;
        // Nivel de presión
        if (p >= 1022) stable += 2.2;
        else if (p >= 1018) stable += 1.6;
        else if (p >= 1014) stable += 0.8;
        else if (p <= 998) wet += 2.2;
        else if (p <= 1005) wet += 1.6;
        else if (p <= 1010) wet += 0.8;
        // Tendencia 6 h y aceleración
        if (dp6 <= -5) wet += 2.6;
        else if (dp6 <= -3) wet += 2.0;
        else if (dp6 <= -1.5) wet += 1.2;
        else if (dp6 <= -0.7) wet += 0.5;
        if (dp6 >= 4) { improve += 2.4; stable += 0.8; }
        else if (dp6 >= 2.5) { improve += 1.8; stable += 0.6; }
        else if (dp6 >= 1.2) { improve += 1.0; stable += 0.5; }
        else if (dp6 >= 0.5) stable += 0.5;
        if (accel <= -1.5 && dp6 < 0) wet += 0.8;   // caída acelera
        if (accel >= 1.5 && dp6 > 0) improve += 0.6;
        if (ok(in.dp24) && in.dp24 <= -8) wet += 0.6;
        if (ok(in.dp24) && in.dp24 >= 8) stable += 0.5;
        // Humedad / rocío / spread
        if (hum >= 90) { wet += 1.4; fog += 1.2; cloud += 1.0; }
        else if (hum >= 82) { wet += 0.9; fog += 0.7; cloud += 0.9; }
        else if (hum >= 72) { wet += 0.4; cloud += 0.7; }
        else if (hum <= 55) stable += 0.9;
        else if (hum <= 65) stable += 0.4;
        if (spread <= 1.0) { wet += 1.5; fog += 2.0; }
        else if (spread <= 2.0) { wet += 1.1; fog += 1.2; }
        else if (spread <= 3.5) { wet += 0.6; cloud += 0.6; }
        else if (spread >= 7) stable += 1.0;
        else if (spread >= 5) stable += 0.6;
        if (dHum >= 12) wet += 1.1;
        else if (dHum >= 6) wet += 0.6;
        else if (dHum <= -12) { stable += 0.7; improve += 0.5; }
        else if (dHum <= -6) stable += 0.4;
        if (dDew >= 2) wet += 0.5;
        else if (dDew <= -2) stable += 0.4;
        // Niebla/helada: noche, aire saturado, presión no desplomándose
        if (night && spread <= 1.5 && hum >= 85 && dp6 > -2) fog += 1.6;
        if (temp <= 1 && spread <= 2 && dp6 > -2) fog += 0.8;
        if (winter && night && temp <= 3 && spread <= 2.5) fog += 0.5;
        if (dp6 <= -3) fog -= 1.5; // frente entrando, no niebla de radiación
        // v4.8 lluvia frente a niebla por humedad/rocío: la señal
        // explícita manda sobre la HR bruta de arriba.
        o.wetSignal = wetSignal(in, spread);
        if (o.wetSignal == WET_RAIN) { wet += 1.2; fog -= 0.8; }
        if (o.wetSignal == WET_FOG) { fog += 1.4; wet -= 0.7; }

        double[] score = new double[REGIMES];
        score[STABLE_DRY] = stable;
        score[STABLE_COLD] = stable + (temp <= 6 ? 0.7 : -0.5);
        score[CLOUDY] = cloud + (Math.abs(dp6) < 1.5 ? 0.5 : 0);
        score[WORSEN_RAIN] = wet;
        score[RAIN] = wet - 0.4 + (hum >= 88 && spread <= 2 ? 0.8 : 0);
        // Nieve exige humedad de verdad (v4.6), no solo frio.
        score[SNOW] = (temp <= 1.5 && hum >= 70
                && ok(spread) && spread <= 3.5)
                ? wet + 0.9 : -2.0;
        score[IMPROVE] = improve + (p < 1018 ? 0.5 : -0.3);
        score[FOG_FROST] = fog;
        score[UNSTABLE] = Math.max(0, wet - 1.2)
                + (Math.abs(dp6) >= 2 && hum < 75 ? 0.8 : 0);

        // v4.8 modelo de pesos preajustados (12 h): desplaza las
        // puntuaciones según la probabilidad frente a su base.
        double[] probs = probabilities(in, o.dew, spread, learning);
        o.pRain = probs[HEAD_RAIN];
        o.pWorsen = probs[HEAD_WORSEN];
        o.pImprove = probs[HEAD_IMPROVE];
        o.pFrost = probs[HEAD_FROST];
        score[RAIN] += 2.4 * (o.pRain - 0.17);
        score[WORSEN_RAIN] += 2.0 * (o.pWorsen - 0.25);
        score[IMPROVE] += 2.2 * (o.pImprove - 0.14);
        score[FOG_FROST] += 1.8 * (o.pFrost - 0.06);
        score[STABLE_DRY] += 1.2 * (0.17 - o.pRain);
        score[STABLE_COLD] += 1.2 * (0.17 - o.pRain);
        if (temp <= 1.5 && hum >= 70) {
            score[SNOW] += 2.6 * (o.pRain - 0.17);
        }

        if (learning != null) {
            for (int r = 1; r < REGIMES; r++) {
                score[r] += sane(learning.bias[r],
                        -Learning.MAX_BIAS, Learning.MAX_BIAS);
            }
        }

        int best = STABLE_DRY;
        for (int r = 2; r < REGIMES; r++) {
            if (score[r] > score[best]) best = r;
        }
        double second = -99;
        for (int r = 1; r < REGIMES; r++) {
            if (r != best && score[r] > second) second = score[r];
        }
        double margin = score[best] - Math.max(0, second);
        o.scoreMargin = margin;
        switch (best) {
            case RAIN: case SNOW: o.probBest = o.pRain; break;
            case WORSEN_RAIN: o.probBest = o.pWorsen; break;
            case IMPROVE: o.probBest = o.pImprove; break;
            case FOG_FROST:
                o.probBest = Math.max(o.pFrost,
                        o.wetSignal == WET_FOG ? 0.65 : 0);
                break;
            default: o.probBest = 1 - o.pRain; break;
        }

        // Frases cortas, que quepan sin huérfanos
        switch (best) {
            case STABLE_COLD:
                o.phrase = "Estable y frío";
                o.subphrase = "Sin lluvia probable";
                o.icon = ICON_SUN;
                break;
            case STABLE_DRY:
                o.phrase = temp >= 18 ? "Estable y seco" : "Estable, sin lluvia";
                o.subphrase = "Tiempo tranquilo";
                o.icon = ICON_SUN;
                break;
            case CLOUDY:
                o.phrase = "Nubes sin lluvia";
                o.subphrase = "Sin lluvia clara";
                o.icon = ICON_CLOUD;
                break;
            case WORSEN_RAIN:
                o.phrase = "Empeora: lluvia";
                o.subphrase = "probable en 12 h";
                o.icon = ICON_RAIN;
                break;
            case RAIN:
                o.phrase = "Lluvia probable";
                o.subphrase = "en las próximas 12 h";
                o.icon = ICON_RAIN;
                break;
            case SNOW:
                o.phrase = "Nieve o aguanieve";
                o.subphrase = "posible en 12 h";
                o.icon = ICON_SNOW;
                break;
            case IMPROVE:
                o.phrase = "Mejora tras frente";
                o.subphrase = "Cada vez más seco";
                o.icon = ICON_PARTIAL;
                break;
            case FOG_FROST:
                o.phrase = temp <= 1 ? "Helada o niebla" : "Niebla o rocío";
                o.subphrase = "al amanecer";
                o.icon = ICON_FOG;
                break;
            default:
                best = UNSTABLE;
                o.phrase = "Inestable";
                o.subphrase = "Chubascos posibles";
                o.icon = ICON_PARTIAL;
                break;
        }
        o.regime = best;
        o.source = SOURCE_APP;

        double conf = 52 + margin * 9 + score[best] * 2.5
                + (clamp(in.quality, 0, 1) - 0.6) * 18;
        conf = 0.7 * conf + 0.3 * (35 + 55 * o.probBest);
        if (learning != null) {
            conf += sane(learning.calibration[best], -18, 12);
        }
        o.confidence = (int) Math.round(clamp(conf, 35, 88));
        o.confidenceLabel = o.confidence >= 72 ? "alta"
                : (o.confidence >= 55 ? "media" : "baja");

        // Motivos con cifras reales, como el boceto aprobado
        String trend = dp6 >= 0.7 ? "subiendo"
                : (dp6 <= -0.7 ? "bajando" : "estable");
        if (ok(in.seaPressure)) {
            o.reasons.add("Nivel del mar: "
                    + fmt1(in.seaPressure) + " hPa · " + trend);
        } else {
            o.reasons.add("Presión en casa: "
                    + fmt1(in.homePressure) + " hPa · " + trend);
        }
        o.reasons.add("Exterior: " + fmt1(temp) + " °C · "
                + Math.round(hum) + " % HR · rocío "
                + (ok(o.dew) ? fmt1(o.dew) + " °C" : "—"));
        StringBuilder third = new StringBuilder();
        if (ok(in.homePressure) && ok(in.seaPressure)) {
            third.append(fmt1(in.homePressure)).append(" hPa en casa · ");
        }
        // Con señal húmeda clara, ella manda en la línea y el
        // dp6 sobra: si no, la línea se hace demasiado larga.
        if (ok(in.dp6) && o.wetSignal == WET_NONE) {
            third.append(fmtSigned1(in.dp6)).append(" hPa en 6 h");
        }
        // Solo si es un cambio claro y en formato corto: la
        // línea debe caber en la tarjeta sin cortarse.
        if (o.wetSignal == WET_RAIN) {
            if (third.length() > 0 && !third.toString().endsWith("· "))
                third.append(" · ");
            third.append("HR y rocío suben: lluvia");
        } else if (o.wetSignal == WET_FOG) {
            if (third.length() > 0 && !third.toString().endsWith("· "))
                third.append(" · ");
            third.append("saturación calma: niebla");
        } else if (ok(in.dHum6) && Math.abs(in.dHum6) >= 8) {
            if (third.length() > 0) third.append(" · ");
            third.append("HR ").append(fmtSigned1(in.dHum6))
                    .append(" %/6 h");
        }
        if (third.length() == 0) {
            third.append(!ok(spread)
                    ? "sin punto de rocío fiable"
                    : spread >= 5 ? "aire seco, sin frente a la vista"
                    : "aire húmedo, vigilar cambios");
        }
        o.reasons.add(third.toString());
        return o;
    }

    // ---------------- Aprendizaje local acotado ----------------

    /** Resultado observable proxy de las 12 h siguientes. */
    public static class Outcome {
        public int samples;          // horas Exterior válidas
        public double wetFraction;   // HR>=90 o spread<=1,5
        public double humMean = Double.NaN;
        public boolean fogProxy;     // >=2 h spread<=1 y T<=4
        public double pressureDelta = Double.NaN;
        public double pressureSwing = Double.NaN;
        // Cobertura real de la ventana (v4.6): huecos no sesgan.
        public long firstSampleMin = -1;
        public long lastSampleMin = -1;
        public long maxGapMin = 0;
        // Etiquetas proxy v4.8 para las cabezas del modelo.
        // Lluvia proxy exige episodio húmedo que no sea solo
        // niebla tranquila (saturación fría, presión estable y
        // rocío sin subir): eso es niebla, no lluvia.
        public boolean labelsReady;
        public boolean rainProxy, worsenProxy;
        public boolean improveProxy, frostProxy;
        public boolean coverageOk() {
            return samples >= 8 && firstSampleMin >= 0
                    && lastSampleMin - firstSampleMin >= 540
                    && maxGapMin <= 180;
        }
    }

    public static class Record {
        public long tMin;
        public int regime;
        public int confidence;
        public double seaP, dp6, temp, hum, spread, dHum6;
        public boolean evaluated;
        /** Probabilidades predichas, para adaptar las cabezas. */
        public final double[] probs = new double[HEADS];
        public boolean hasProbs;
    }

    public static class Learning {
        public static final double MAX_BIAS = 0.35;
        public static final double MIN_SAMPLES = 8;
        public final double[] bias = new double[REGIMES];
        public final double[] calibration = new double[REGIMES];
        public final double[] effectiveN = new double[REGIMES];
        // v4.8 adaptación local de las cabezas preajustadas:
        // solo un desplazamiento logístico acotado por cabeza.
        public static final double MAX_HEAD_OFFSET = 0.6;
        public final double[] headOffset = new double[HEADS];
        public final double[] headN = new double[HEADS];
        // B1: techo del conteo efectivo. El decay 0,995 ya lo
        // deja en ~200 en uso normal; sin techo, un estado
        // corrupto con un conteo enorme (o NaN, que nunca se
        // recuperaba: NaN*0,995+1 = NaN) envenenaba el gate
        // para siempre.
        public static final double MAX_EFFECTIVE_N = 1000;

        static double sanitizeCount(double v) {
            return Double.isFinite(v)
                    ? Math.max(0, Math.min(MAX_EFFECTIVE_N, v)) : 0;
        }
        public final List<Record> records = new ArrayList<Record>();
        /** Última hora ya entrenada retrospectivamente (epoch min). */
        public long processedThroughMin = 0;



        static boolean success(int regime, Outcome oc) {
            switch (regime) {
                case WORSEN_RAIN:
                case RAIN:
                case SNOW:
                    // v4.8: niebla tranquila no cuenta como lluvia
                    return oc.labelsReady ? oc.rainProxy
                            : oc.wetFraction >= 0.25;
                case STABLE_DRY:
                case STABLE_COLD:
                    return oc.wetFraction < 0.15;
                case CLOUDY:
                    return oc.wetFraction >= 0.10
                            || (ok(oc.humMean) && oc.humMean >= 75);
                case IMPROVE:
                    return ok(oc.pressureDelta)
                            && oc.pressureDelta >= 1.5;
                case FOG_FROST:
                    return oc.fogProxy;
                case UNSTABLE:
                    return oc.wetFraction >= 0.15
                            || (ok(oc.pressureSwing)
                                    && oc.pressureSwing >= 4);
                default:
                    return false;
            }
        }

        /**
         * Actualización online acotada. Con pocas muestras apenas
         * mueve; decay suave en el conteo efectivo; límites duros.
         * Devuelve true si evaluó (había datos suficientes).
         */
        public boolean evaluate(Record r, Outcome oc) {
            if (r.evaluated || oc == null || !oc.coverageOk()
                    || r.regime <= 0 || r.regime >= REGIMES) {
                return false;
            }
            r.evaluated = true;
            boolean hit = success(r.regime, oc);
            adaptHeads(r, oc);
            effectiveN[r.regime] =
                    sanitizeCount(effectiveN[r.regime]) * 0.995 + 1;
            double gate = clamp(effectiveN[r.regime] / 24.0, 0, 1);
            if (effectiveN[r.regime] >= MIN_SAMPLES) {
                double step = (hit ? 0.015 : -0.02) * gate;
                bias[r.regime] = clamp(bias[r.regime] + step,
                        -MAX_BIAS, MAX_BIAS);
                int conf = Math.max(0, Math.min(100, r.confidence));
                double err = ((hit ? 100 : 0) - conf) / 100.0;
                calibration[r.regime] = clamp(
                        calibration[r.regime] + err * 1.0 * gate,
                        -18, 12);
            }
            return true;
        }

        /**
         * Adaptación local de las cabezas (v4.8): gradiente
         * logístico sobre el desplazamiento, con mínimo de
         * muestras, puerta suave y límite duro ±0,6. Etiquetas
         * proxy del archivo; sin fuga: la probabilidad guardada
         * es la predicha con el aprendizaje congelado del lote.
         */
        private void adaptHeads(Record r, Outcome oc) {
            if (!r.hasProbs || !oc.labelsReady) return;
            boolean[] y = {oc.rainProxy, oc.worsenProxy,
                    oc.improveProxy, oc.frostProxy};
            for (int h = 0; h < HEADS; h++) {
                if (!Double.isFinite(r.probs[h])) continue;
                double prob = Math.max(0, Math.min(1, r.probs[h]));
                headN[h] = sanitizeCount(headN[h]) * 0.995 + 1;
                if (headN[h] < MIN_SAMPLES) continue;
                // Casos horarios con ventanas de 12 h solapadas:
                // paso pequeño, si no el desplazamiento satura
                // en dos días con casos muy correlacionados.
                double gate = clamp(headN[h] / 48.0, 0, 1);
                double step = 0.015 * gate
                        * ((y[h] ? 1 : 0) - prob);
                headOffset[h] = clamp(headOffset[h] + step,
                        -MAX_HEAD_OFFSET, MAX_HEAD_OFFSET);
            }
        }

        // Persistencia mínima: agregados + marca de agua.
        // 10 regímenes x 3 números: muy por debajo de 2 KB y
        // tamaño constante, no crece con los años.
        public String encode() {
            // v4.6 (v4): el sesgo se mueve en pasos de 0,015;
            // cuantizarlo a 0,1 al persistir lo borraba o lo
            // redondeaba a un valor que nunca aprendio. Ahora
            // 4 decimales; v1-v3 se siguen leyendo como antes.
            StringBuilder sb = new StringBuilder();
            sb.append("v5;").append(processedThroughMin);
            for (int i = 0; i < REGIMES; i++) {
                sb.append(';').append(q4(bias[i])).append(',')
                        .append(q4(calibration[i])).append(',')
                        .append(q4(effectiveN[i]));
            }
            for (int h = 0; h < HEADS; h++) {
                sb.append(';').append(q4(headOffset[h])).append(',')
                        .append(q4(headN[h]));
            }
            return sb.toString();
        }

        private static String q4(double v) {
            return !Double.isFinite(v) ? "x"
                    : String.valueOf(Math.round(v * 10000));
        }
        private static double unq(String s, boolean v4) {
            return "x".equals(s) ? Double.NaN
                    : Long.parseLong(s) / (v4 ? 10000.0 : 10.0);
        }

        public static Learning decode(String s) {
            Learning l = new Learning();
            // B1: estado acotado; uno corrupto enorme no se parsea.
            if (s == null || s.length() > 4096
                    || !(s.startsWith("v1")
                    || s.startsWith("v2")
                    || s.startsWith("v3")
                    || s.startsWith("v4")
                    || s.startsWith("v5"))) return l;
            boolean v4 = s.startsWith("v4") || s.startsWith("v5");
            try {
                String[] lines = s.split("\n");
                String[] head = lines[0].split(";");
                int off = 1;
                if ((s.startsWith("v2") || s.startsWith("v3")
                        || v4) && head.length > 1) {
                    long wm = Long.parseLong(head[1]);
                    // B1: marca futura o absurda = aprendizaje
                    // bloqueado para siempre (o desbordamiento al
                    // sumarle 60). Se reinicia la marca y se
                    // reaprende de los ultimos 30 dias; los pesos
                    // acotados se conservan.
                    long nowMin = System.currentTimeMillis() / 60000L;
                    l.processedThroughMin = wm < 0
                            || wm > nowMin + 1440 ? 0 : wm;
                    off = 2;
                }
                for (int i = 0; i < REGIMES && i + off < head.length; i++) {
                    String[] p = head[i + off].split(",");
                    l.bias[i] = clamp(unq(p[0], v4), -MAX_BIAS, MAX_BIAS);
                    l.calibration[i] = clamp(unq(p[1], v4), -18, 12);
                    l.effectiveN[i] = sanitizeCount(unq(p[2], v4));
                }
                if (s.startsWith("v5")) {
                    int base = off + REGIMES;
                    for (int h = 0; h < HEADS
                            && base + h < head.length; h++) {
                        String[] p = head[base + h].split(",");
                        l.headOffset[h] = clamp(unq(p[0], true),
                                -MAX_HEAD_OFFSET, MAX_HEAD_OFFSET);
                        l.headN[h] = sanitizeCount(unq(p[1], true));
                    }
                }
                // Casos legacy (v1/v2): se descartan, no se guardan.
            } catch (Exception e) {
                return new Learning(); // corrupto: modelo base, sin romper
            }
            return l;
        }
    /**
     * Entrena con el archivo ya descargado: reconstruye la
     * previsión de cada hora pasada con datos hasta esa hora y la
     * evalúa contra las 12 h siguientes ya archivadas. el usuario se
     * conecta 1-2 veces/día: cada conexión aporta ~24 casos y al
     * instalar aprende del archivo existente (últimos 30 días).
     * Marca de agua: ninguna hora se entrena dos veces.
     */
    public int trainRetrospective(SeriesData d, int maxCases) {
        return trainRetrospective(d, maxCases,
                System.currentTimeMillis() / 60000L);
    }

    public int trainRetrospective(SeriesData d, int maxCases,
                                  long nowMin) {
        if (d == null || d.n <= 0 || maxCases <= 0) return 0;
        if (d.tMin == null || d.sea == null || d.home == null
                || d.temp == null || d.hum == null
                || d.n > d.tMin.length || d.n > d.sea.length
                || d.n > d.home.length || d.n > d.temp.length
                || d.n > d.hum.length) return 0;
        // B1: marca envenenada (futura/negativa) no bloquea ni
        // desborda: se reaprende desde la ventana de 30 dias.
        if (processedThroughMin < 0
                || processedThroughMin > nowMin) {
            processedThroughMin = 0;
        }
        long last = d.tMin[d.n - 1];
        // v4.6: nunca entrenar con futuro (marcas importadas o de
        // un reloj mal puesto no son resultados observables).
        long end = Math.min(last, nowMin) - 720;
        long start;
        if (processedThroughMin > 0) {
            start = processedThroughMin + 60;
        } else {
            // Primera hora con tendencia real disponible; antes
            // no hay caso evaluable y la marca no debe atascarse.
            // Aritmetica acotada a la ventana util (B1).
            long first = Math.max(d.tMin[0], end - 30L * 1440);
            start = Math.min(first + 1440, end + 60);
            start = Math.max(start, end - 30L * 1440);
        }
        if (start > end) return 0;
        start = ((start + 59) / 60) * 60;
        int trained = 0, processed = 0;
        // v3.21 anti-fuga intra-lote: todas las previsiones del
        // lote usan el aprendizaje tal como estaba al empezar;
        // evaluar el caso de las 10:00 (resultado hasta 22:00) no
        // puede influir en la previsión reconstruida de las 11:00.
        Learning frozen = new Learning();
        System.arraycopy(bias, 0, frozen.bias, 0, REGIMES);
        System.arraycopy(calibration, 0, frozen.calibration, 0, REGIMES);
        System.arraycopy(headOffset, 0, frozen.headOffset, 0, HEADS);
        System.arraycopy(headN, 0, frozen.headN, 0, HEADS);
        for (long t = start; t <= end && processed < maxCases; t += 60) {
            Input in = inputAt(d, t);
            Output out = predict(in, frozen);
            Record r = new Record();
            r.tMin = t;
            r.regime = out.regime;
            r.confidence = out.confidence;
            r.seaP = in.seaPressure;
            r.dp6 = in.dp6;
            r.temp = in.extTemp;
            r.hum = in.extHum;
            r.spread = out.spread;
            r.dHum6 = in.dHum6;
            r.probs[HEAD_RAIN] = out.pRain;
            r.probs[HEAD_WORSEN] = out.pWorsen;
            r.probs[HEAD_IMPROVE] = out.pImprove;
            r.probs[HEAD_FROST] = out.pFrost;
            r.hasProbs = out.regime != UNKNOWN;
            Outcome oc = outcomeAt(d, t);
            if (!evaluate(r, oc)) {
                // v4.7 (L1): un hueco permanente ya no mata el
                // aprendizaje para siempre. Si la ventana de
                // resultado (t, t+12 h] salio del anillo de 7 dias
                // de la estacion, ya no puede completarse
                // descargando: se salta y la marca avanza. Si aun
                // puede completarse, se espera sin saltar (v4.6).
                boolean cannotComplete = t + 720
                        <= nowMin - 7L * 1440
                        || t + 720 <= last - 7L * 1440;
                if (!cannotComplete) break;
                processedThroughMin = t;
                processed++;
                continue;
            }
            trained++;
            processedThroughMin = t;
            processed++;
        }
        return trained;
    }
    }

    // -------- Series y entrenamiento retrospectivo sin fuga --------

    /** Series horarias alineadas por tMin (epoch minutos UTC). */
    public static class SeriesData {
        public long[] tMin = new long[0];
        public double[] sea = new double[0];
        public double[] home = new double[0];
        public double[] temp = new double[0];
        public double[] hum = new double[0];
        public int n = 0;
    }

    private static int idxAtOrBefore(SeriesData d, long t) {
        int lo = 0, hi = d.n - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) / 2;
            if (d.tMin[mid] <= t) { ans = mid; lo = mid + 1; }
            else hi = mid - 1;
        }
        return ans;
    }

    private static double valueAt(SeriesData d, double[] v, long t,
                                  long maxAgeMin) {
        int i = idxAtOrBefore(d, t);
        while (i >= 0 && Double.isNaN(v[i])
                && t - d.tMin[i] <= maxAgeMin) i--;
        if (i < 0 || t - d.tMin[i] > maxAgeMin) return Double.NaN;
        return v[i];
    }

    private static int idxNearest(SeriesData d, double[] v, long t,
                                  long maxOffMin) {
        int i = idxAtOrBefore(d, t + maxOffMin);
        int best = -1;
        long bestOff = Long.MAX_VALUE;
        for (int k = Math.max(0, i - 4); k <= i && k < d.n; k++) {
            if (Double.isNaN(v[k])) continue;
            long off = Math.abs(d.tMin[k] - t);
            if (off <= maxOffMin && off < bestOff) {
                bestOff = off;
                best = k;
            }
        }
        return best;
    }

    /** Ultima muestra valida en o antes de t, a lo sumo maxAge. */
    private static int idxAtOrBeforeValue(SeriesData d, double[] v,
                                          long t, long maxAgeMin) {
        int i = idxAtOrBefore(d, t);
        while (i >= 0 && Double.isNaN(v[i])
                && t - d.tMin[i] <= maxAgeMin) i--;
        return i >= 0 && t - d.tMin[i] <= maxAgeMin ? i : -1;
    }

    private static double trend(SeriesData d, double[] v, long t,
                                long spanMin) {
        // v4.6: span real. Antes «6 h» podia ser 2,5-9,5 h segun
        // la edad de cada extremo. Ahora cada extremo debe estar
        // cerca de su hora y el span real a +-60 min del nominal.
        // v4.7 (L2): el extremo «ahora» solo usa muestras <= t;
        // antes idxNearest admitia hasta t+60: fuga de futuro en
        // las tendencias (entrenar/predecir con datos de despues).
        // v4.10: el extremo reciente puede ser la ultima hora
        // archivada (p. ej. hace 73 min al reconectar sin trama
        // fresca): la tendencia se ancla a esa muestra, no a
        // «ahora», o dp3/dp6 salian NaN y la prevision propia
        // degradaba a la equivalente de la estacion teniendo
        // historico de sobra. Edad maxima como el valor: 120.
        int nowI = idxAtOrBeforeValue(d, v, t, 120);
        // v4.8: spans cortos (1/3 h) con tolerancia estrecha,
        // si no «1 h» podría ser 0-2 h de verdad.
        long tol = spanMin <= 180 ? 30 : 60;
        int thenI = nowI < 0 ? -1
                : idxNearest(d, v, d.tMin[nowI] - spanMin,
                        tol + 15);
        if (nowI < 0 || thenI < 0) return Double.NaN;
        long realSpan = d.tMin[nowI] - d.tMin[thenI];
        if (Math.abs(realSpan - spanMin) > tol) return Double.NaN;
        return v[nowI] - v[thenI];
    }

    private static long ageOf(SeriesData d, double[] v, long t) {
        int i = idxAtOrBefore(d, t);
        while (i >= 0 && Double.isNaN(v[i])) i--;
        return i < 0 ? -1 : t - d.tMin[i];
    }

    /**
     * Rasgos en t usando SOLO muestras <= t (anti-fuga: cambiar el
     * futuro no cambia esta entrada).
     */
    public static Input inputAt(SeriesData d, long tMin) {
        Input in = new Input();
        // B1: tMin absurdo desbordaba nowMs/Instant.
        if (d == null || tMin < -100000000L
                || tMin > 100000000L) return in;
        in.nowMs = tMin * 60000L;
        ZonedDateTime z = Instant.ofEpochMilli(in.nowMs)
                .atZone(ZoneId.systemDefault());
        in.hourLocal = z.getHour();
        in.month = z.getMonthValue();
        in.dayOfYear = z.getDayOfYear();
        in.seaPressure = valueAt(d, d.sea, tMin, 120);
        in.homePressure = valueAt(d, d.home, tMin, 120);
        in.extTemp = valueAt(d, d.temp, tMin, 120);
        in.extHum = valueAt(d, d.hum, tMin, 120);
        in.extAgeMin = Math.max(ageOf(d, d.temp, tMin),
                ageOf(d, d.hum, tMin));
        in.pressureAgeMin = ok(in.seaPressure)
                ? ageOf(d, d.sea, tMin) : ageOf(d, d.home, tMin);
        double[] p = ok(in.seaPressure) ? d.sea : d.home;
        in.dp1 = trend(d, p, tMin, 60);
        in.dp3 = trend(d, p, tMin, 180);
        in.dp6 = trend(d, p, tMin, 360);
        in.dp12 = trend(d, p, tMin, 720);
        in.dp24 = trend(d, p, tMin, 1440);
        in.dHum1 = trend(d, d.hum, tMin, 60);
        in.dHum3 = trend(d, d.hum, tMin, 180);
        in.dHum6 = trend(d, d.hum, tMin, 360);
        in.dTemp3 = trend(d, d.temp, tMin, 180);
        in.dTemp6 = trend(d, d.temp, tMin, 360);
        double dewNow = dewPoint(in.extTemp, in.extHum);
        double spreadNow = ok(dewNow) && ok(in.extTemp)
                ? in.extTemp - dewNow : Double.NaN;
        long[] spans = {60, 180, 360};
        double[] dDew = new double[3];
        double[] dSpread = new double[3];
        for (int k = 0; k < spans.length; k++) {
            double tt = valueAt(d, d.temp, tMin - spans[k], 90);
            double hh = valueAt(d, d.hum, tMin - spans[k], 90);
            double dewThen = dewPoint(tt, hh);
            dDew[k] = ok(dewNow) && ok(dewThen)
                    ? dewNow - dewThen : Double.NaN;
            dSpread[k] = ok(spreadNow) && ok(dewThen) && ok(tt)
                    ? spreadNow - (tt - dewThen) : Double.NaN;
        }
        in.dDew1 = dDew[0];
        in.dDew3 = dDew[1];
        in.dDew6 = dDew[2];
        in.dSpread3 = dSpread[1];
        in.dSpread6 = dSpread[2];
        int count = 0;
        int qFrom = idxAtOrBefore(d, tMin - 1440) + 1;
        int qTo = idxAtOrBefore(d, tMin);
        for (int i = Math.max(0, qFrom); i <= qTo; i++) {
            if (ok(d.temp[i]) && ok(d.hum[i])) count++;
        }
        double age = 180;
        int i = idxAtOrBefore(d, tMin);
        if (i >= 0) age = tMin - d.tMin[i];
        in.quality = clamp(count / 20.0, 0, 1)
                * clamp(1 - Math.max(0, age - 60) / 240.0, 0.3, 1);
        return in;
    }

    /** Resultado proxy usando SOLO (t, t+12 h]. */
    public static Outcome outcomeAt(SeriesData d, long tMin) {
        Outcome oc = new Outcome();
        int wet = 0, fogHours = 0;
        double humSum = 0;
        double pMin = Double.NaN, pMax = Double.NaN, pLast = Double.NaN;
        int from = idxAtOrBefore(d, tMin) + 1;
        for (int i = Math.max(0, from); i < d.n; i++) {
            long t = d.tMin[i];
            if (t > tMin + 720) break;
            if (ok(d.temp[i]) && ok(d.hum[i])) {
                if (oc.firstSampleMin < 0) {
                    oc.firstSampleMin = t;
                } else {
                    oc.maxGapMin = Math.max(oc.maxGapMin,
                            t - oc.lastSampleMin);
                }
                oc.lastSampleMin = t;
                oc.samples++;
                humSum += d.hum[i];
                double dew = dewPoint(d.temp[i], d.hum[i]);
                double spread = d.temp[i] - dew;
                if (d.hum[i] >= 90 || spread <= 1.5) wet++;
                if (spread <= 1.0 && d.temp[i] <= 4) fogHours++;
            }
            double pv = ok(d.sea[i]) ? d.sea[i] : d.home[i];
            if (ok(pv)) {
                pLast = pv;
                if (Double.isNaN(pMin) || pv < pMin) pMin = pv;
                if (Double.isNaN(pMax) || pv > pMax) pMax = pv;
            }
        }
        if (oc.samples > 0) {
            oc.wetFraction = (double) wet / oc.samples;
            oc.humMean = humSum / oc.samples;
        }
        oc.fogProxy = fogHours >= 2;
        double tempMin = Double.NaN, dewMax = Double.NaN;
        for (int i = Math.max(0, from); i < d.n; i++) {
            if (d.tMin[i] > tMin + 720) break;
            if (ok(d.temp[i]) && (Double.isNaN(tempMin)
                    || d.temp[i] < tempMin)) tempMin = d.temp[i];
            double dw = dewPoint(d.temp[i], d.hum[i]);
            if (ok(dw) && (Double.isNaN(dewMax) || dw > dewMax)) {
                dewMax = dw;
            }
        }
        double p0 = valueAt(d, d.sea, tMin, 180);
        if (!ok(p0)) p0 = valueAt(d, d.home, tMin, 180);
        if (ok(p0) && ok(pLast)) oc.pressureDelta = pLast - p0;
        if (ok(pMin) && ok(pMax)) oc.pressureSwing = pMax - pMin;
        // Etiquetas proxy v4.8 (ver Outcome): niebla tranquila
        // no es lluvia aunque la HR sature.
        double dew0 = dewPoint(valueAt(d, d.temp, tMin, 120),
                valueAt(d, d.hum, tMin, 120));
        double dewRise = ok(dew0) && ok(dewMax)
                ? dewMax - dew0 : Double.NaN;
        boolean fogOnly = fogHours >= 2
                && (!ok(oc.pressureDelta) || oc.pressureDelta > -2)
                && (!ok(dewRise) || dewRise < 1.0)
                && ok(tempMin) && tempMin <= 6;
        // Umbral 0,40 (no 0,25): la tasa del proxy queda así
        // parecida a la de lluvia de verdad y la adaptación de
        // la cabeza no se descalibra sola hacia arriba.
        oc.rainProxy = oc.wetFraction >= 0.40 && !fogOnly;
        oc.worsenProxy = oc.rainProxy
                || (ok(oc.pressureDelta) && oc.pressureDelta <= -4);
        oc.improveProxy = !oc.rainProxy
                && ok(oc.pressureDelta) && oc.pressureDelta >= 3;
        oc.frostProxy = ok(tempMin) && tempMin <= 0;
        oc.labelsReady = oc.samples > 0;
        return oc;
    }

}
