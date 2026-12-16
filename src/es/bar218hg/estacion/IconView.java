package es.bar218hg.estacion;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * Iconos dibujados por codigo con canvas, sin imagenes ni librerias:
 * pronostico (sol, nubes, lluvia, nieve), termometro, gota de humedad,
 * manometro de presion y bateria con aviso de nivel bajo.
 */
public class IconView extends View {

    public static final int FORECAST = 0;   // usa forecastCode
    public static final int THERMOMETER = 1;
    public static final int DROPLET = 2;
    public static final int GAUGE = 3;
    public static final int BATTERY = 4;    // usa batteryLevel / batteryLow
    public static final int SNOWFLAKE = 5;  // alerta de hielo

    /** Azul aciano, color protagonista de la app. */
    public static final int CORNFLOWER = Color.rgb(100, 149, 237); // #6495ED

    private static final int SUN = Color.rgb(255, 179, 0);
    private static final int SUN_CORE = Color.rgb(255, 213, 79);
    private static final int CLOUD = Color.rgb(176, 190, 197);
    private static final int CLOUD_DARK = Color.rgb(120, 144, 156);
    private static final int RAIN = CORNFLOWER;
    private static final int SNOW = Color.rgb(79, 195, 247);
    private static final int RED = Color.rgb(229, 57, 53);
    private static final int GREEN = Color.rgb(67, 160, 71);
    private static final int INK = Color.rgb(200, 215, 240);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int kind;
    private int forecastCode = -1;
    private int batteryLevel = -1; // -1 desconocido, 0..100 porcentaje
    private boolean batteryLow = false;
    private int sizeDp = 28;

    public IconView(Context ctx, int kind, int sizeDp) {
        super(ctx);
        this.kind = kind;
        this.sizeDp = sizeDp;
    }

    public void setForecast(int code) {
        forecastCode = code;
        invalidate();
    }

    /** level: -1 desconocido (se dibuja llena si no hay aviso), 0..100. */
    public void setBattery(int level, boolean low) {
        batteryLevel = level;
        batteryLow = low;
        invalidate();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        float d = getResources().getDisplayMetrics().density;
        int s = (int) (sizeDp * d);
        // La bateria es apaisada
        if (kind == BATTERY) setMeasuredDimension((int) (sizeDp * 1.5f * d), s);
        else setMeasuredDimension(s, s);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        float u = Math.min(w, h) / 100f; // unidad: lienzo logico 100x100
        c.save();
        c.translate((w - 100 * u) / 2f, (h - 100 * u) / 2f);
        c.scale(u, u);
        switch (kind) {
            case FORECAST: drawForecast(c); break;
            case THERMOMETER: drawThermometer(c); break;
            case DROPLET: drawDroplet(c); break;
            case GAUGE: drawGauge(c); break;
            case BATTERY: drawBattery(c); break;
            case SNOWFLAKE: drawSnowflake(c); break;
        }
        c.restore();
    }

    // ---------------- Pronostico ----------------
    // Codigos de la estacion: 0 parcialmente nuboso, 1 nuboso,
    // 2 lluvia, 3 soleado, 4 nieve, 5/127 sin datos.

    private void drawForecast(Canvas c) {
        switch (forecastCode) {
            case 3: // soleado
                drawSun(c, 50, 50, 26);
                break;
            case 0: // parcialmente nuboso: sol tras nube
                drawSun(c, 36, 36, 20);
                drawCloud(c, 58, 66, 34, CLOUD);
                break;
            case 1: // nuboso
                drawCloud(c, 38, 42, 26, CLOUD_DARK);
                drawCloud(c, 58, 62, 34, CLOUD);
                break;
            case 2: // lluvia
                drawCloud(c, 50, 40, 34, CLOUD_DARK);
                drawRain(c);
                break;
            case 4: // nieve
                drawCloud(c, 50, 40, 34, CLOUD);
                drawSnow(c);
                break;
            case 5: // niebla (previsión calculada v3.17)
                drawCloud(c, 50, 38, 32, CLOUD);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(INK);
                paint.setStrokeWidth(6);
                paint.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(22, 74, 78, 74, paint);
                c.drawLine(30, 86, 70, 86, paint);
                paint.setStyle(Paint.Style.FILL);
                break;
            default: // sin datos: nube tenue con interrogante
                drawCloud(c, 50, 48, 32, Color.rgb(207, 216, 220));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(INK);
                paint.setTextSize(44);
                paint.setFakeBoldText(true);
                paint.setTextAlign(Paint.Align.CENTER);
                c.drawText("?", 50, 66, paint);
                paint.setFakeBoldText(false);
                paint.setTextAlign(Paint.Align.LEFT);
                break;
        }
    }

