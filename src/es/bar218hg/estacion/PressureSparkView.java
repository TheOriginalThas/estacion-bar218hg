package es.bar218hg.estacion;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.Locale;

/**
 * Grafica de presion de las ultimas 24 horas en la pantalla principal,
 * en azul aciano (#6495ED) con relleno suave. Los huecos sin datos
 * interrumpen la linea, como en el visor.
 */
public class PressureSparkView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long[] tMin = new long[0];
    private float[] values = new float[0];
    private int n = 0;

    public PressureSparkView(Context ctx) {
        super(ctx);
    }

    /** Serie completa del archivo; la vista recorta a las ultimas 24 h. */
    public void setData(long[] tMin, float[] values, int n) {
        this.tMin = tMin;
        this.values = values;
        this.n = Math.max(0, Math.min(n,
                Math.min(tMin.length, values.length)));
        invalidate();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        float d = getResources().getDisplayMetrics().density;
        setMeasuredDimension(w, (int) (120 * d));
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float density = getResources().getDisplayMetrics().density;
        float w = getWidth(), h = getHeight();
        // Fondo azul aciano muy tenue con borde aciano
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(0, 0, 0, 0));
        c.drawRect(0, 0, w, h, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f * density);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(190, 210, 250));
        paint.setTextSize(13 * density);
        paint.setFakeBoldText(true);
        fitText("Presión en casa · últimas 24 h (hPa)", w);
        c.drawText("Presión en casa · últimas 24 h (hPa)", 0, 20 * density, paint);
        paint.setFakeBoldText(false);

        long nowMin = System.currentTimeMillis() / 60000;
        long start = nowMin - 1440;
        float left = 0, right = w;
        float top = 30 * density, bottom = h - 8 * density;

        float vMin = Float.MAX_VALUE, vMax = -Float.MAX_VALUE;
        int count = 0;
        int from = java.util.Arrays.binarySearch(tMin, 0, n, start);
        if (from < 0) from = -from - 1;
        for (int i = from; i < n; i++) {
            if (tMin[i] > nowMin || Float.isNaN(values[i])) continue;
            if (values[i] < vMin) vMin = values[i];
            if (values[i] > vMax) vMax = values[i];
            count++;
        }
        if (count == 0) {
            paint.setColor(Color.rgb(165, 182, 210));
            paint.setTextSize(13 * density);
            fitText("Sin datos de presión en las últimas 24 h", w);
            c.drawText("Sin datos de presión en las últimas 24 h",
                    left, (top + bottom) / 2, paint);
            return;
        }
        if (vMax - vMin < 2f) { vMax += 1f; vMin -= 1f; }
        float pad = (vMax - vMin) * 0.12f;
        vMin -= pad;
        vMax += pad;

        // Rejilla suave: max, medio, min
        paint.setTextSize(11 * density);
        for (int g = 0; g <= 2; g++) {
            float v = vMin + (vMax - vMin) * g / 2f;
            float y = yPx(v, vMin, vMax, top, bottom);
            paint.setColor(Color.argb(70, 100, 149, 237));
            c.drawLine(left, y, right, y, paint);
            paint.setColor(Color.rgb(165, 182, 210));
            String lab = String.format(Locale.ROOT, "%.0f", v);
            c.drawText(lab, right - paint.measureText(lab), y - 3 * density, paint);
        }

        // Relleno bajo la curva + linea uniendo muestras consecutivas,
        // cortando solo en huecos reales (misma regla que el visor:
        // la cadencia horaria se une, una hora sin conexion corta).
        int[] idx = new int[count];
        int m = 0;
        for (int i = from; i < n; i++) {
            if (tMin[i] <= nowMin && !Float.isNaN(values[i])) {
                idx[m++] = i;
            }
        }
        Path fill = new Path();
        Path line = new Path();
        boolean inSeg = false;
        float segStartX = 0, lastX = 0, segStartY = 0;
        int segCount = 0;
        java.util.List<float[]> isolated = new java.util.ArrayList<float[]>();
        for (int k = 0; k < m; k++) {
            int i = idx[k];
            float x = left + (right - left) * (tMin[i] - start) / 1440f;
            float y = yPx(values[i], vMin, vMax, top, bottom);
            boolean gap = false;
            if (k > 0) {
                long delta = tMin[i] - tMin[idx[k - 1]];
                long prevDelta = k > 1 ? tMin[idx[k - 1]] - tMin[idx[k - 2]] : 0;
                long nextDelta = k + 1 < m ? tMin[idx[k + 1]] - tMin[i] : 0;
                gap = ChartLogic.isGap(delta, prevDelta, nextDelta);
            }
            if (!inSeg || gap) {
                if (inSeg) {
                    fill.lineTo(lastX, bottom);
                    fill.lineTo(segStartX, bottom);
                    fill.close();
                    if (segCount == 1) {
                        isolated.add(new float[]{segStartX, segStartY});
                    }
                }
                fill.moveTo(x, y);
                line.moveTo(x, y);
                segStartX = x;
                segStartY = y;
                segCount = 1;
                inSeg = true;
            } else {
                fill.lineTo(x, y);
                line.lineTo(x, y);
                segCount++;
            }
            lastX = x;
        }
        if (inSeg) {
            fill.lineTo(lastX, bottom);
            fill.lineTo(segStartX, bottom);
            fill.close();
            if (segCount == 1) {
                isolated.add(new float[]{segStartX, segStartY});
            }
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(80, 100, 149, 237));
        c.drawPath(fill, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(IconView.CORNFLOWER);
        paint.setStrokeWidth(2.5f * density);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        c.drawPath(line, paint);
        // Un tramo de una sola muestra tambien se ve (punto), sin
        // unirlo a traves de un hueco real.
        paint.setStyle(Paint.Style.FILL);
        for (float[] pt : isolated) {
            c.drawCircle(pt[0], pt[1], 3f * density, paint);
        }
    }

    /** Encoge la letra si el texto no cabe a lo ancho. */
    private void fitText(String text, float availW) {
        float tw = paint.measureText(text);
        if (tw > availW && tw > 0) {
            paint.setTextSize(paint.getTextSize() * availW / tw);
        }
    }

    private float yPx(float v, float vMin, float vMax, float top, float bottom) {
        return bottom - (bottom - top) * (v - vMin) / (vMax - vMin);
    }
}
