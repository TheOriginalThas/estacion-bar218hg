package es.bar218hg.estacion;

/**
 * Logica pura del visor (sin Android, para poder probarla con tests
 * sinteticos): resumen por columnas de pixeles y deteccion de huecos.
 *
 * v2.7: el fallo de «solo puntos» era que una columna de pixeles sin
 * muestras cortaba la linea. En rango semana (10080 min en ~300 px,
 * ~33 min por columna) el historico horario deja una columna vacia
 * entre muestra y muestra, y cada muestra se dibujaba como punto
 * suelto. Ahora las columnas con datos se unen con linea aunque haya
 * columnas vacias entre medias, siempre que entre las muestras no
 * haya un hueco real.
 *
 * Hueco real: se juzga con la cadencia local, porque el archivo mezcla
 * dos cadencias conocidas: en vivo cada minuto e historico cada hora.
 * Un salto de 60 min rodeado de saltos de 60 min es la cadencia
 * horaria normal y se une; un salto de 60 min rodeado de muestras
 * cada minuto es una hora sin conexion y corta la linea. Un salto
 * mayor de 180 min (3 h) corta siempre: ni el historico horario lo
 * explica (faltarian 2 horas seguidas), y no se inventa el tramo.
 */
public class ChartLogic {

    /** Resumen de una serie por columnas de pixeles. */
    public static class Columns {
        public int cols;
        public float[] min;
        public float[] max;
        public double[] mean;      // NaN si la columna no tiene muestras
        public int[] count;
        /** true si antes de esta columna hay un hueco real: la linea
         *  y la banda se interrumpen y esta columna empieza segmento. */
        public boolean[] breakBefore;
        /** Columnas con datos, en orden: indices para unir con linea. */
        public int[] filled;
        public int filledCount;
    }

    /**
     * ¿Es un hueco real el salto de deltaMin minutos entre dos muestras
     * validas consecutivas, dadas las cadencias vecinas prevDelta y
     * nextDelta (<=0 si no hay vecino)?
     */
    public static boolean isGap(long deltaMin, long prevDelta, long nextDelta) {
        if (deltaMin <= 20) return false;      // en vivo: 1 min, tolera 20
        if (deltaMin > 180) return true;       // >3 h: hueco siempre
        if (prevDelta <= 0 && nextDelta <= 0) {
            // Solo dos muestras: la cadencia horaria es 60 min;
            // 90 ya es hueco (v4.6, sin escalar por el vecino).
            return deltaMin > 90;
        }
        // v4.6: el hueco no escala con el vecino. Antes un salto
        // de 150 min rodeado de cadencia horaria se unia como si
        // no faltara nada. Tope fijo: cadencia horaria (60) con
        // margen hasta 90; en vivo (1 min) 21 ya es hueco.
        long neighbour = Math.max(prevDelta, nextDelta);
        long limit = Math.max(20, Math.min(90, neighbour * 3 / 2));
        return deltaMin > limit;
    }

    /**
     * Resume las muestras [from,to) en cols columnas sobre la ventana
     * [viewStart, viewEnd) en minutos epoch. Los NaN se saltan sin
     * cortar por si mismos: manda el tiempo entre muestras validas.
     */
    public static Columns columnize(long[] tMin, float[] values, int from, int to,
                                    double viewStart, double viewEnd, int cols) {
        Columns r = new Columns();
        r.cols = cols;
        r.min = new float[cols];
        r.max = new float[cols];
        r.mean = new double[cols];
        r.count = new int[cols];
        r.breakBefore = new boolean[cols];
        for (int c = 0; c < cols; c++) {
            r.min[c] = Float.MAX_VALUE;
            r.max[c] = -Float.MAX_VALUE;
            r.mean[c] = Double.NaN;
        }
        double span = Math.max(1, viewEnd - viewStart);

        // Indices de muestras validas y saltos entre ellas, para juzgar
        // cada salto con su cadencia vecina.
        int valid = 0;
        for (int i = from; i < to; i++) if (!Float.isNaN(values[i])) valid++;
        int[] idx = new int[valid];
        int m = 0;
        for (int i = from; i < to; i++) if (!Float.isNaN(values[i])) idx[m++] = i;

        for (int k = 0; k < valid; k++) {
            int i = idx[k];
            float v = values[i];
            // v4.6: muestra fuera de ventana no entra ni escala
            // pegada al borde.
            if (tMin[i] < viewStart || tMin[i] > viewEnd) continue;
            int c = (int) ((tMin[i] - viewStart) / span * cols);
            if (c < 0) c = 0;
            if (c >= cols) c = cols - 1;
            if (k > 0) {
                long delta = tMin[i] - tMin[idx[k - 1]];
                long prevDelta = k > 1 ? tMin[idx[k - 1]] - tMin[idx[k - 2]] : 0;
                long nextDelta = k + 1 < valid ? tMin[idx[k + 1]] - tMin[i] : 0;
                if (isGap(delta, prevDelta, nextDelta)) {
                    // El hueco corta antes de esta muestra. Si la
                    // columna ya tiene muestras de antes del hueco
                    // (zoom muy alejado), el corte se marca en la
                    // siguiente columna con datos tras esta: a esa
                    // resolucion no se puede partir un pixel.
                    if (r.count[c] == 0) r.breakBefore[c] = true;
                    else if (c + 1 < cols) r.breakBefore[c + 1] = true;
                }
            }
            if (v < r.min[c]) r.min[c] = v;
            if (v > r.max[c]) r.max[c] = v;
            if (Double.isNaN(r.mean[c])) r.mean[c] = v;
            else r.mean[c] += v;
            r.count[c]++;
        }
        int filled = 0;
        for (int c = 0; c < cols; c++) {
            if (r.count[c] > 0) {
                r.mean[c] /= r.count[c];
                filled++;
            }
        }
        r.filled = new int[filled];
        r.filledCount = filled;
        int f = 0;
        for (int c = 0; c < cols; c++) if (r.count[c] > 0) r.filled[f++] = c;
        return r;
    }

    /**
     * ¿Se unen con linea las columnas llenas numero j-1 y j de la
     * lista filled? Solo si entre medias no hay marca de hueco real.
     * Las columnas vacias entre medias NO cortan (ese era el fallo).
     */
    /**
     * ¿Reaplicar el rango al llegar datos nuevos? (v4.7, L5)
     * «Todo» (rangeMinutes<=0) tambien sigue a los datos si el
     * usuario no ha movido la ventana a mano; antes quedaba
     * congelado en el primer setData.
     */
    public static boolean shouldReapplyRange(double rangeMinutes,
                                             boolean userMovedWindow,
                                             boolean windowSet) {
        return !windowSet || !userMovedWindow;
    }

    public static boolean joinsPrevious(Columns r, int j) {
        if (j <= 0 || j >= r.filledCount) return false;
        int from = r.filled[j - 1];
        int to = r.filled[j];
        for (int c = from + 1; c <= to; c++) {
            if (r.breakBefore[c]) return false;
        }
        return true;
    }
}
