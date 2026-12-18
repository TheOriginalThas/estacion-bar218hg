package es.bar218hg.estacion;

/**
 * Previsión estable (v4.8): la categoría mostrada no salta con
 * cada refresco en vivo ni la confianza pega brincos a los
 * 5-15 min. Histéresis con caché mínimo entre cambios de
 * categoría; un cambio grande sostenido sí pasa antes. Si ha
 * pasado más de una hora desde la última evaluación (reabrir la
 * app, conectar al día siguiente) se acepta lo nuevo sin
 * esperar: eso no es ruido, es otra situación.
 *
 * Estado mínimo persistible (encode/decode), sin log de casos.
 */
public class ForecastStabilizer {

    static final long GAP_ACCEPT_MS = 60L * 60000L;
    static final long MIN_HOLD_MS = 45L * 60000L;
    static final long SUSTAIN_MS = 20L * 60000L;
    static final long SUSTAIN_BIG_MS = 10L * 60000L;

    private int shownRegime = ForecastModel.UNKNOWN;
    private String shownPhrase = "";
    private String shownSub = "";
    private int shownIcon = ForecastModel.ICON_UNKNOWN;
    private int shownConfidence = 35;
    private long lastChangeMs = 0;
    private long lastUpdateMs = 0;
    // v4.15: cuando se calculo lo mostrado y sus motivos, para
    // que la ultima valida persista entera entre aperturas.
    private long shownAtMs = 0;
    private final java.util.List<String> shownReasons =
            new java.util.ArrayList<String>();
    private int candidateRegime = ForecastModel.UNKNOWN;
    private long candidateSinceMs = 0;
    private int candidateCount = 0;

    static int clampConfidence(int conf) {
        return Math.max(0, Math.min(100, conf));
    }

    static String capPhrase(String text, int max) {
        if (text == null) return "";
        String t = text.replace(';', ',').replace('\n', ' ')
                .replace('\r', ' ');
        return t.length() > max ? t.substring(0, max) : t;
    }

    private void copyReasons(ForecastModel.Output raw) {
        shownReasons.clear();
        if (raw == null) return;
        for (String r : raw.reasons) {
            if (shownReasons.size() >= 3) break;
            String c = capPhrase(r, 100);
            if (c.length() > 0) shownReasons.add(c);
        }
    }

    private void accept(ForecastModel.Output raw, long nowMs) {
        shownRegime = raw.regime;
        shownPhrase = capPhrase(raw.phrase, 80);
        shownSub = capPhrase(raw.subphrase, 120);
        shownIcon = raw.icon;
        shownConfidence = clampConfidence(raw.confidence);
        lastChangeMs = nowMs;
        shownAtMs = nowMs;
        copyReasons(raw);
        candidateRegime = ForecastModel.UNKNOWN;
        candidateCount = 0;
    }

    private boolean hasShown() {
        return shownRegime != ForecastModel.UNKNOWN
                && shownPhrase.length() > 0
                && (shownAtMs > 0 || lastUpdateMs > 0);
    }

    private long shownAgeMin(long nowMs) {
        long at = shownAtMs > 0 ? shownAtMs : lastUpdateMs;
        if (at <= 0) return -1;
        return Math.max(0, (nowMs - at) / 60000L);
    }

    private ForecastModel.Output heldOutput(long nowMs) {
        ForecastModel.Output held = new ForecastModel.Output();
        held.regime = shownRegime;
        held.phrase = shownPhrase;
        held.subphrase = shownSub;
        held.icon = shownIcon;
        held.confidence = shownConfidence;
        held.confidenceLabel = label(shownConfidence);
        held.source = ForecastModel.SOURCE_APP;
        held.held = true;
        held.heldAgeMin = shownAgeMin(nowMs);
        held.reasons.addAll(shownReasons);
        return held;
    }

    /** Confianza suavizada: EMA lenta y tope por tiempo pasado. */
    private int smoothConfidence(int rawConf, long nowMs) {
        double dtMin = Math.max(0, (nowMs - lastUpdateMs) / 60000.0);
        double alpha = 1 - Math.exp(-dtMin / 20.0);
        double target = shownConfidence
                + (rawConf - shownConfidence) * alpha;
        double cap = 1 + dtMin / 5.0; // 5 min -> ±2, 15 -> ±4
        target = Math.max(shownConfidence - cap,
                Math.min(shownConfidence + cap, target));
        return (int) Math.round(target);
    }

    // v4.15: ante UNKNOWN o la de la estacion se mantiene la
    // ultima prevision valida de la app, sin caducidad: ni al
    // reabrir horas despues ni durante conexion/descarga se
    // pinta «datos insuficientes» si habia una valida. Los
    // motivos son los de la valida guardada, nunca los de la
    // salida insuficiente (eso tambien era parpadeo). Solo se
    // muestra la de la estacion si nunca hubo prevision propia.
    private ForecastModel.Output holdOrRaw(
            ForecastModel.Output raw, long nowMs) {
        candidateRegime = ForecastModel.UNKNOWN;
        candidateCount = 0;
        if (hasShown()) return heldOutput(nowMs);
        return raw;
    }

