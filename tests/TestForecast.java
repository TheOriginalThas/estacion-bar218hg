import es.bar218hg.estacion.IceAlert;
import es.bar218hg.estacion.ForecastModel;
import es.bar218hg.estacion.ForecastStabilizer;
import es.bar218hg.estacion.StatusExpiry;
import java.util.TimeZone;

/** Tests v3.17: previsión 12 h presión+Exterior y aprendizaje. */
public class TestForecast {
    static int checks = 0;
    static void check(boolean c, String msg) {
        checks++;
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    static ForecastModel.Input base() {
        ForecastModel.Input in = new ForecastModel.Input();
        in.hourLocal = 10; in.month = 12; in.quality = 0.95;
        in.seaPressure = 1024.3; in.homePressure = 1010.0;
        in.dp3 = 0.8; in.dp6 = 1.6; in.dp12 = 2.5; in.dp24 = 3;
        in.extTemp = 3.9; in.extHum = 70;
        in.dHum6 = -4; in.dDew6 = -0.5; in.dTemp6 = 1;
        return in;
    }

    static ForecastModel.SeriesData series(int hours, double p0,
            double dpPerHour, double temp, double hum,
            double dHumPerHour) {
        ForecastModel.SeriesData d = new ForecastModel.SeriesData();
        long t0 = 1797289200L / 60; // 2026-12-15 aprox epoch min
        t0 = (t0 / 60) * 60;
        d.n = hours;
        d.tMin = new long[hours]; d.sea = new double[hours];
        d.home = new double[hours]; d.temp = new double[hours];
        d.hum = new double[hours];
        for (int i = 0; i < hours; i++) {
            d.tMin[i] = t0 + i * 60L;
            d.sea[i] = p0 + dpPerHour * i;
            d.home[i] = d.sea[i] - 14;
            d.temp[i] = temp;
            d.hum[i] = Math.max(5, Math.min(100, hum + dHumPerHour * i));
        }
        return d;
    }

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"));

        // Anticiclón del boceto aprobado
        ForecastModel.Output o = ForecastModel.predict(base(), null);
        check(o.regime == ForecastModel.STABLE_COLD,
                "1024 subiendo 3,9/70: estable frío");
        check(o.phrase.equals("Estable y frío")
                && o.subphrase.equals("Sin lluvia probable"),
                "frase boceto exacta");
        check(o.confidence >= 72 && o.confidenceLabel.equals("alta"),
                "confianza alta anticiclón: " + o.confidence);
        check(o.reasons.get(0).equals("Nivel del mar: 1024,3 hPa · subiendo"),
                "motivo presión corto, cabe en tarjeta");
        check(o.reasons.get(1).contains("rocío"),
                "motivo exterior con rocío");
        check(Math.abs(ForecastModel.dewPoint(3.9, 70) + 1.1) < 0.3,
                "rocío Magnus 3,9/70 ≈ -1,1");
        for (String r : o.reasons) {
            check(r.length() <= 46, "motivo cabe a 1080 px: " + r);
        }

        // Caída rápida + humedad subiendo + spread pequeño
        ForecastModel.Input wet = base();
        wet.seaPressure = 1006; wet.dp3 = -2.6; wet.dp6 = -4.2;
        wet.extTemp = 9.4; wet.extHum = 87; wet.dHum6 = 18;
        o = ForecastModel.predict(wet, null);
        check(o.regime == ForecastModel.WORSEN_RAIN
                || o.regime == ForecastModel.RAIN,
                "caída rápida húmeda: empeora/lluvia " + o.phrase);
        check(o.icon == ForecastModel.ICON_RAIN, "icono lluvia");

        // Nieve si frío y húmedo cayendo
        wet.extTemp = 0.5; wet.extHum = 92;
        o = ForecastModel.predict(wet, null);
        check(o.regime == ForecastModel.SNOW, "frío húmedo: nieve");

        // Presión baja subiendo rápido: mejora
        ForecastModel.Input imp = base();
        imp.seaPressure = 1002; imp.dp3 = 2.2; imp.dp6 = 4.5;
        imp.extTemp = 8; imp.extHum = 78; imp.dHum6 = -14;
        o = ForecastModel.predict(imp, null);
        check(o.regime == ForecastModel.IMPROVE,
                "baja subiendo rápido: mejora " + o.phrase);

        // Noche saturada presión estable: niebla/helada
        ForecastModel.Input fog = base();
        fog.hourLocal = 23; fog.seaPressure = 1018;
        fog.dp3 = 0; fog.dp6 = 0.2;
        fog.extTemp = 0.8; fog.extHum = 96; fog.dHum6 = 5;
        o = ForecastModel.predict(fog, null);
        check(o.regime == ForecastModel.FOG_FROST,
                "noche saturada: niebla/helada " + o.phrase);
        check(o.icon == ForecastModel.ICON_FOG, "icono niebla");

        // Datos insuficientes: prudente, confianza baja
        ForecastModel.Input none = new ForecastModel.Input();
        none.quality = 0;
        o = ForecastModel.predict(none, null);
        check(o.regime == ForecastModel.UNKNOWN
                && o.confidence <= 40,
                "sin datos: desconocido confianza baja");

        // Aprendizaje: pocos datos apenas mueve; repetidos sí, acotado
        ForecastModel.Learning l = new ForecastModel.Learning();
        ForecastModel.Outcome hit = new ForecastModel.Outcome();
        hit.samples = 12; hit.wetFraction = 0.0; hit.humMean = 60;
        hit.firstSampleMin = 0; hit.lastSampleMin = 660; hit.maxGapMin = 60;
        for (int i = 0; i < 3; i++) {
            ForecastModel.Record r = new ForecastModel.Record();
            r.regime = ForecastModel.STABLE_COLD; r.confidence = 82;
            l.evaluate(r, hit);
        }
        check(Math.abs(l.bias[ForecastModel.STABLE_COLD]) < 0.001,
                "pocos datos: sesgo no se mueve");
        for (int i = 0; i < 60; i++) {
            ForecastModel.Record r = new ForecastModel.Record();
            r.regime = ForecastModel.STABLE_COLD; r.confidence = 82;
            l.evaluate(r, hit);
        }
        check(l.bias[ForecastModel.STABLE_COLD] > 0.05
                && l.bias[ForecastModel.STABLE_COLD]
                        <= ForecastModel.Learning.MAX_BIAS,
                "aciertos repetidos: sesgo sube acotado "
                        + l.bias[ForecastModel.STABLE_COLD]);
        ForecastModel.Outcome miss = new ForecastModel.Outcome();
        miss.samples = 12; miss.wetFraction = 0.8; miss.humMean = 95;
        miss.firstSampleMin = 0; miss.lastSampleMin = 660; miss.maxGapMin = 60;
        double calBefore = l.calibration[ForecastModel.STABLE_COLD];
        for (int i = 0; i < 80; i++) {
            ForecastModel.Record r = new ForecastModel.Record();
            r.regime = ForecastModel.STABLE_COLD; r.confidence = 82;
            l.evaluate(r, miss);
        }
        check(l.bias[ForecastModel.STABLE_COLD]
                        >= -ForecastModel.Learning.MAX_BIAS
                && l.bias[ForecastModel.STABLE_COLD] < 0,
                "fallos repetidos: sesgo baja acotado");
        check(l.calibration[ForecastModel.STABLE_COLD] < calBefore
                && l.calibration[ForecastModel.STABLE_COLD] >= -18,
                "calibración baja si 82% acierta menos");

        // Retrospectivo + anti-fuga
        ForecastModel.SeriesData d = series(24 * 20, 1020, 0.02, 4, 65, 0);
        long t = d.tMin[200];
        ForecastModel.Input before = ForecastModel.inputAt(d, t);
        double seaBefore = before.seaPressure;
        double dp6Before = before.dp6;
        // Cambiar el futuro drásticamente no cambia rasgos en t
        for (int i = 201; i < d.n; i++) {
            d.sea[i] = 980; d.home[i] = 908; d.hum[i] = 100;
        }
        ForecastModel.Input after = ForecastModel.inputAt(d, t);
        check(after.seaPressure == seaBefore && after.dp6 == dp6Before,
                "anti-fuga: rasgos en t no usan >t");
        ForecastModel.Outcome oc = ForecastModel.outcomeAt(d, t);
        check(oc.samples == 12 && oc.wetFraction > 0.9,
                "evaluación usa (t,t+12]: 12 muestras húmedas");
        ForecastModel.Outcome ocBefore = ForecastModel.outcomeAt(d, t - 720);
        check(ocBefore.wetFraction < 0.1,
                "ventana anterior no se contamina del futuro lejano");

        // Entrenamiento retrospectivo: marca de agua, sin repetir
        ForecastModel.SeriesData d2 = series(24 * 20, 1020, 0.02, 4, 65, 0);
        ForecastModel.Learning l2 = new ForecastModel.Learning();
        int trained = l2.trainRetrospective(d2, 1500, d2.tMin[d2.n-1] + 720);
        check(trained > 300, "retrospectivo entrena archivo: " + trained);
        long wm = l2.processedThroughMin;
        check(wm == d2.tMin[d2.n - 1] - 720,
                "marca de agua hasta última hora evaluable");
        int again = l2.trainRetrospective(d2, 1500, d2.tMin[d2.n-1] + 720);
        check(again == 0 && l2.processedThroughMin == wm,
                "segunda pasada no repite horas");
        check(l2.records.isEmpty(), "sin log de casos guardado");
        String enc = l2.encode();
        check(enc.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        < 2048,
                "estado aprendizaje <2 KB: " + enc.length() + " chars");
        ForecastModel.Learning l3 = ForecastModel.Learning.decode(enc);
        // B1: la serie sintetica termina en el futuro; una marca
        // futura se reinicia al leer (en uso real nunca pasa de
        // ahora-12 h), pero los agregados acotados se conservan.
        check(l3.processedThroughMin == 0
                && Math.abs(l3.bias[ForecastModel.STABLE_COLD]
                        - l2.bias[ForecastModel.STABLE_COLD]) < 0.06,
                "persistencia agregados, marca futura reiniciada");
        long validWm = System.currentTimeMillis() / 60000L - 720;
        l2.processedThroughMin = validWm;
        check(ForecastModel.Learning.decode(l2.encode())
                        .processedThroughMin == validWm,
                "persistencia marca de agua valida intacta");
        l2.processedThroughMin = wm;

        // Una conexión nueva aporta ~24 casos
        ForecastModel.SeriesData d3 = series(24 * 21, 1020, 0.02, 4, 65, 0);
        // mismo t0 que d2: series() usa mismo origen
        int more = l2.trainRetrospective(d3, 1500, d3.tMin[d3.n-1] + 720);
        check(more >= 20 && more <= 28,
                "día nuevo aporta ~24 casos: " + more);
        check(l2.encode().length() < 2048,
                "estado sigue <2 KB tras más casos");

        // Alerta de hielo v3.27
        check(IceAlert.active(false, 1.2, -0.6),
                "hielo: 1,2 °C rocío -0,6 enciende");
        check(IceAlert.active(false, 3.0, 1.0),
                "hielo: límite 3,0/1,0 enciende");
        check(!IceAlert.active(false, 3.1, 0.0),
                "hielo: 3,1 no enciende de cero");
        check(IceAlert.active(true, 3.4, 0.0),
                "hielo: histéresis mantiene a 3,4");
        check(!IceAlert.active(true, 3.6, 0.0),
                "hielo: apaga sobre 3,5");
        check(IceAlert.active(false, 0.0, 5.0),
                "hielo: 0 °C enciende aunque rocío alto");
        check(IceAlert.active(false, -2.0, Double.NaN),
                "hielo: bajo cero sin rocío enciende");
        check(!IceAlert.active(false, 2.0, 1.5),
                "hielo: 2 °C rocío 1,5 no enciende");
        check(!IceAlert.active(true, Double.NaN, Double.NaN),
                "hielo: sin dato reciente no se muestra");
        check(IceAlert.reason(1.2, -0.6)
                        .equals("Exterior 1,2 °C · rocío -0,6 °C"
                                + " · escarcha"),
                "hielo: motivo escarcha");
        check(IceAlert.reason(-1.0, Double.NaN)
                        .equals("Exterior -1,0 °C · helada"),
                "hielo: motivo helada sin rocío");


        // ===== v4.6 sin inventar / caducidad / aprendizaje =====
        {
            ForecastModel.Input noTrend = base();
            noTrend.dp3 = Double.NaN; noTrend.dp6 = Double.NaN;
            ForecastModel.Output o2 =
                    ForecastModel.predict(noTrend, null);
            check(o2.regime == ForecastModel.UNKNOWN
                    && !o2.phrase.contains("Estable"),
                    "v4.6 sin tendencia no dice estable");
            ForecastModel.Input stale = base();
            stale.extAgeMin = 300;
            check(ForecastModel.predict(stale, null).regime
                    == ForecastModel.UNKNOWN,
                    "v4.6 en vivo caducado no es actual");
            ForecastModel.Input dryCold = base();
            dryCold.seaPressure = 1006; dryCold.dp6 = -4;
            dryCold.dp3 = -2; dryCold.extTemp = 0.5;
            dryCold.extHum = 40;
            check(ForecastModel.predict(dryCold, null).regime
                    != ForecastModel.SNOW,
                    "v4.6 nieve exige humedad");
            ForecastModel.Learning lp = new ForecastModel.Learning();
            lp.bias[ForecastModel.STABLE_COLD] = 0.015;
            ForecastModel.Learning lp2 =
                    ForecastModel.Learning.decode(lp.encode());
            check(Math.abs(lp2.bias[ForecastModel.STABLE_COLD]
                    - 0.015) < 0.001,
                    "v4.6 sesgo no se cuantiza a 0,1 al persistir");
            check(IceAlert.reason(true, 3.4, 0.0)
                    .contains("histéresis"),
                    "v4.6 hielo histéresis con motivo veraz");
            // Archivo grande: inputAt sigue siendo rapido/correcto
            ForecastModel.SeriesData big = series(24 * 365 * 3,
                    1015, 0.001, 8, 70, 0);
            long bt = big.tMin[big.n - 1];
            ForecastModel.Input bi = ForecastModel.inputAt(big, bt);
            check(!Double.isNaN(bi.seaPressure)
                    && bi.pressureAgeMin == 0,
                    "v4.6 prevision con archivo grande (3 anos)");
            // No entrenar con futuro
            ForecastModel.Learning lf = new ForecastModel.Learning();
            int trainedFuture = lf.trainRetrospective(big, 1500,
                    big.tMin[100]);
            check(lf.processedThroughMin <= big.tMin[100] - 720
                    || trainedFuture == 0,
                    "v4.6 no entrenar con futuro");
        }


        // ---- v4.7 L1/L2 ----
        {
            // L2: muestra futura t+30 no cambia la tendencia en t
            ForecastModel.SeriesData d47 = series(72, 1010, 0.1, 8, 60, 0);
            long t47 = d47.tMin[48];
            ForecastModel.Input before47 = ForecastModel.inputAt(d47, t47);
            // anadir futuro dentro de la serie: pisar t+60 con salto
            d47.sea[49] += 20; d47.home[49] += 20; d47.hum[49] = 99;
            ForecastModel.Input after47 = ForecastModel.inputAt(d47, t47);
            check(before47.dp6 == after47.dp6
                    && before47.dp3 == after47.dp3
                    && before47.seaPressure == after47.seaPressure,
                    "v4.7 L2 tendencia sin fuga de futuro (+60min)");
            // L1: hueco permanente antiguo no mata el aprendizaje
            ForecastModel.SeriesData g47 = series(24 * 40, 1015, 0.01,
                    8, 60, 0);
            // hueco de resultado al principio: NaN temp/hum dias 2-4
            for (int i = 48; i < 120; i++) {
                g47.temp[i] = Double.NaN; g47.hum[i] = Double.NaN;
            }
            ForecastModel.Learning lg = new ForecastModel.Learning();
            long now47 = g47.tMin[g47.n - 1];
            int trained47 = lg.trainRetrospective(g47, 1500, now47);
            check(lg.processedThroughMin > g47.tMin[48]
                    && trained47 > 0,
                    "v4.7 L1 hueco permanente saltado, aprendizaje sigue");
        }


        // ===== v4.8 medidas 1-5 =====
        {
            // 1) Sin tendencia pero con icono de consola: la de
            // la estación, diciéndolo; nunca «Datos insuficientes»
            ForecastModel.Input st = base();
            st.dp3 = Double.NaN; st.dp6 = Double.NaN;
            st.allowStationFallback = true;
            st.stationForecast = 2; // lluvia en la consola
            st.stationForecastAgeMin = 1;
            ForecastModel.Output so = ForecastModel.predict(st, null);
            check(so.source == ForecastModel.SOURCE_STATION
                    && so.regime == ForecastModel.RAIN
                    && so.icon == ForecastModel.ICON_RAIN
                    && so.subphrase.contains("estación")
                    && !so.phrase.contains("insuficientes"),
                    "v4.8 datos insuficientes -> icono consola lluvia");
            st.stationForecast = 3;
            so = ForecastModel.predict(st, null);
            check(so.phrase.equals("Soleado")
                    && so.icon == ForecastModel.ICON_SUN,
                    "v4.8 icono consola soleado");
            // Sin icono (5 = sin datos): equivalente por presión
            st.stationForecast = 5;
            st.pressureAgeMin = 1;
            st.seaPressure = 1002; st.dp3 = -2; st.dp6 = -4;
            st.extTemp = Double.NaN; st.extHum = Double.NaN;
            so = ForecastModel.predict(st, null);
            check(so.source == ForecastModel.SOURCE_STATION_EQUIV
                    && so.regime == ForecastModel.RAIN
                    && so.subphrase.contains("estación"),
                    "v4.8 sin icono -> equivalente por presión");
            // Icono caducado y presión caducada: no se inventa
            st.stationForecast = 3;
            st.stationForecastAgeMin = 300;
            st.pressureAgeMin = 300;
            check(ForecastModel.predict(st, null).regime
                    == ForecastModel.UNKNOWN,
                    "v4.8 estación caducada no se muestra como actual");
            // En entrenamiento (fallback apagado) sigue UNKNOWN:
            // no se aprende de la previsión ajena
            st.allowStationFallback = false;
            st.stationForecastAgeMin = 1;
            st.pressureAgeMin = 1;
            st.dp3 = Double.NaN; st.dp6 = Double.NaN;
            st.extTemp = 8; st.extHum = 70;
            check(ForecastModel.predict(st, null).regime
                    == ForecastModel.UNKNOWN,
                    "v4.8 sin fallback en retrospectivo");

            // 2) Mensaje verde: 30 min o reabrir, lo primero;
            // nuevo reinicia, repetir el mismo no alarga
            StatusExpiry se = new StatusExpiry();
            long t0 = 1000000L;
            se.show("Hora ajustada", t0, 1L);
            check(se.visible(t0 + 29 * 60000L, 1L)
                    && !se.visible(t0 + 30 * 60000L, 1L),
                    "v4.8 verde caduca a los 30 min");
            check(!se.visible(t0 + 5 * 60000L, 2L),
                    "v4.8 verde caduca al reabrir la app");
            se.show("Hora ajustada", t0 + 20 * 60000L, 1L);
            check(!se.visible(t0 + 31 * 60000L, 1L),
                    "v4.8 repetir el mismo verde no alarga");
            se.show("Otra cosa nueva", t0 + 20 * 60000L, 1L);
            check(se.visible(t0 + 49 * 60000L, 1L)
                    && !se.visible(t0 + 50 * 60000L, 1L),
                    "v4.8 verde nuevo reinicia el plazo");

            // 3) Lluvia frente a niebla por humedad/rocío
            ForecastModel.Input rainIn = base();
            rainIn.hourLocal = 15; rainIn.seaPressure = 1012;
            rainIn.dp3 = -1.2; rainIn.dp6 = -2.5;
            rainIn.extTemp = 11; rainIn.extHum = 88;
            rainIn.dHum1 = 3; rainIn.dHum3 = 8; rainIn.dHum6 = 16;
            rainIn.dDew3 = 1.2; rainIn.dDew6 = 2.2;
            rainIn.dSpread3 = -1;
            check(ForecastModel.wetSignal(rainIn,
                    11 - ForecastModel.dewPoint(11, 88))
                    == ForecastModel.WET_RAIN,
                    "v4.8 HR+rocío suben y presión baja: lluvia");
            ForecastModel.Input fogIn = base();
            fogIn.hourLocal = 5; fogIn.seaPressure = 1022;
            fogIn.dp3 = 0; fogIn.dp6 = 0.3;
            fogIn.extTemp = 4; fogIn.extHum = 97;
            fogIn.dHum3 = 6; fogIn.dHum6 = 12;
            fogIn.dDew3 = 0.1; fogIn.dDew6 = 0;
            fogIn.dTemp3 = -1.2; fogIn.dTemp6 = -2.5;
            fogIn.dSpread3 = -1.3;
            check(ForecastModel.wetSignal(fogIn,
                    4 - ForecastModel.dewPoint(4, 97))
                    == ForecastModel.WET_FOG,
                    "v4.8 saturación nocturna tranquila: niebla");
            ForecastModel.Output fo = ForecastModel.predict(fogIn, null);
            check(fo.regime == ForecastModel.FOG_FROST
                    && fo.wetSignal == ForecastModel.WET_FOG,
                    "v4.8 niebla de radiación no se dice lluvia: "
                            + fo.phrase);
            ForecastModel.Output ro = ForecastModel.predict(rainIn, null);
            check((ro.regime == ForecastModel.RAIN
                    || ro.regime == ForecastModel.WORSEN_RAIN)
                    && ro.wetSignal == ForecastModel.WET_RAIN,
                    "v4.8 entrada húmeda con frente: lluvia "
                            + ro.phrase);
            for (String r : ro.reasons) {
                check(r.length() <= 46,
                        "v4.8 motivo lluvia cabe: " + r);
            }
            for (String r : fo.reasons) {
                check(r.length() <= 46,
                        "v4.8 motivo niebla cabe: " + r);
            }
            // HR alta solo por enfriamiento vespertino, rocío
            // quieto y presión alta: no lluvia
            ForecastModel.Input cool = base();
            cool.hourLocal = 21; cool.seaPressure = 1024;
            cool.dp3 = 0.3; cool.dp6 = 0.6;
            cool.extTemp = 6; cool.extHum = 90;
            cool.dHum3 = 9; cool.dHum6 = 15;
            cool.dDew3 = -0.2; cool.dDew6 = -0.4;
            cool.dTemp6 = -3;
            check(ForecastModel.wetSignal(cool,
                    6 - ForecastModel.dewPoint(6, 90))
                    != ForecastModel.WET_RAIN,
                    "v4.8 HR sube al enfriar sin rocío: no lluvia");

            // 4) Pesos preajustados: probabilidades sanas y
            // adaptación local acotada sin fuga
            ForecastModel.Output dry = ForecastModel.predict(base(), null);
            check(dry.pRain > 0 && dry.pRain < 0.15,
                    "v4.8 modelo anticiclón pLluvia baja: " + dry.pRain);
            check(ro.pRain > 0.5,
                    "v4.8 modelo frente húmedo pLluvia alta: "
                            + ro.pRain);
            check(ForecastModel.features(base(), -1, 5).length == 26,
                    "v4.8 modelo 26 rasgos");
            // Etiquetas proxy: episodio de niebla tranquila no
            // es lluvia; episodio húmedo con presión cayendo sí
            ForecastModel.SeriesData fogSeries = series(72, 1022, 0.0,
                    3, 97, 0);
            ForecastModel.Outcome foc = ForecastModel.outcomeAt(
                    fogSeries, fogSeries.tMin[30]);
            check(foc.labelsReady && !foc.rainProxy && foc.fogProxy,
                    "v4.8 etiqueta: niebla tranquila no es lluvia");
            ForecastModel.SeriesData rainSeries = series(72, 1015,
                    -0.6, 10, 95, 0);
            ForecastModel.Outcome roc = ForecastModel.outcomeAt(
                    rainSeries, rainSeries.tMin[30]);
            check(roc.rainProxy && roc.worsenProxy,
                    "v4.8 etiqueta: húmedo cayendo es lluvia proxy");
            // Adaptación: aciertos/fallos repetidos mueven el
            // desplazamiento con límite duro, nunca los pesos
            ForecastModel.Learning lh = new ForecastModel.Learning();
            for (int i = 0; i < 200; i++) {
                ForecastModel.Record r = new ForecastModel.Record();
                r.regime = ForecastModel.RAIN; r.confidence = 70;
                r.hasProbs = true;
                r.probs[ForecastModel.HEAD_RAIN] = 0.9;
                ForecastModel.Outcome ocH = new ForecastModel.Outcome();
                ocH.samples = 12; ocH.wetFraction = 0;
                ocH.firstSampleMin = 0; ocH.lastSampleMin = 660;
                ocH.maxGapMin = 60; ocH.labelsReady = true;
                ocH.rainProxy = false;
                lh.evaluate(r, ocH);
            }
            check(lh.headOffset[ForecastModel.HEAD_RAIN] < -0.1
                    && lh.headOffset[ForecastModel.HEAD_RAIN]
                            >= -ForecastModel.Learning.MAX_HEAD_OFFSET,
                    "v4.8 adaptación cabeza lluvia baja acotada: "
                            + lh.headOffset[ForecastModel.HEAD_RAIN]);
            ForecastModel.Learning lh2 =
                    ForecastModel.Learning.decode(lh.encode());
            check(Math.abs(lh2.headOffset[ForecastModel.HEAD_RAIN]
                    - lh.headOffset[ForecastModel.HEAD_RAIN]) < 0.001
                    && lh.encode().length() < 2048,
                    "v4.8 persistencia v5 cabezas <2 KB");
            // Compatibilidad: estado v4 antiguo se sigue leyendo
            ForecastModel.Learning old = new ForecastModel.Learning();
            old.bias[1] = 0.1;
            String v4 = old.encode().replaceFirst("v5", "v4");
            // recortar las cabezas para simular el formato v4
            String[] parts = v4.split(";");
            StringBuilder v4only = new StringBuilder(parts[0]);
            for (int i = 1; i <= 11; i++) {
                v4only.append(';').append(parts[i]);
            }
            ForecastModel.Learning oldDec =
                    ForecastModel.Learning.decode(v4only.toString());
            check(Math.abs(oldDec.bias[1] - 0.1) < 0.001
                    && oldDec.headOffset[0] == 0,
                    "v4.8 estado v4 compatible");
            // Sin fuga en el lote: entrenar no cambia los rasgos
            // ni las probabilidades reconstruidas de horas pasadas
            ForecastModel.SeriesData ds = series(24 * 20, 1012, -0.05,
                    9, 80, 0.1);
            long tt = ds.tMin[200];
            ForecastModel.Input inBefore =
                    ForecastModel.inputAt(ds, tt);
            double pBefore = ForecastModel.predict(inBefore, null).pRain;
            for (int i = 201; i < ds.n; i++) {
                ds.sea[i] = 980; ds.hum[i] = 100; ds.temp[i] = 20;
            }
            double pAfter = ForecastModel.predict(
                    ForecastModel.inputAt(ds, tt), null).pRain;
            check(pBefore == pAfter,
                    "v4.8 probabilidades sin fuga de futuro");

            // 5) Estabilidad: ni categoría ni confianza saltan
            // a los 5/15 min; cambio grande sostenido sí pasa
            ForecastStabilizer stab = new ForecastStabilizer();
            long now = 1700000000000L;
            ForecastModel.Output a = ForecastModel.predict(base(), null);
            ForecastModel.Output shown = stab.update(a, now);
            check(shown.regime == a.regime, "v4.8 estable: primera pasa");
            int conf0 = shown.confidence;
            // A los 5 min entra un frente de golpe (una vez)
            ForecastModel.Input jump = base();
            jump.seaPressure = 1004; jump.dp3 = -3; jump.dp6 = -5;
            jump.extTemp = 10; jump.extHum = 92;
            jump.dHum3 = 10; jump.dDew3 = 1.5;
            ForecastModel.Output b = ForecastModel.predict(jump, null);
            shown = stab.update(b, now + 5 * 60000L);
            check(shown.regime == a.regime,
                    "v4.8 estable: no salta de categoría a 5 min");
            check(Math.abs(shown.confidence - conf0) <= 2,
                    "v4.8 estable: confianza no salta a 5 min");
            // Sostenido 10 min más y es grande: pasa
            shown = stab.update(ForecastModel.predict(jump, null),
                    now + 16 * 60000L);
            check(shown.regime == b.regime,
                    "v4.8 estable: cambio grande sostenido pasa");
            // Confianza misma categoría: salto bruto recortado
            ForecastStabilizer stab2 = new ForecastStabilizer();
            ForecastModel.Output c1 = ForecastModel.predict(base(), null);
            stab2.update(c1, now);
            ForecastModel.Output c2 = ForecastModel.predict(base(), null);
            c2.confidence = Math.min(99, c1.confidence + 30);
            ForecastModel.Output cShown =
                    stab2.update(c2, now + 15 * 60000L);
            check(cShown.confidence - c1.confidence <= 4,
                    "v4.8 estable: confianza recortada a 15 min: "
                            + c1.confidence + "->" + cShown.confidence);
            // Tras >1 h (reabrir / día siguiente) pasa lo nuevo
            ForecastStabilizer stab3 = ForecastStabilizer.decode(
                    stab2.encode());
            ForecastModel.Output dShown = stab3.update(
                    ForecastModel.predict(jump, null),
                    now + 15 * 60000L + 61 * 60000L);
            check(dShown.regime == b.regime,
                    "v4.8 estable: tras 1 h se acepta lo nuevo");
            // La de la estación no pisa la última de la app
            ForecastModel.Input stIn = base();
            stIn.allowStationFallback = true;
            stIn.stationForecast = 2; stIn.stationForecastAgeMin = 0;
            stIn.dp3 = Double.NaN; stIn.dp6 = Double.NaN;
            ForecastModel.Output stOut =
                    stab2.update(ForecastModel.predict(stIn, null),
                            now + 20 * 60000L);
            check(stOut.source == ForecastModel.SOURCE_APP,
                    "v4.10 estable: estacion no parpadea tras valida");

            // v4.9: tras bajar el histórico, recálculo forzado
            // sin freeze (categoría y confianza al momento, a
            // los 5 min), y después la estabilidad vuelve.
            ForecastStabilizer stab4 = new ForecastStabilizer();
            ForecastModel.Output f1 =
                    ForecastModel.predict(base(), null);
            stab4.update(f1, now);
            ForecastModel.Output fJump =
                    ForecastModel.predict(jump, null);
            ForecastModel.Output fHeld =
                    stab4.update(fJump, now + 5 * 60000L);
            check(fHeld.regime == f1.regime,
                    "v4.9 forzado: sin histórico no salta a 5 min");
            ForecastModel.Output fForced = stab4.forceUpdate(
                    ForecastModel.predict(jump, null),
                    now + 5 * 60000L);
            check(fForced.regime == fJump.regime
                    && fForced.confidence == fJump.confidence,
                    "v4.9 forzado: histórico recalcula al momento");
            // Y lo forzado queda como lo mostrado (persistible)
            ForecastStabilizer stab5 = ForecastStabilizer.decode(
                    stab4.encode());
            ForecastModel.Output back =
                    ForecastModel.predict(base(), null);
            ForecastModel.Output backShown =
                    stab5.update(back, now + 10 * 60000L);
            check(backShown.regime == fJump.regime,
                    "v4.9 forzado: después vuelve la estabilidad");
            // La de la estación no pisa tampoco al forzar
            ForecastModel.Output stForced = stab4.forceUpdate(
                    ForecastModel.predict(stIn, null),
                    now + 12 * 60000L);
            // v4.10: transitorio estacion/UNKNOWN no parpadea:
            // se mantiene la ultima valida reciente.
            check(stForced.source == ForecastModel.SOURCE_APP
                    && stForced.regime == fJump.regime
                    && stab4.encode().contains(
                            String.valueOf(fJump.regime)),
                    "v4.10 forzado: estacion transitoria no parpadea");
            ForecastModel.Output unk = new ForecastModel.Output();
            ForecastModel.Output unkShown = stab4.update(
                    unk, now + 13 * 60000L);
            check(unkShown.regime == fJump.regime,
                    "v4.10 UNKNOWN transitorio mantiene la valida");
            // Sin prevision previa si se muestra la estacion.
            ForecastStabilizer stabNew = new ForecastStabilizer();
            check(stabNew.update(ForecastModel.predict(stIn, null),
                    now).source == ForecastModel.SOURCE_STATION,
                    "v4.10 sin previa: estacion tal cual");
            // v4.15: flujo completo conexion->descarga->refrescos
            // y reapertura horas despues. Si hubo una valida,
            // ningun refresco pinta «datos insuficientes» ni
            // motivos de insuficiente, y la edad es la de la
            // valida guardada (170 min, el caso real).
            {
                ForecastStabilizer flow = new ForecastStabilizer();
                ForecastModel.Output valid =
                        ForecastModel.predict(base(), null);
                ForecastModel.Output painted = flow.update(valid, now);
                check(!painted.held && painted.regime == valid.regime,
                        "v4.15 flujo: valida inicial pintada");
                String savedFlow = flow.encode();
                // Reabrir 2 h 50 despues, sin conectar: dato viejo
                // -> UNKNOWN, icono estacion y equivalente.
                ForecastStabilizer reopened =
                        ForecastStabilizer.decode(savedFlow);
                long later = now + 170 * 60000L;
                ForecastModel.Input oldIn = base();
                oldIn.extAgeMin = 170; oldIn.pressureAgeMin = 170;
                ForecastModel.Output[] transients = {
                    ForecastModel.predict(oldIn, null),
                    ForecastModel.predict(stIn, null),
                    new ForecastModel.Output(),
                    null
                };
                boolean neverInsufficient = true;
                boolean ageOk = true;
                boolean reasonsOk = true;
                for (int i = 0; i < transients.length; i++) {
                    // Alterna update/forceUpdate como conexion y
                    // fin de descarga con parcial guardado.
                    ForecastModel.Output p = i % 2 == 0
                            ? reopened.update(transients[i], later + i * 60000L)
                            : reopened.forceUpdate(transients[i], later + i * 60000L);
                    String all = p.phrase + "|" + p.subphrase
                            + "|" + p.reasons;
                    if (p.regime != valid.regime || !p.held
                            || all.contains("insuficientes")
                            || all.contains("Sin previsión fiable")
                            || all.contains("Faltan presión")) {
                        neverInsufficient = false;
                    }
                    if (p.heldAgeMin != 170 + i) ageOk = false;
                    if (!p.reasons.equals(valid.reasons)) {
                        reasonsOk = false;
                    }
                }
                check(neverInsufficient,
                        "v4.15 flujo: nunca insuficiente tras valida");
                check(ageOk,
                        "v4.15 flujo: edad retenida 170 min y subiendo");
                check(reasonsOk,
                        "v4.15 flujo: motivos de la valida persistidos");
                // Ni dias despues caduca a insuficiente.
                ForecastModel.Output daysLater = reopened.update(
                        new ForecastModel.Output(),
                        now + 3L * 1440 * 60000L);
                check(daysLater.held
                        && daysLater.regime == valid.regime
                        && daysLater.heldAgeMin == 3L * 1440,
                        "v4.15 sin caducidad: valida de hace 3 dias");
                // Formato anterior (7 campos) tambien se retiene.
                String legacy = valid.regime + ";" + valid.confidence
                        + ";" + now + ";" + now + ";" + valid.icon
                        + ";" + valid.phrase + ";" + valid.subphrase;
                ForecastModel.Output legacyHeld =
                        ForecastStabilizer.decode(legacy).update(
                                new ForecastModel.Output(), later);
                check(legacyHeld.held && legacyHeld.heldAgeMin == 170
                        && legacyHeld.phrase.equals(valid.phrase),
                        "v4.15 formato anterior retenido con edad");
                // Y una valida nueva sustituye a la retenida.
                ForecastModel.Output renewed = reopened.forceUpdate(
                        ForecastModel.predict(jump, null),
                        later + 10 * 60000L);
                check(!renewed.held && renewed.regime != valid.regime,
                        "v4.15 valida nueva sustituye a la retenida");
            }
        }

        // ---- Auditoria seguridad v4.8 (B1/B2) ----
        {
            // effectiveN/headN envenenados (x=NaN, enormes) y
            // marca futura: saneados, no bloquean para siempre.
            StringBuilder enc48 = new StringBuilder("v5;");
            enc48.append(System.currentTimeMillis() / 60000L + 100000);
            for (int i = 0; i < 10; i++) enc48.append(";0,0,999999999");
            for (int h = 0; h < 4; h++) enc48.append(";0,x");
            ForecastModel.Learning poison =
                    ForecastModel.Learning.decode(enc48.toString());
            check(poison.processedThroughMin == 0
                    && poison.effectiveN[0]
                            == ForecastModel.Learning.MAX_EFFECTIVE_N
                    && poison.headN[0] == 0,
                    "B1 decode: conteos acotados y marca futura a 0");
            StringBuilder shortEnc = new StringBuilder("v5;0");
            for (int i = 0; i < 10; i++) shortEnc.append(";0,0,0");
            check(ForecastModel.Learning.decode(
                    shortEnc.toString()).effectiveN[0] == 0,
                    "B1 decode corto valido sigue leyendose");
            StringBuilder huge = new StringBuilder("v5;0");
            for (int i = 0; i < 5000; i++) huge.append(";0,0,0");
            check(ForecastModel.Learning.decode(huge.toString())
                    .processedThroughMin == 0,
                    "B1 decode enorme rechazado sin parsear");
            // NaN en memoria: evaluate lo recupera (antes NaN*decay+1).
            ForecastModel.Learning nanL = new ForecastModel.Learning();
            nanL.effectiveN[ForecastModel.STABLE_COLD] = Double.NaN;
            nanL.headN[ForecastModel.HEAD_RAIN] = Double.NaN;
            ForecastModel.Record nr = new ForecastModel.Record();
            nr.regime = ForecastModel.STABLE_COLD; nr.confidence = 82;
            nr.hasProbs = true;
            nr.probs[ForecastModel.HEAD_RAIN] = Double.POSITIVE_INFINITY;
            ForecastModel.Outcome noc = new ForecastModel.Outcome();
            noc.samples = 12; noc.wetFraction = 0; noc.humMean = 60;
            noc.firstSampleMin = 0; noc.lastSampleMin = 660;
            noc.maxGapMin = 60; noc.labelsReady = true;
            check(nanL.evaluate(nr, noc)
                    && nanL.effectiveN[ForecastModel.STABLE_COLD] == 1,
                    "B1 evaluate: effectiveN NaN se recupera a 1");
            // Marca futura en memoria no bloquea el entrenamiento.
            ForecastModel.SeriesData sd = series(24 * 20, 1015, 0.05,
                    8, 70, 0);
            ForecastModel.Learning fut = new ForecastModel.Learning();
            fut.processedThroughMin = Long.MAX_VALUE / 2;
            long sdNow = sd.tMin[sd.n - 1] + 60;
            int trainedFut = fut.trainRetrospective(sd, 1500, sdNow);
            check(trainedFut > 0
                    && fut.processedThroughMin <= sdNow,
                    "B1 marca futura/overflow: reaprende, no bloquea");
            // Estabilizador: estado corrupto se descarta entero.
            long nowMs = System.currentTimeMillis();
            String badStab = "1;500;" + nowMs + ";" + nowMs
                    + ";999;Frase;Sub";
            ForecastModel.Output so = ForecastStabilizer
                    .decode(badStab).update(
                            ForecastModel.predict(base(), null), nowMs);
            check(so.confidence >= 0 && so.confidence <= 100
                    && so.phrase.length() <= 80,
                    "B1 estabilizador decode corrupto descartado");
            StringBuilder longPhrase = new StringBuilder();
            for (int i = 0; i < 600; i++) longPhrase.append('x');
            String longStab = "1;50;" + nowMs + ";" + nowMs
                    + ";1;" + longPhrase + ";Sub";
            check(ForecastStabilizer.decode(longStab)
                    .encode().length() <= 512,
                    "B1 estabilizador frase enorme no persiste");
            // EMA: dato caducado no se reinyecta como fresco y
            // cambiar de estacion resetea el suavizado.
            ForecastStabilizer.LiveSmoother sm =
                    new ForecastStabilizer.LiveSmoother();
            ForecastModel.Input in1 = base();
            in1.extTemp = 10; in1.seaPressure = 1020;
            sm.apply(in1, nowMs, "est_a", true, true);
            ForecastModel.Input in2 = base();
            in2.extTemp = 20; in2.seaPressure = 1000;
            sm.apply(in2, nowMs + 60000, "est_a", true, true);
            check(in2.extTemp > 10 && in2.extTemp < 20,
                    "B1 EMA suaviza dato fresco: " + in2.extTemp);
            ForecastModel.Input in3 = base();
            in3.extTemp = 5; in3.seaPressure = 990;
            in3.extAgeMin = 600; in3.pressureAgeMin = 600;
            sm.apply(in3, nowMs + 120000, "est_a", false, false);
            check(in3.extTemp == 5 && in3.seaPressure == 990,
                    "B1 EMA no reinyecta caducado como fresco");
            ForecastModel.Input in4 = base();
            in4.extTemp = 30;
            sm.apply(in4, nowMs + 180000, "est_b", true, false);
            check(in4.extTemp == 30,
                    "B1 EMA resetea al cambiar de estacion");
            // Infinity no es dato (B2).
            check(Double.isNaN(ForecastModel.dewPoint(
                    Double.POSITIVE_INFINITY, 80))
                    && Double.isNaN(ForecastModel.dewPoint(10,
                            Double.POSITIVE_INFINITY)),
                    "B2 rocio con Infinity es NaN");
            ForecastModel.Input inf = base();
            inf.seaPressure = Double.POSITIVE_INFINITY;
            inf.extTemp = Double.NEGATIVE_INFINITY;
            inf.extHum = Double.POSITIVE_INFINITY;
            inf.dp3 = Double.POSITIVE_INFINITY;
            ForecastModel.Output infOut =
                    ForecastModel.predict(inf, null);
            check(infOut.confidence >= 0 && infOut.confidence <= 100
                    && !Double.isInfinite(infOut.pRain),
                    "B2 predict con Infinity no da valores absurdos");
            // v4.10 regresion 21:13: ultima hora archivada hace
            // 73 min y sin trama fresca al reconectar. La
            // tendencia se ancla a esa muestra: prevision
            // propia, no la equivalente de la estacion.
            ForecastModel.SeriesData arch = series(72, 1000, 0.45,
                    8, 68, 0);
            long lastArch = arch.tMin[arch.n - 1];
            ForecastModel.Input recon = ForecastModel.inputAt(
                    arch, lastArch + 73);
            recon.allowStationFallback = true;
            check(recon.extAgeMin == 73
                    && !Double.isNaN(recon.dp6)
                    && !Double.isNaN(recon.dp3),
                    "v4.10 tendencia anclada a ultima muestra (73 min): dp6="
                            + recon.dp6);
            ForecastModel.Output reconOut =
                    ForecastModel.predict(recon, null);
            check(reconOut.source == ForecastModel.SOURCE_APP,
                    "v4.10 reconectar sin trama fresca: prevision propia, no equivalente: "
                            + reconOut.phrase);
            // Y con mas de 2 h si degrada (no son actuales).
            ForecastModel.Input oldIn = ForecastModel.inputAt(
                    arch, lastArch + 181);
            oldIn.allowStationFallback = true;
            check(ForecastModel.predict(oldIn, null).source
                    != ForecastModel.SOURCE_APP,
                    "v4.10 datos >2 h siguen sin ser actuales");
        }

        System.out.println("TestForecast: " + checks + " comprobaciones OK");
    }
}
