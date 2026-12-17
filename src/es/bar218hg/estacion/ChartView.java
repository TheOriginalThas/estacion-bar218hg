package es.bar218hg.estacion;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Visor grafico interactivo del archivo: canvas nativo, sin librerias.
 * Pellizcar para zoom, arrastrar para desplazar, doble toque para
 * volver al rango elegido. Los huecos sin datos interrumpen la linea.
 * Al alejar, cada columna de pixeles resume min/max/media de sus
 * muestras (banda min-max + linea de media), sin inventar datos.
 * El eje X es tiempo epoch UTC etiquetado en hora local: en el cambio
 * de otono la hora repetida se ve dos veces, sin saltos en el eje.
 */
public class ChartView extends View {
    private boolean fillHeight = false;

    /** En pantalla completa el grafico ocupa todo el alto dado. */
    public void setFillHeight(boolean fill) {
        fillHeight = fill;
        requestLayout();
    }

    public static class Series {
        public long[] tMin;      // minutos epoch UTC crecientes
        public float[] values;   // NaN = sin dato
        public int n;
        public int color;
        public String label;
        public String unit;

        public Series(long[] tMin, float[] values, int n, int color,
                      String label, String unit) {
            this.tMin = tMin;
            this.values = values;
            this.n = n;
            this.color = color;
            this.label = label;
            this.unit = unit;
        }
    }

    public interface Listener {
        void onViewChanged(String stats);
    }

    private final List<Series> series = new ArrayList<Series>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String title = "";
    private Listener listener;

    private double viewStart;   // minutos epoch
    private double viewEnd;
    private double rangeMinutes; // rango elegido; <=0 = todo
    private boolean windowSet = false;
    // v4.6: Dia/Semana siguen a «ahora» con datos nuevos salvo
    // que el usuario haya movido/ampliado la ventana a mano.
    private boolean userMovedWindow = false;
    // v4.7 (L4): cache por ventana+series. onDraw/notifyStats ya
    // no recorren O(visibles) por frame: rango Y, columnas por
    // serie y estadisticas se calculan una vez por clave.
    private String cacheKey = null;
    private final List<ChartLogic.Columns> cachedColumns =
            new ArrayList<ChartLogic.Columns>();
    private float cachedYMin, cachedYMax;
    private boolean cachedHasY = false;
    private String cachedStats = null;
    private String cachedStatsKey = null;

    private String windowKey(int cols) {
        StringBuilder sb = new StringBuilder();
        sb.append(viewStart).append('/').append(viewEnd)
                .append('/').append(cols);
        for (Series ser : series) {
            sb.append('|').append(System.identityHashCode(ser.tMin))
                    .append(':').append(ser.n)
                    .append(':').append(ser.n > 0 ? ser.tMin[0] : 0)
                    .append(':').append(ser.n > 0
                            ? ser.tMin[ser.n - 1] : 0)
                    .append(':').append(ser.label);
        }
        return sb.toString();
    }

    private final ScaleGestureDetector scaler;
    private final GestureDetector gestures;
    private float lastX;
    private boolean dragging;