    public ForecastModel.Output update(ForecastModel.Output raw,
                                       long nowMs) {
        if (raw == null || raw.regime == ForecastModel.UNKNOWN
                || raw.source != ForecastModel.SOURCE_APP) {
            return holdOrRaw(raw, nowMs);
        }
        if (shownRegime == ForecastModel.UNKNOWN
                || lastUpdateMs == 0
                || nowMs < lastUpdateMs
                || nowMs - lastUpdateMs > GAP_ACCEPT_MS) {
            accept(raw, nowMs);
            lastUpdateMs = nowMs;
            return raw;
        }
        if (raw.regime == shownRegime) {
            shownPhrase = capPhrase(raw.phrase, 80);
            shownSub = capPhrase(raw.subphrase, 120);
            shownIcon = raw.icon;
            shownConfidence = smoothConfidence(
                    clampConfidence(raw.confidence), nowMs);
            shownAtMs = nowMs;
            copyReasons(raw);
            candidateRegime = ForecastModel.UNKNOWN;
            candidateCount = 0;
            lastUpdateMs = nowMs;
            raw.confidence = shownConfidence;
            raw.confidenceLabel = label(shownConfidence);
            return raw;
        }
        // Categoría distinta: candidata hasta que se sostenga.
        if (candidateRegime != raw.regime) {
            candidateRegime = raw.regime;
            candidateSinceMs = nowMs;
            candidateCount = 1;
        } else {
            candidateCount++;
        }
        boolean big = (Double.isFinite(raw.probBest)
                && raw.probBest >= 0.80)
                || (Double.isFinite(raw.scoreMargin)
                        && raw.scoreMargin >= 3.0);
        long sustainedFor = nowMs - candidateSinceMs;
        boolean sustained = candidateCount >= 2
                && sustainedFor >= (big ? SUSTAIN_BIG_MS : SUSTAIN_MS);
        boolean holdExpired = nowMs - lastChangeMs >= MIN_HOLD_MS;
        lastUpdateMs = nowMs;
        if (sustained && (holdExpired || big)) {
            accept(raw, nowMs);
            return raw;
        }
        // Se mantiene lo mostrado; los motivos sí son los de
        // ahora (cifras actuales), la confianza no salta.
        ForecastModel.Output held = new ForecastModel.Output();
        held.regime = shownRegime;
        held.phrase = shownPhrase;
        held.subphrase = shownSub;
        held.icon = shownIcon;
        held.confidence = shownConfidence;
        held.confidenceLabel = label(shownConfidence);
        held.dew = raw.dew;
        held.spread = raw.spread;
        held.source = raw.source;
        held.held = true;
        held.heldAgeMin = shownAgeMin(nowMs);
        held.pRain = raw.pRain;
        held.pWorsen = raw.pWorsen;
        held.pImprove = raw.pImprove;
        held.pFrost = raw.pFrost;
        held.wetSignal = raw.wetSignal;
        held.reasons.addAll(raw.reasons);
        return held;
    }

    /**
     * v4.9: recálculo forzado tras descargar el histórico. Lo
     * nuevo no es ruido en vivo: son horas reales que faltaban
     * (y aprendizaje nuevo), así que categoría y confianza se
     * aceptan tal cual, sin esperar la histéresis. El suavizado
     * del dato en vivo (LiveSmoother) no se toca. La previsión
     * de la estación se sigue mostrando tal cual sin pisar la
     * de la app.
     */
    public ForecastModel.Output forceUpdate(
            ForecastModel.Output raw, long nowMs) {
        if (raw == null || raw.regime == ForecastModel.UNKNOWN
                || raw.source != ForecastModel.SOURCE_APP) {
            return holdOrRaw(raw, nowMs);
        }
        accept(raw, nowMs);
        lastUpdateMs = nowMs;
        raw.confidence = shownConfidence;
        raw.confidenceLabel = label(shownConfidence);
        return raw;
    }

    static String label(int conf) {
        return conf >= 72 ? "alta" : (conf >= 55 ? "media" : "baja");
    }

    public String encode() {
        if (!hasShown()) return "";
        StringBuilder b = new StringBuilder();
        b.append(shownRegime).append(';')
                .append(clampConfidence(shownConfidence)).append(';')
                .append(lastChangeMs).append(';')
                .append(lastUpdateMs).append(';')
                .append(shownIcon).append(';')
                .append(capPhrase(shownPhrase, 80)).append(';')
                .append(capPhrase(shownSub, 120)).append(';')
                .append(shownAtMs > 0 ? shownAtMs : lastUpdateMs);
        for (int i = 0; i < 3; i++) {
            b.append(';').append(i < shownReasons.size()
                    ? capPhrase(shownReasons.get(i), 100) : "");
        }
        return b.toString();
    }

