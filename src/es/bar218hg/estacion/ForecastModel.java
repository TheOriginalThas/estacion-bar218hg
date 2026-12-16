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
 * presión a nivel del mar (3/6/12/24 h y aceleración), humedad,
 * punto de rocío (Magnus), distancia temperatura-rocío y sus
 * tendencias, con hora/estación para niebla y helada. No mide
 * lluvia ni viento: es una estimación local, no AEMET.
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
        public double dp3 = Double.NaN, dp6 = Double.NaN;
        public double dp12 = Double.NaN, dp24 = Double.NaN;
        public double extTemp = Double.NaN, extHum = Double.NaN;
        public double dHum6 = Double.NaN, dDew6 = Double.NaN;
        public double dTemp6 = Double.NaN;
        /** 0..1: cantidad/recencia de datos usados. */
        public double quality = 0;
        /** Edad (min) del dato Exterior/presion usado; -1 sin dato. */
        public long extAgeMin = -1;
        public long pressureAgeMin = -1;
    }

    public static class Output {
        public int regime = UNKNOWN;
        public int icon = ICON_UNKNOWN;
        public String phrase = "Datos insuficientes";
        public String subphrase = "Sin previsión fiable";
        public int confidence = 35;
        public String confidenceLabel = "baja";
        public final List<String> reasons = new ArrayList<String>();
        public double dew = Double.NaN, spread = Double.NaN;
    }

    /** Punto de rocío Magnus (°C). NaN si faltan datos. */
    public static double dewPoint(double tempC, double humPct) {
        if (Double.isNaN(tempC) || Double.isNaN(humPct)
                || humPct <= 0 || humPct > 100) return Double.NaN;
        double a = 17.27, b = 237.7;
        double alpha = (a * tempC) / (b + tempC)
                + Math.log(humPct / 100.0);
        return (b * alpha) / (a - alpha);
    }

    private static boolean ok(double v) { return !Double.isNaN(v); }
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

    public static Output predict(Input in, Learning learning) {
        Output o = new Output();
        o.dew = dewPoint(in.extTemp, in.extHum);
        o.spread = ok(o.dew) && ok(in.extTemp)
                ? in.extTemp - o.dew : Double.NaN;

        boolean hasPressure = ok(in.seaPressure) || ok(in.homePressure);
        boolean hasExt = ok(in.extTemp) && ok(in.extHum);
        if (!hasPressure || !hasExt) {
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
            o.reasons.add("Datos de hace mas de 2 h: no son actuales");
            o.reasons.add("No se inventa una previsión");
            return o;
        }
        if (!ok(in.dp6) && !ok(in.dp3)) {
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

        if (learning != null) {
            for (int r = 1; r < REGIMES; r++) {
                score[r] += learning.bias[r];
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

        double conf = 52 + margin * 9 + score[best] * 2.5
                + (clamp(in.quality, 0, 1) - 0.6) * 18;
        if (learning != null) conf += learning.calibration[best];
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
        if (ok(in.dp6)) {
            third.append(fmtSigned1(in.dp6)).append(" hPa en 6 h");
        }
        // Solo si es un cambio claro y en formato corto: la
        // línea debe caber en la tarjeta sin cortarse.
        if (ok(in.dHum6) && Math.abs(in.dHum6) >= 8) {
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
    }

    public static class Learning {
        public static final double MAX_BIAS = 0.35;
        public static final double MIN_SAMPLES = 8;
        public final double[] bias = new double[REGIMES];
        public final double[] calibration = new double[REGIMES];
        public final double[] effectiveN = new double[REGIMES];
        public final List<Record> records = new ArrayList<Record>();
        /** Última hora ya entrenada retrospectivamente (epoch min). */
        public long processedThroughMin = 0;



        static boolean success(int regime, Outcome oc) {
            switch (regime) {
                case WORSEN_RAIN:
                case RAIN:
                case SNOW:
                    return oc.wetFraction >= 0.25;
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
            effectiveN[r.regime] = effectiveN[r.regime] * 0.995 + 1;
            double gate = clamp(effectiveN[r.regime] / 24.0, 0, 1);
            if (effectiveN[r.regime] >= MIN_SAMPLES) {
                double step = (hit ? 0.015 : -0.02) * gate;
                bias[r.regime] = clamp(bias[r.regime] + step,
                        -MAX_BIAS, MAX_BIAS);
                double err = ((hit ? 100 : 0) - r.confidence) / 100.0;
                calibration[r.regime] = clamp(
                        calibration[r.regime] + err * 1.0 * gate,
                        -18, 12);
            }
            return true;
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
            sb.append("v4;").append(processedThroughMin);
            for (int i = 0; i < REGIMES; i++) {
                sb.append(';').append(q4(bias[i])).append(',')
                        .append(q4(calibration[i])).append(',')
                        .append(q4(effectiveN[i]));
            }
            return sb.toString();
        }

        private static String q4(double v) {
            return Double.isNaN(v) ? "x"
                    : String.valueOf(Math.round(v * 10000));
        }
        private static double unq(String s, boolean v4) {
            return "x".equals(s) ? Double.NaN
                    : Long.parseLong(s) / (v4 ? 10000.0 : 10.0);
        }

        public static Learning decode(String s) {
            Learning l = new Learning();
            if (s == null || !(s.startsWith("v1")
                    || s.startsWith("v2")
                    || s.startsWith("v3")
                    || s.startsWith("v4"))) return l;
            boolean v4 = s.startsWith("v4");
            try {
                String[] lines = s.split("\n");
                String[] head = lines[0].split(";");
                int off = 1;
                if ((s.startsWith("v2") || s.startsWith("v3")
                        || v4) && head.length > 1) {
                    l.processedThroughMin = Long.parseLong(head[1]);
                    off = 2;
                }
                for (int i = 0; i < REGIMES && i + off < head.length; i++) {
                    String[] p = head[i + off].split(",");
                    l.bias[i] = clamp(unq(p[0], v4), -MAX_BIAS, MAX_BIAS);
                    l.calibration[i] = clamp(unq(p[1], v4), -18, 12);
                    l.effectiveN[i] = Math.max(0, unq(p[2], v4));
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
        if (d == null || d.n == 0) return 0;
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
            start = Math.max(d.tMin[0] + 1440, last - 30L * 1440);
        }
        start = ((start + 59) / 60) * 60;
        int trained = 0, processed = 0;
        // v3.21 anti-fuga intra-lote: todas las previsiones del
        // lote usan el aprendizaje tal como estaba al empezar;
        // evaluar el caso de las 10:00 (resultado hasta 22:00) no
        // puede influir en la previsión reconstruida de las 11:00.
        Learning frozen = new Learning();
        System.arraycopy(bias, 0, frozen.bias, 0, REGIMES);
        System.arraycopy(calibration, 0, frozen.calibration, 0, REGIMES);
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
        int nowI = idxAtOrBeforeValue(d, v, t, 60);
        int thenI = idxNearest(d, v, t - spanMin, 45);
        if (nowI < 0 || thenI < 0) return Double.NaN;
        long realSpan = d.tMin[nowI] - d.tMin[thenI];
        if (Math.abs(realSpan - spanMin) > 60) return Double.NaN;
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
        in.nowMs = tMin * 60000L;
        ZonedDateTime z = Instant.ofEpochMilli(in.nowMs)
                .atZone(ZoneId.systemDefault());
        in.hourLocal = z.getHour();
        in.month = z.getMonthValue();
        in.seaPressure = valueAt(d, d.sea, tMin, 120);
        in.homePressure = valueAt(d, d.home, tMin, 120);
        in.extTemp = valueAt(d, d.temp, tMin, 120);
        in.extHum = valueAt(d, d.hum, tMin, 120);
        in.extAgeMin = Math.max(ageOf(d, d.temp, tMin),
                ageOf(d, d.hum, tMin));
        in.pressureAgeMin = ok(in.seaPressure)
                ? ageOf(d, d.sea, tMin) : ageOf(d, d.home, tMin);
        double[] p = ok(in.seaPressure) ? d.sea : d.home;
        in.dp3 = trend(d, p, tMin, 180);
        in.dp6 = trend(d, p, tMin, 360);
        in.dp12 = trend(d, p, tMin, 720);
        in.dp24 = trend(d, p, tMin, 1440);
        in.dHum6 = trend(d, d.hum, tMin, 360);
        in.dTemp6 = trend(d, d.temp, tMin, 360);
        double dewNow = dewPoint(in.extTemp, in.extHum);
        double t6 = valueAt(d, d.temp, tMin - 360, 90);
        double h6 = valueAt(d, d.hum, tMin - 360, 90);
        double dew6 = dewPoint(t6, h6);
        in.dDew6 = ok(dewNow) && ok(dew6) ? dewNow - dew6 : Double.NaN;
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
        double p0 = valueAt(d, d.sea, tMin, 180);
        if (!ok(p0)) p0 = valueAt(d, d.home, tMin, 180);
        if (ok(p0) && ok(pLast)) oc.pressureDelta = pLast - p0;
        if (ok(pMin) && ok(pMax)) oc.pressureSwing = pMax - pMin;
        return oc;
    }

}
