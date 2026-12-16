import es.bar218hg.estacion.ChartLogic;

/** Tests sinteticos del visor v2.7: lineas que unen muestras y huecos. */
public class TestChart {
    static void check(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    static ChartLogic.Columns col(long[] t, float[] v, double start, double end, int cols) {
        return ChartLogic.columnize(t, v, 0, t.length, start, end, cols);
    }

    /** Cuenta segmentos: columnas llenas que no se unen a la anterior. */
    static int segments(ChartLogic.Columns r) {
        int seg = 0;
        for (int j = 0; j < r.filledCount; j++) {
            if (!ChartLogic.joinsPrevious(r, j)) seg++;
        }
        return seg;
    }

    public static void main(String[] args) {
        long t0 = 1000000L;

        // Historico horario en rango semana: 168 muestras, 300 columnas.
        // Antes: columnas vacias entre muestras -> puntos sueltos.
        {
            int n = 168;
            long[] t = new long[n];
            float[] v = new float[n];
            for (int i = 0; i < n; i++) { t[i] = t0 + i * 60L; v[i] = 20 + i % 5; }
            ChartLogic.Columns r = col(t, v, t0, t0 + 10080, 300);
            check(r.filledCount > 100 && r.filledCount < 300,
                    "semana horaria: hay columnas vacias entre muestras (" + r.filledCount + "/300 llenas)");
            check(segments(r) == 1,
                    "semana horaria: una sola linea continua, sin puntos sueltos");
        }

        // En vivo cada minuto en rango semana: continuo donde hubo conexion
        {
            int n = 10080;
            long[] t = new long[n];
            float[] v = new float[n];
            for (int i = 0; i < n; i++) { t[i] = t0 + i; v[i] = 20; }
            ChartLogic.Columns r = col(t, v, t0, t0 + 10080, 300);
            check(segments(r) == 1 && r.filledCount == 300,
                    "semana en vivo 1/min: linea continua en todas las columnas");
        }

        // Hueco real de 6 h en datos en vivo: la linea se interrumpe
        {
            int n = 600;
            long[] t = new long[n];
            float[] v = new float[n];
            for (int i = 0; i < n; i++) {
                t[i] = t0 + i + (i >= 300 ? 360 : 0);
                v[i] = 20;
            }
            ChartLogic.Columns r = col(t, v, t0, t0 + 1440, 300);
            check(segments(r) == 2, "hueco real de 6 h en vivo: dos segmentos, no se inventa");
        }

        // Una hora sin conexion entre muestras cada minuto: hueco
        {
            int n = 400;
            long[] t = new long[n];
            float[] v = new float[n];
            for (int i = 0; i < n; i++) {
                t[i] = t0 + i + (i >= 200 ? 60 : 0);
                v[i] = 20;
            }
            ChartLogic.Columns r = col(t, v, t0, t0 + 720, 300);
            check(segments(r) == 2,
                    "salto de 61 min rodeado de muestras cada minuto: hueco");
        }

        // Mezcla real: historico horario antiguo + en vivo reciente.
        // La parte horaria no debe romperse por la cadencia en vivo.
        {
            int hist = 100, live = 300;
            long[] t = new long[hist + live];
            float[] v = new float[hist + live];
            for (int i = 0; i < hist; i++) { t[i] = t0 + i * 60L; v[i] = 18; }
            long liveStart = t0 + hist * 60L;
            for (int i = 0; i < live; i++) { t[hist + i] = liveStart + i; v[hist + i] = 21; }
            ChartLogic.Columns r = col(t, v, t0, t0 + 10080, 300);
            check(segments(r) == 1,
                    "mezcla historico horario + en vivo: una sola linea");
        }

        // Historico con una hora perdida (salto de 120 min): hueco v4.6
        {
            int n = 100;
            long[] t = new long[n];
            float[] v = new float[n];
            for (int i = 0; i < n; i++) {
                t[i] = t0 + i * 60L + (i >= 50 ? 60 : 0);
                v[i] = 18;
            }
            ChartLogic.Columns r = col(t, v, t0, t0 + 10080, 300);
            check(segments(r) == 2, "historico con una hora perdida: hueco, no se inventa");
        }

        // Historico con 3 dias sin descargar: hueco, no se une
        {
            int n = 100;
            long[] t = new long[n];
            float[] v = new float[n];
            for (int i = 0; i < n; i++) {
                t[i] = t0 + i * 60L + (i >= 50 ? 3 * 1440 : 0);
                v[i] = 18;
            }
            ChartLogic.Columns r = col(t, v, t0, t0 + 20000, 300);
            check(segments(r) == 2, "tres dias sin datos: hueco interrumpido");
        }

        // NaN sueltos no cortan; NaN durante horas si
        {
            int n = 300;
            long[] t = new long[n];
            float[] v = new float[n];
            for (int i = 0; i < n; i++) { t[i] = t0 + i; v[i] = 20; }
            v[100] = Float.NaN;
            ChartLogic.Columns r = col(t, v, t0, t0 + 300, 300);
            check(segments(r) == 1, "un NaN suelto no corta la linea");
            for (int i = 100; i < 250; i++) v[i] = Float.NaN;
            r = col(t, v, t0, t0 + 300, 300);
            check(segments(r) == 2, "150 min de NaN cortan la linea");
        }

        // Banda min-max y media por columna al alejar
        {
            long[] t = {t0, t0 + 1, t0 + 2, t0 + 3};
            float[] v = {10, 20, 30, 40};
            ChartLogic.Columns r = col(t, v, t0, t0 + 4, 1);
            check(r.count[0] == 4 && r.min[0] == 10 && r.max[0] == 40
                    && r.mean[0] == 25.0,
                    "columna unica: min/max/media correctos");
        }

        // Umbral de hueco, casos limite
        check(!ChartLogic.isGap(60, 60, 60), "isGap: 60 entre horas no es hueco");
        check(ChartLogic.isGap(61, 1, 1), "isGap: 61 entre minutos es hueco");
        check(!ChartLogic.isGap(20, 1, 1), "isGap: 20 min en vivo se tolera");
        check(ChartLogic.isGap(181, 60, 60), "isGap: >3 h siempre hueco");
        check(ChartLogic.isGap(120, 60, 60), "isGap v4.6: 2 h entre horas es hueco");
        check(ChartLogic.isGap(180, 1, 1), "isGap: 3 h entre minutos es hueco");

        // Muestra aislada de verdad: un solo punto, sin linea inventada
        {
            long[] t = {t0};
            float[] v = {20};
            ChartLogic.Columns r = col(t, v, t0 - 720, t0 + 720, 300);
            check(r.filledCount == 1 && segments(r) == 1,
                    "muestra unica: un punto, nada mas");
        }

        // Captura de ejemplo: puntos por minuto antiguos + horario nuevo
        // con hueco comun 06:00-17:00. El tramo horario se une y el
        // hueco real corta; el tramo corto final no se oculta.
        {
            java.util.List<Long> tt = new java.util.ArrayList<Long>();
            java.util.List<Float> vv = new java.util.ArrayList<Float>();
            for (int i = 0; i < 120; i++) { tt.add(t0 + i); vv.add(21f); }
            for (int h = 2; h <= 6; h++) { tt.add(t0 + h * 60L); vv.add(20f); }
            for (int h = 17; h <= 20; h++) { tt.add(t0 + h * 60L); vv.add(20f); }
            long[] t = new long[tt.size()];
            float[] v = new float[vv.size()];
            for (int i = 0; i < t.length; i++) { t[i] = tt.get(i); v[i] = vv.get(i); }
            check(segments(col(t, v, t0, t0 + 1440, 600)) == 2,
                    "minutos antiguos + horario + hueco 06-17: dos segmentos");
        }

        // Presion 24 h con la misma regla: horario continuo se une,
        // hueco de 11 h corta.
        {
            long[] t = new long[14];
            float[] v = new float[14];
            for (int i = 0; i < 10; i++) { t[i] = t0 + i * 60L; v[i] = 951; }
            for (int i = 0; i < 4; i++) { t[10 + i] = t0 + (20 + i) * 60L; v[10 + i] = 951; }
            check(segments(col(t, v, t0, t0 + 1440, 600)) == 2,
                    "presion 24 h: hueco real corta, horario se une");
        }


        // v4.6 hueco no escala por vecino + bordes fuera de ventana
        {
            long[] t = {t0, t0 + 60, t0 + 210, t0 + 270};
            float[] v = {20f, 20f, 20f, 20f};
            check(ChartLogic.isGap(150, 60, 60),
                    "v4.6 hueco 150 min con vecino horario corta");
            check(!ChartLogic.isGap(60, 60, 60),
                    "v4.6 cadencia horaria se une");
            ChartLogic.Columns r = ChartLogic.columnize(
                    t, v, 0, t.length, t0 + 30, t0 + 240, 100);
            int inWindow = 0;
            for (int j = 0; j < r.filledCount; j++) {
                inWindow += r.count[r.filled[j]];
            }
            check(inWindow == 2,
                    "v4.6 bordes sin muestra fuera de ventana");
        }


        // v4.7 L5: Todo sigue a los datos si no se movio a mano
        check(ChartLogic.shouldReapplyRange(-1, false, true),
                "v4.7 L5 rango Todo reaplica con datos nuevos");
        check(!ChartLogic.shouldReapplyRange(-1, true, true),
                "v4.7 L5 Todo movido a mano se respeta");
        check(ChartLogic.shouldReapplyRange(1440, false, true)
                && !ChartLogic.shouldReapplyRange(1440, true, true),
                "v4.7 L5 Dia sigue/respeta ventana manual");

        System.out.println("TODOS LOS TESTS DE GRAFICA OK");
    }
}