    public static ForecastStabilizer decode(String s) {
        ForecastStabilizer f = new ForecastStabilizer();
        // Estado persistido acotado y validado entero; uno
        // corrupto se descarta, no se muestra. Se lee tambien
        // el formato anterior de 7 campos (sin motivos): la
        // edad sale de la ultima actualizacion guardada.
        if (s == null || s.length() == 0 || s.length() > 1024) {
            return f;
        }
        try {
            String[] p = s.split(";", -1);
            if (p.length != 7 && p.length != 11) return f;
            f.shownRegime = Integer.parseInt(p[0]);
            f.shownConfidence = Integer.parseInt(p[1]);
            f.lastChangeMs = Long.parseLong(p[2]);
            f.lastUpdateMs = Long.parseLong(p[3]);
            f.shownIcon = Integer.parseInt(p[4]);
            f.shownPhrase = p[5];
            f.shownSub = p[6];
            f.shownAtMs = p.length == 11
                    ? Long.parseLong(p[7]) : f.lastUpdateMs;
            if (p.length == 11) {
                for (int i = 8; i < 11; i++) {
                    if (p[i].length() > 100) {
                        return new ForecastStabilizer();
                    }
                    if (p[i].length() > 0) f.shownReasons.add(p[i]);
                }
            }
            long now = System.currentTimeMillis();
            if (f.shownRegime <= 0
                    || f.shownRegime >= ForecastModel.REGIMES
                    || f.shownConfidence < 0
                    || f.shownConfidence > 100
                    || f.shownIcon < ForecastModel.ICON_UNKNOWN
                    || f.shownIcon > ForecastModel.ICON_FOG
                    || f.shownPhrase.length() == 0
                    || f.lastChangeMs < 0 || f.lastUpdateMs < 0
                    || f.shownAtMs < 0
                    || f.lastChangeMs > now + 86400000L
                    || f.lastUpdateMs > now + 86400000L
                    || f.shownAtMs > now + 86400000L
                    || f.lastChangeMs > f.lastUpdateMs + 86400000L
                    || f.shownPhrase.length() > 80
                    || f.shownSub.length() > 120) {
                return new ForecastStabilizer();
            }
        } catch (Exception e) {
            return new ForecastStabilizer();
        }
        return f;
    }

    /**
     * Suavizado EMA del dato en vivo (v4.8), por estacion y solo
     * con dato fresco de verdad (B1): antes el estado era global
     * (mezclaba estaciones al cambiar) y un valor caducado se
     * reinyectaba como si fuera actual cuando el campo dejaba de
     * llegar. Cada campo solo se suaviza/reinyecta si su fuente
     * es reciente; si no, manda el valor de archivo con su edad
     * y la ranura se limpia.
     */
    public static class LiveSmoother {
        private String station = null;
        private double temp = Double.NaN, hum = Double.NaN;
        private double sea = Double.NaN, home = Double.NaN;
        private long atMs = 0;

        public void reset() {
            station = null;
            temp = hum = sea = home = Double.NaN;
            atMs = 0;
        }

        public void apply(ForecastModel.Input in, long nowMs,
                          String stationKey, boolean extFresh,
                          boolean pressureFresh) {
            if (in == null) return;
            if (stationKey == null
                    ? station != null
                    : !stationKey.equals(station)) {
                reset();
                station = stationKey;
            }
            if (!extFresh && !pressureFresh) {
                temp = hum = sea = home = Double.NaN;
                atMs = 0;
                return;
            }
            double alpha;
            if (atMs == 0 || nowMs < atMs
                    || nowMs - atMs > 30L * 60000L) {
                alpha = 1;
                temp = hum = sea = home = Double.NaN;
            } else {
                double dtMin = (nowMs - atMs) / 60000.0;
                alpha = 1 - Math.exp(-dtMin / 10.0);
            }
            atMs = nowMs;
            if (extFresh) {
                temp = ema(temp, in.extTemp, alpha);
                hum = ema(hum, in.extHum, alpha);
                if (Double.isFinite(temp)) in.extTemp = temp;
                if (Double.isFinite(hum)) in.extHum = hum;
            } else {
                temp = hum = Double.NaN;
            }
            if (pressureFresh) {
                sea = ema(sea, in.seaPressure, alpha);
                home = ema(home, in.homePressure, alpha);
                if (Double.isFinite(sea)) in.seaPressure = sea;
                if (Double.isFinite(home)) in.homePressure = home;
            } else {
                sea = home = Double.NaN;
            }
        }

        private static double ema(double prev, double value,
                                  double alpha) {
            if (!Double.isFinite(value)) return Double.NaN;
            if (!Double.isFinite(prev)) return value;
            return prev + (value - prev) * alpha;
        }
    }
}