    public ChartView(Context ctx) {
        super(ctx);
        scaler = new ScaleGestureDetector(ctx,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector d) {
                        double span = viewEnd - viewStart;
                        double focus = viewStart + span * d.getFocusX() / Math.max(1, getWidth());
                        double newSpan = clampSpan(span / d.getScaleFactor());
                        viewStart = focus - newSpan * d.getFocusX() / Math.max(1, getWidth());
                        viewEnd = viewStart + newSpan;
                        windowSet = true;
                        userMovedWindow = true;
                        invalidate();
                        notifyStats();
                        return true;
                    }
                });
        gestures = new GestureDetector(ctx,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        applyRange();
                        invalidate();
                        notifyStats();
                        return true;
                    }
                });
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setData(String title, List<Series> s) {
        this.title = title;
        series.clear();
        if (s != null) series.addAll(s);
        if (ChartLogic.shouldReapplyRange(rangeMinutes,
                userMovedWindow, windowSet)) {
            // Avanza con los datos nuevos, tambien en «Todo»
            // (v4.7: antes Todo quedaba congelado).
            applyRange();
        }
        cacheKey = null;
        cachedStatsKey = null;
        invalidate();
        notifyStats();
    }

    /** spanMinutes <= 0 significa todo el archivo. */
    public void setRange(double spanMinutes) {
        rangeMinutes = spanMinutes;
        userMovedWindow = false;
        applyRange();
        invalidate();
        notifyStats();
    }

    private void applyRange() {
        userMovedWindow = false;
        long nowMin = System.currentTimeMillis() / 60000;
        if (rangeMinutes > 0) {
            viewEnd = nowMin;
            viewStart = nowMin - rangeMinutes;
        } else {
            double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
            for (Series s : series) {
                if (s.n > 0) {
                    min = Math.min(min, s.tMin[0]);
                    max = Math.max(max, s.tMin[s.n - 1]);
                }
            }
            if (min == Double.MAX_VALUE) {
                viewEnd = nowMin;
                viewStart = nowMin - 1440;
            } else {
                double pad = Math.max(30, (max - min) * 0.02);
                viewStart = min - pad;
                viewEnd = max + pad;
            }
        }
        windowSet = true;
    }

    private double clampSpan(double span) {
        return Math.max(30, Math.min(span, 60.0 * 24 * 366 * 20));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        scaler.onTouchEvent(e);
        gestures.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX();
                dragging = true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging && e.getPointerCount() == 1 && !scaler.isInProgress()) {
                    double span = viewEnd - viewStart;
                    double dxMin = (lastX - e.getX()) * span / Math.max(1, getWidth());
                    if (dxMin != 0) userMovedWindow = true;
                    viewStart += dxMin;
                    viewEnd += dxMin;
                    invalidate();
                }
                lastX = e.getX();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                notifyStats();
                break;
        }
        return true;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        float density = getResources().getDisplayMetrics().density;
        // En horizontal normal la grafica se expande a lo ancho (el
        // ancho ya es MATCH_PARENT) y crece en alto hasta ~80 % de
        // la pantalla; la pagina sigue desplazandose para llegar a
        // los controles. En pantalla completa manda el alto dado.
        boolean landscape = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        int h;
        if (fillHeight && MeasureSpec.getMode(hSpec) == MeasureSpec.EXACTLY) {
            h = MeasureSpec.getSize(hSpec);
        } else if (landscape) {
            h = (int) (getResources().getDisplayMetrics().heightPixels * 0.80f);
        } else {
            h = (int) (330 * density);
        }
        setMeasuredDimension(w, h);
    }

    /** Ventana visible, para conservarla si la actividad se recrea. */
    public double[] windowState() {
        return new double[]{viewStart, viewEnd, rangeMinutes,
                windowSet ? 1 : 0, userMovedWindow ? 1 : 0};
    }

    public void restoreWindow(double[] st) {
        if (st == null || st.length < 4 || st[3] == 0) return;
        viewStart = st[0];
        viewEnd = st[1];
        rangeMinutes = st[2];
        windowSet = true;
        userMovedWindow = st.length >= 5 ? st[4] != 0
                : !(rangeMinutes > 0
                        && Math.abs(viewEnd
                                - System.currentTimeMillis()
                                        / 60000) <= 5);
        cacheKey = null;
        cachedStatsKey = null;
        invalidate();
        notifyStats();
    }

    private int upperBound(Series s, double t) {
        int lo = 0, hi = s.n;
        while (lo < hi) {
            int mid = (lo + hi) / 2;
            if (s.tMin[mid] <= t) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private int lowerBound(Series s, double t) {
        int lo = 0, hi = s.n;
        while (lo < hi) {
            int mid = (lo + hi) / 2;
            if (s.tMin[mid] < t) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        float density = getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(18, 28, 50));
        canvas.drawRect(0, 0, w, h, paint);

        float left = 64 * density, right = w - 10 * density;
        // Titulo en la primera fila y leyenda debajo, en tantas filas
        // como haga falta al comparar varios sensores.
        int legendRows = legendRows(right - left, density);
        float top = (30 + legendRows * 18) * density;
        float bottom = h - 34 * density;
        if (right - left < 50 || bottom - top < 50) return;

        paint.setColor(Color.rgb(238, 244, 255));
        paint.setTextSize(15 * density);
        float titleW = paint.measureText(title);
        float titleAvail = Math.max(1, w - 16 * density);
        if (titleW > titleAvail) {
            paint.setTextSize(15 * density * titleAvail / titleW);
        }
        canvas.drawText(title, 8 * density, 20 * density, paint);

        // Rango Y comun y columnas, cacheados por ventana (v4.7).
        int cols = Math.max(1, (int) (right - left));
        String key = windowKey(cols);
        float yMin, yMax;
        if (key.equals(cacheKey)) {
            yMin = cachedYMin;
            yMax = cachedYMax;
            if (!cachedHasY) {
                paint.setColor(Color.rgb(165, 182, 210));
                paint.setTextSize(15 * density);
                fitCanvasText("Sin datos en este rango", right - left - 16);
                canvas.drawText("Sin datos en este rango", left + 8,
                        (top + bottom) / 2, paint);
                drawXAxis(canvas, left, right, top, bottom, density);
                return;
            }
        } else {
            yMin = Float.MAX_VALUE;
            yMax = -Float.MAX_VALUE;
            cachedColumns.clear();
            for (Series s : series) {
                int from = lowerBound(s, viewStart);
                int to = upperBound(s, viewEnd);
                for (int i = from; i < to; i++) {
                    float v = s.values[i];
                    if (Float.isNaN(v)) continue;
                    if (v < yMin) yMin = v;
                    if (v > yMax) yMax = v;
                }
                cachedColumns.add(ChartLogic.columnize(s.tMin,
                        s.values, from, to, viewStart, viewEnd, cols));
            }
            cachedHasY = yMin != Float.MAX_VALUE;
            if (cachedHasY) {
                if (yMax - yMin < 1f) { yMax += 0.5f; yMin -= 0.5f; }
                double step0 = niceStep((yMax - yMin) / 5.0);
                yMin = (float) (Math.floor(yMin / step0) * step0);
                yMax = (float) (Math.ceil(yMax / step0) * step0);
            }
            cachedYMin = yMin;
            cachedYMax = yMax;
            cacheKey = key;
        }
        if (!cachedHasY) {
            paint.setColor(Color.rgb(165, 182, 210));
            paint.setTextSize(15 * density);
            fitCanvasText("Sin datos en este rango", right - left - 16);
                fitCanvasText("Sin datos en este rango", right - left - 16);
            canvas.drawText("Sin datos en este rango", left + 8, (top + bottom) / 2, paint);
            drawXAxis(canvas, left, right, top, bottom, density);
            return;
        }
        double yStep = niceStep((yMax - yMin) / 5.0);

        // Rejilla horizontal + etiquetas Y
        paint.setTextSize(11 * density);
        for (double y = yMin; y <= yMax + yStep * 0.01; y += yStep) {
            float py = yToPx(y, yMin, yMax, top, bottom);
            paint.setColor(Color.argb(60, 100, 149, 237));
            paint.setStrokeWidth(1);
            canvas.drawLine(left, py, right, py, paint);
            paint.setColor(Color.rgb(165, 182, 210));
            String lab = fmt(y, yStep);
            float labW = paint.measureText(lab);
            float labAvail = Math.max(1, left - 6 * density);
            if (labW > labAvail) {
                paint.setTextSize(11 * density * labAvail / labW);
                labW = paint.measureText(lab);
            }
            canvas.drawText(lab, Math.max(2 * density,
                    left - labW - 4 * density),
                    py + 4 * density, paint);
            paint.setTextSize(11 * density);
        }
        drawXAxis(canvas, left, right, top, bottom, density);

        for (int i = 0; i < series.size(); i++) {
            drawSeries(canvas, series.get(i),
                    i < cachedColumns.size()
                            ? cachedColumns.get(i) : null,
                    left, right, top, bottom, yMin, yMax, density);
        }

        // Leyenda con el color de cada serie, en filas si no cabe.
        // v4.11: nunca recortada con «…» ni oculta tras «+n más»:
        // nombre entero, letra encogida si hace falta y las filas
        // que necesite.
        float lx = left;
        float ly = 38 * density;
        int row = 1;
        paint.setTextSize(12 * density);
        for (int i = 0; i < series.size(); i++) {
            Series s = series.get(i);
            String label = legendLabel(s.label, right - left, density);
            float itemW = 18 * density + paint.measureText(label)
                    + 14 * density;
            if (lx + itemW > right && lx > left) {
                lx = left;
                ly += 18 * density;
                row++;
            }
            paint.setColor(s.color);
            canvas.drawRect(lx, ly - 12 * density, lx + 14 * density, ly, paint);
            lx += 18 * density;
            paint.setColor(Color.rgb(238, 244, 255));
            float labW = paint.measureText(label);
            float labAvail = Math.max(1, right - lx);
            if (labW > labAvail) {
                paint.setTextSize(12 * density * labAvail / labW);
                labW = paint.measureText(label);
            }
            canvas.drawText(label, lx, ly, paint);
            paint.setTextSize(12 * density);
            lx += labW + 14 * density;
        }
    }

    /** Etiqueta de leyenda entera, nunca recortada. */
    private String legendLabel(String label, float availW, float density) {
        return label == null ? "" : label;
    }

    private int legendRows(float availW, float density) {
        if (series.isEmpty()) return 0;
        paint.setTextSize(12 * density);
        int rows = 1;
        float lx = 0;
        for (Series s : series) {
            String label = legendLabel(s.label, availW, density);
            float itemW = 18 * density + paint.measureText(label)
                    + 14 * density;
            if (lx + itemW > availW && lx > 0) {
                rows++;
                lx = 0;
            }
            lx += itemW;
        }
        return rows;
    }

    private void fitCanvasText(String text, float availW) {
        float tw = paint.measureText(text);
        if (tw > availW && tw > 0) {
            paint.setTextSize(paint.getTextSize() * availW / tw);
        }
    }

    private void drawSeries(Canvas canvas, Series s,
                            ChartLogic.Columns r, float left,
                            float right, float top, float bottom,
                            float yMin, float yMax, float density) {
        // Columnas cacheadas por ventana (v4.7); huecos reales:
        // ChartLogic. Las columnas vacias entre muestras NO cortan
        // la linea; solo corta un hueco real sin datos.
        if (r == null || r.filledCount == 0) return;

        // Banda min-max uniendo las columnas con datos de cada segmento
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(withAlpha(s.color, 70));
        Path band = new Path();
        int j = 0;
        while (j < r.filledCount) {
            int segFrom = j;
            while (j + 1 < r.filledCount && ChartLogic.joinsPrevious(r, j + 1)) j++;
            int segTo = j;
            if (segTo > segFrom) {
                for (int k = segFrom; k <= segTo; k++) {
                    int c = r.filled[k];
                    float x = left + c;
                    float y = yToPx(r.max[c], yMin, yMax, top, bottom);
                    if (k == segFrom) band.moveTo(x, y);
                    else band.lineTo(x, y);
                }
                for (int k = segTo; k >= segFrom; k--) {
                    int c = r.filled[k];
                    band.lineTo(left + c, yToPx(r.min[c], yMin, yMax, top, bottom));
                }
                band.close();
            }
            j++;
        }
        canvas.drawPath(band, paint);

        // Linea de medias uniendo columnas consecutivas con datos,
        // aunque haya columnas vacias entre medias (historico horario
        // en rango semana, muestras escasas...). Punto solo si la
        // muestra esta aislada de verdad por huecos reales.
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(s.color);
        paint.setStrokeWidth(2 * density);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        Path line = new Path();
        for (int k = 0; k < r.filledCount; k++) {
            int c = r.filled[k];
            float x = left + c;
            float y = yToPx(r.mean[c], yMin, yMax, top, bottom);
            if (ChartLogic.joinsPrevious(r, k)) {
                line.lineTo(x, y);
            } else {
                line.moveTo(x, y);
                boolean isolated = k + 1 >= r.filledCount
                        || !ChartLogic.joinsPrevious(r, k + 1);
                if (isolated) {
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(x, y, 2.5f * density, paint);
                    paint.setStyle(Paint.Style.STROKE);
                }
            }
        }
        canvas.drawPath(line, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawXAxis(Canvas canvas, float left, float right, float top,
                           float bottom, float density) {
        double span = viewEnd - viewStart;
        double step = niceTimeStep(span / 5);
        paint.setTextSize(11 * density);
        // Marcas alineadas a hora/dia local: se parte del inicio local
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis((long) viewStart * 60000L);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        if (step >= 1440) {
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
            cal.set(java.util.Calendar.MINUTE, 0);
        } else if (step >= 60) {
            cal.set(java.util.Calendar.MINUTE, 0);
        } else {
            cal.set(java.util.Calendar.MINUTE,
                    (cal.get(java.util.Calendar.MINUTE) / (int) step) * (int) step);
        }
        SimpleDateFormat fmt = new SimpleDateFormat(
                span <= 2880 ? "HH:mm" : span <= 60 * 24 * 40 ? "dd/MM" : "MMM yy",
                new Locale("es", "ES"));
        long t = cal.getTimeInMillis() / 60000;
        int guard = 0;
        while (t <= viewEnd && guard++ < 40) {
            if (t >= viewStart) {
                float x = (float) (left + (right - left) * (t - viewStart) / span);
                paint.setColor(Color.argb(45, 100, 149, 237));
                paint.setStrokeWidth(1);
                canvas.drawLine(x, top, x, bottom, paint);
                paint.setColor(Color.rgb(165, 182, 210));
                String lab = fmt.format(new Date(t * 60000L));
                float lx = Math.max(left, Math.min(x - paint.measureText(lab) / 2,
                        right - paint.measureText(lab)));
                canvas.drawText(lab, lx, bottom + 20 * density, paint);
            }
            // Avanzar en hora local para que las marcas caigan en horas
            // redondas tambien tras un cambio de horario
            cal.setTimeInMillis(t * 60000L);
            if (step >= 1440) cal.add(java.util.Calendar.DAY_OF_YEAR, (int) (step / 1440));
            else cal.add(java.util.Calendar.MINUTE, (int) step);
            long next = cal.getTimeInMillis() / 60000;
            if (next <= t) next = t + (long) step;
            t = next;
        }
        paint.setColor(Color.argb(90, 100, 149, 237));
        canvas.drawLine(left, bottom, right, bottom, paint);
    }

    private float yToPx(double v, float yMin, float yMax, float top, float bottom) {
        return (float) (bottom - (bottom - top) * (v - yMin) / (yMax - yMin));
    }

    private static double niceStep(double raw) {
        double mag = Math.pow(10, Math.floor(Math.log10(raw)));
        double norm = raw / mag;
        if (norm < 1.5) return mag;
        if (norm < 3.5) return 2 * mag;
        if (norm < 7.5) return 5 * mag;
        return 10 * mag;
    }

    private static double niceTimeStep(double rawMin) {
        double[] steps = {5, 10, 15, 30, 60, 120, 180, 360, 720, 1440,
                2880, 10080, 20160, 43200, 129600, 525600};
        for (double s : steps) if (rawMin <= s) return s;
        return 525600;
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private String fmt(double v, double step) {
        if (step >= 1) return String.valueOf(Math.round(v));
        return String.format(Locale.ROOT, "%.1f", v).replace('.', ',');
    }

    private void notifyStats() {
        if (listener == null) return;
        String statsKey = windowKey(0);
        if (statsKey.equals(cachedStatsKey)
                && cachedStats != null) {
            listener.onViewChanged(cachedStats);
            return;
        }
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat f = new SimpleDateFormat("dd/MM/yyyy HH:mm", new Locale("es", "ES"));
        sb.append(HistoryUi.viewerStatsRangeText(
                f.format(new Date((long) viewStart * 60000L)),
                f.format(new Date((long) viewEnd * 60000L))));
        for (Series s : series) {
            int from = lowerBound(s, viewStart);
            int to = upperBound(s, viewEnd);
            float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
            double sum = 0;
            int cnt = 0;
            for (int i = from; i < to; i++) {
                float v = s.values[i];
                if (Float.isNaN(v)) continue;
                if (v < min) min = v;
                if (v > max) max = v;
                sum += v;
                cnt++;
            }
            sb.append('\n').append(HistoryUi.viewerStatsSensorText(
                    s.label, cnt > 0, min, max,
                    cnt > 0 ? sum / cnt : 0, s.unit, cnt));
        }
        cachedStats = sb.toString();
        cachedStatsKey = statsKey;
        listener.onViewChanged(cachedStats);
    }

}