    private void drawSun(Canvas c, float cx, float cy, float r) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(SUN);
        paint.setStrokeWidth(7);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4;
            float x1 = cx + (float) Math.cos(a) * (r + 7);
            float y1 = cy + (float) Math.sin(a) * (r + 7);
            float x2 = cx + (float) Math.cos(a) * (r + 17);
            float y2 = cy + (float) Math.sin(a) * (r + 17);
            c.drawLine(x1, y1, x2, y2, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(SUN_CORE);
        c.drawCircle(cx, cy, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(SUN);
        paint.setStrokeWidth(4);
        c.drawCircle(cx, cy, r, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawCloud(Canvas c, float cx, float cy, float r, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawCircle(cx - r * 0.55f, cy + r * 0.15f, r * 0.55f, paint);
        c.drawCircle(cx, cy - r * 0.25f, r * 0.72f, paint);
        c.drawCircle(cx + r * 0.6f, cy + r * 0.1f, r * 0.58f, paint);
        c.drawRect(cx - r * 1.05f, cy + r * 0.1f, cx + r * 1.1f, cy + r * 0.62f, paint);
    }

    private void drawRain(Canvas c) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(RAIN);
        paint.setStrokeWidth(7);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float[] xs = {28, 50, 72};
        for (float x : xs) {
            c.drawLine(x + 5, 72, x - 4, 92, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawSnow(Canvas c) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(SNOW);
        paint.setStrokeWidth(5);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float[][] pts = {{28, 82}, {50, 88}, {72, 82}};
        for (float[] p : pts) {
            for (int i = 0; i < 3; i++) {
                double a = i * Math.PI / 3;
                float dx = (float) Math.cos(a) * 9;
                float dy = (float) Math.sin(a) * 9;
                c.drawLine(p[0] - dx, p[1] - dy, p[0] + dx, p[1] + dy, paint);
            }
        }
        paint.setStyle(Paint.Style.FILL);
    }

    /** Copo grande de la alerta de hielo. */
    private void drawSnowflake(Canvas c) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(Color.rgb(165, 220, 250));
        paint.setStrokeWidth(7);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 3; i++) {
            double a = i * Math.PI / 3;
            float dx = (float) Math.cos(a) * 38;
            float dy = (float) Math.sin(a) * 38;
            c.drawLine(50 - dx, 50 - dy, 50 + dx, 50 + dy, paint);
            for (int sign = -1; sign <= 1; sign += 2) {
                float tx = 50 + sign * dx * 0.68f;
                float ty = 50 + sign * dy * 0.68f;
                for (int b = -1; b <= 1; b += 2) {
                    double ba = a + (sign > 0 ? 0 : Math.PI)
                            + b * Math.PI / 4;
                    c.drawLine(tx, ty,
                            tx + (float) Math.cos(ba) * 15,
                            ty + (float) Math.sin(ba) * 15, paint);
                }
            }
        }
        paint.setStyle(Paint.Style.FILL);
    }

    // ---------------- Sensores ----------------

    private void drawThermometer(Canvas c) {
        // Tubo
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(INK);
        paint.setStrokeWidth(6);
        Path tube = new Path();
        tube.moveTo(42, 14);
        tube.lineTo(42, 62);
        tube.arcTo(new RectF(24, 56, 76, 98), 180, 180, false);
        tube.lineTo(58, 14);
        tube.arcTo(new RectF(42, 6, 58, 22), 0, 180, false);
        tube.close();
        c.drawPath(tube, paint);
        // Mercurio
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(RED);
        c.drawCircle(50, 77, 14, paint);
        c.drawRect(45, 34, 55, 77, paint);
        // Marcas
        paint.setColor(INK);
        c.drawRect(62, 24, 74, 28, paint);
        c.drawRect(62, 38, 74, 42, paint);
        c.drawRect(62, 52, 74, 56, paint);
    }

    private void drawDroplet(Canvas c) {
        Path drop = new Path();
        drop.moveTo(50, 6);
        drop.cubicTo(50, 6, 18, 46, 18, 66);
        drop.arcTo(new RectF(18, 40, 82, 96), 180, 180, false);
        drop.cubicTo(82, 46, 50, 6, 50, 6);
        drop.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(CORNFLOWER);
        c.drawPath(drop, paint);
        // Brillo
        paint.setColor(Color.argb(160, 255, 255, 255));
        c.drawCircle(38, 64, 8, paint);
    }

    private void drawGauge(Canvas c) {
        // Esfera
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(236, 239, 241));
        c.drawCircle(50, 54, 42, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(CORNFLOWER);
        paint.setStrokeWidth(7);
        c.drawCircle(50, 54, 42, paint);
        // Marcas
        paint.setColor(INK);
        paint.setStrokeWidth(5);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i <= 4; i++) {
            double a = Math.PI * (0.75 + i * 0.375); // de 135 a 405 grados
            float x1 = 50 + (float) Math.cos(a) * 30;
            float y1 = 54 + (float) Math.sin(a) * 30;
            float x2 = 50 + (float) Math.cos(a) * 37;
            float y2 = 54 + (float) Math.sin(a) * 37;
            c.drawLine(x1, y1, x2, y2, paint);
        }
        // Aguja hacia presion alta
        double a = Math.PI * 1.85;
        paint.setColor(RED);
        paint.setStrokeWidth(7);
        c.drawLine(50, 54, 50 + (float) Math.cos(a) * 30,
                54 + (float) Math.sin(a) * 30, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(INK);
        c.drawCircle(50, 54, 6, paint);
    }

    private void drawBattery(Canvas c) {
        // Cuerpo apaisado dentro del lienzo 100x100 (la vista es mas ancha,
        // el dibujo se centra)
        RectF body = new RectF(2, 28, 82, 72);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(batteryLow ? RED : INK);
        paint.setStrokeWidth(6);
        c.drawRoundRect(body, 8, 8, paint);
        // Borne
        paint.setStyle(Paint.Style.FILL);
        c.drawRect(86, 40, 96, 60, paint);
        // Carga
        // v4.6: bateria desconocida no inventa un 85 %: sin relleno
        // y con «?»; baja conocida, relleno corto rojo con «!».
        boolean unknown = batteryLevel < 0 && !batteryLow;
        int level = batteryLevel >= 0 ? Math.min(100, batteryLevel)
                : (batteryLow ? 12 : 0);
        float innerW = 72f * level / 100f;
        paint.setColor(batteryLow ? RED : GREEN);
        if (innerW > 2) {
            c.drawRoundRect(new RectF(7, 33, 7 + innerW, 67), 5, 5, paint);
        }
        if (unknown) {
            paint.setColor(INK);
            paint.setTextSize(44);
            paint.setFakeBoldText(true);
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText("?", 42, 68, paint);
            paint.setFakeBoldText(false);
        }
        if (batteryLow) {
            // Aviso: signo de exclamacion
            paint.setColor(RED);
            paint.setTextSize(52);
            paint.setFakeBoldText(true);
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText("!", 42, 70, paint);
            paint.setFakeBoldText(false);
            paint.setTextAlign(Paint.Align.LEFT);
        }
    }
}
