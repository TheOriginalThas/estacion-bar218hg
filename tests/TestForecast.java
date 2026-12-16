import es.bar218hg.estacion.IceAlert;
import es.bar218hg.estacion.ForecastModel;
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
        in.seaPressure = 1024.3; in.homePressure = 952.5;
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
            d.home[i] = d.sea[i] - 72;
            d.temp[i] = temp;
            d.hum[i] = Math.max(5, Math.min(100, hum + dHumPerHour * i));
        }
        return d;
    }

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Madrid"));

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
        int trained = l2.trainRetrospective(d2, 1500);
        check(trained > 300, "retrospectivo entrena archivo: " + trained);
        long wm = l2.processedThroughMin;
        check(wm == d2.tMin[d2.n - 1] - 720,
                "marca de agua hasta última hora evaluable");
        int again = l2.trainRetrospective(d2, 1500);
        check(again == 0 && l2.processedThroughMin == wm,
                "segunda pasada no repite horas");
        check(l2.records.isEmpty(), "sin log de casos guardado");
        String enc = l2.encode();
        check(enc.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        < 2048,
                "estado aprendizaje <2 KB: " + enc.length() + " chars");
        ForecastModel.Learning l3 = ForecastModel.Learning.decode(enc);
        check(l3.processedThroughMin == wm
                && Math.abs(l3.bias[ForecastModel.STABLE_COLD]
                        - l2.bias[ForecastModel.STABLE_COLD]) < 0.06,
                "persistencia agregados+marca de agua");

        // Una conexión nueva aporta ~24 casos
        ForecastModel.SeriesData d3 = series(24 * 21, 1020, 0.02, 4, 65, 0);
        // mismo t0 que d2: series() usa mismo origen
        int more = l2.trainRetrospective(d3, 1500);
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

        System.out.println("TestForecast: " + checks + " comprobaciones OK");
    }
}
