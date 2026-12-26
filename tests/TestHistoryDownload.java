import es.bar218hg.estacion.Archive;
import es.bar218hg.estacion.ChartLogic;
import es.bar218hg.estacion.History;
import es.bar218hg.estacion.HistoryDownloadLogic;
import es.bar218hg.estacion.HistoryGuard;
import es.bar218hg.estacion.HistoryRequestLogic;
import es.bar218hg.estacion.HistoryUi;
import es.bar218hg.estacion.Protocol;
import java.io.File;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Reproduccion de una captura de ejemplo:
 * Interior, Exterior, Dormitorio y presion cortados a la vez,
 * hueco aproximado 06:00-17:00 y solo 23 datos nuevos. La forma
 * encaja con recibir solo la ultima trama de cada serie (T/H 5 h,
 * presion 8 h) y darla por buena al vencer el timeout.
 */
public class TestHistoryDownload {
    static void check(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    static byte[] thFrame(int dataType, int startHour, int sequence,
                          float temp, int hum) {
        byte[] b = new byte[18];
        b[0] = (byte) dataType;
        b[1] = (byte) startHour;
        int t = Math.round(temp * 10);
        for (int k = 0; k < 5; k++) {
            b[2 + k * 3] = (byte) (t & 0xFF);
            b[3 + k * 3] = (byte) ((t >> 8) & 0xFF);
            b[4 + k * 3] = (byte) hum;
        }
        b[17] = (byte) sequence;
        return b;
    }

    static byte[] pressureFrame(int startHour, int sequence, float p) {
        byte[] b = new byte[19];
        b[0] = 1;
        b[1] = (byte) startHour;
        int v = Math.round(p * 10);
        for (int k = 0; k < 8; k++) {
            b[2 + k * 2] = (byte) (v & 0xFF);
            b[3 + k * 2] = (byte) ((v >> 8) & 0xFF);
        }
        b[18] = (byte) sequence;
        return b;
    }

    // Rafaga real: sequence_number fijo (indice actual del anillo)
    // y start_hour decreciente. La v3.4 lo trato al reves y solo
    // acepto 1 de 34 tramas.
    static void feedAllTh(History.Assembler a, int dataType, float temp) {
        for (int j = 0; j < 34; j++) {
            int start = ((100 - 5 * j) % 168 + 168) % 168;
            a.onFrame(thFrame(dataType, start, 100, temp, 50));
        }
    }

    static void feedAllPressure(History.Assembler a) {
        for (int j = 0; j < 21; j++) {
            int start = ((100 - 8 * j) % 168 + 168) % 168;
            a.onFrame(pressureFrame(start, 100, 951.0f));
        }
    }

    static int segments(long[] t, float[] v, double start, double end) {
        ChartLogic.Columns r = ChartLogic.columnize(
                t, v, 0, t.length, start, end, 600);
        int seg = 0;
        for (int j = 0; j < r.filledCount; j++) {
            if (!ChartLogic.joinsPrevious(r, j)) seg++;
        }
        return seg;
    }

    public static void main(String[] args) throws Exception {
        ZoneId mad = ZoneId.of("Europe/Paris");
        long downloadMs = ZonedDateTime.of(2026, 12, 14, 20, 57, 0, 0,
                mad).toInstant().toEpochMilli();
        long[] allT = Archive.historyEpochMinutes(downloadMs, mad, 168);
        long at06 = ZonedDateTime.of(2026, 12, 14, 6, 0, 0, 0, mad)
                .toEpochSecond() / 60;
        long at17 = at06 + 11 * 60;
        long at20 = at06 + 14 * 60;
        check(allT[167] == at20, "ancla: posicion 167 = 14/12 20:00");

        // Solo la ultima trama T/H: recibidas 16:00-20:00, con la
        // de las 16:00 centinela => validas 17:00-20:00, como la
        // captura (14 muestras en el dia con la manana hasta 06:00).
        History.Assembler partial = new History.Assembler(0, true);
        byte[] latest = thFrame(0, 100, 100, 21.0f, 42);
        latest[14] = (byte) 0xFF; latest[15] = 0x7F; latest[16] = 127;
        check("th".equals(partial.onFrame(latest)), "ultima trama T/H entra");
        check(partial.receivedThCount() == 5 && partial.countThHours() == 4,
                "parcial T/H: 5 horas recibidas, 4 validas (17-20)");
        check(partial.firstReceivedTh() == 163
                        && allT[partial.firstReceivedTh()] == at17 - 60,
                "parcial T/H: rango recibido desde las 16:00");
        check(!partial.thComplete() && !partial.complete(null)
                        && partial.missingThFrames() == 33,
                "parcial T/H: NO completo, faltan 33 tramas");
        check(HistoryDownloadLogic.shouldRetry(false, 1, true)
                        && HistoryDownloadLogic.shouldRetry(false, 2, true)
                        && !HistoryDownloadLogic.shouldRetry(false, 3, true)
                        && !HistoryDownloadLogic.shouldRetry(true, 1, true)
                        && !HistoryDownloadLogic.shouldRetry(false, 1, false),
                "reintento: hasta 3 intentos si falta y hay conexion");
        check(!HistoryDownloadLogic.mayAutoDisconnect(true, false)
                        && !HistoryDownloadLogic.mayAutoDisconnect(false, true)
                        && HistoryDownloadLogic.mayAutoDisconnect(false, false),
                "incompleto o fallido: no desconectar por ahorro");

        // Solo la ultima trama de presion: 13:00-20:00 (8 h). Por
        // eso presion reanuda antes que T/H en la captura.
        partial.onFrame(pressureFrame(100, 100, 951.0f));
        check(partial.receivedPressureCount() == 8
                        && allT[partial.firstReceivedPressure()] == at17 - 4 * 60
                        && !partial.pressureComplete(null),
                "parcial presion: 8 horas recibidas desde las 13:00, incompleta");

        // Reintento conservando el acumulador: duplicada la ultima
        // y llegando las que faltaban, se completa sin perder nada.
        check("duplicate".equals(partial.onFrame(latest)),
                "reintento: la trama repetida es duplicada");
        feedAllTh(partial, 0, 20.0f);
        feedAllPressure(partial);
        check(partial.thComplete() && partial.pressureComplete(null)
                        && partial.complete(null)
                        && partial.receivedThCount() == 168
                        && partial.receivedPressureCount() == 168,
                "reintento: acumulador conservado y descarga completa");
        check(partial.temp[167] == 21.0f,
                "reintento: el primer valor recibido sigue ganando");

        // Semana/dia exactos de la captura en el grafico: manana
        // hasta 06:00 + tramo 17:00-20:00 = 14 muestras, 2 segmentos.
        long dayStart = ZonedDateTime.of(2026, 12, 13, 20, 30, 0, 0, mad)
                .toEpochSecond() / 60;
        long[] t = new long[14];
        float[] v = new float[14];
        int idx = 0;
        for (int h = 0; h < 10; h++) { t[idx] = dayStart + 30 + h * 60L; v[idx++] = 21; }
        for (int h = 0; h < 4; h++) { t[idx] = at17 + h * 60L; v[idx++] = 20; }
        check(t[9] == at06 && t[10] == at17 && t[13] == at20,
                "captura: 21:00-06:00 y 17:00-20:00, 14 muestras");
        check(segments(t, v, dayStart, dayStart + 1440) == 2,
                "captura: hueco real 06-17 se ve como hueco, 2 segmentos");

        // Archivo: manana guardada + parcial de la noche deja el
        // hueco; la descarga completa del reintento lo rellena,
        // respetando un conflicto y completando un centinela.
        File dir = new File(args[0]);
        dir.mkdirs();
        Archive ar = new Archive(dir);
        long[] morningT = new long[10];
        int[] morningA = new int[10];
        int[] morningB = new int[10];
        for (int i = 0; i < 10; i++) {
            morningT[i] = t[i]; morningA[i] = 210; morningB[i] = 42;
        }
        ar.merge(0, morningT, morningA, morningB, true, false);
        // Conflicto previo a las 10:00 y centinela a las 11:00.
        ar.merge(0, new long[]{at06 + 240}, new int[]{199},
                new int[]{40}, true, false);
        ar.merge(0, new long[]{at06 + 300},
                new int[]{Archive.NO_TEMP}, new int[]{Archive.NO_HUM},
                true, false);
        // Fusion completa simulada (posiciones 07:00-20:00 a 20,0).
        long[] fillT = new long[14];
        int[] fillA = new int[14];
        int[] fillB = new int[14];
        for (int i = 0; i < 14; i++) {
            fillT[i] = at06 + 60 + i * 60L; fillA[i] = 200; fillB[i] = 50;
        }
        Archive.MergeResult r = ar.mergeWithReport(0, fillT, fillA, fillB,
                true, false);
        check(r.conflicts == 1 && r.completed == 1 && r.addedWithData == 12,
                "relleno: 12 huecos, 1 conflicto respetado, 1 centinela completado");
        Archive.Series s = ar.load(0);
        boolean gapFilled = true;
        for (long hour = at06; hour <= at20; hour += 60) {
            boolean found = false;
            for (int i = 0; i < s.n; i++) {
                if (s.tMin[i] == hour && s.a[i] != Archive.NO_TEMP) found = true;
            }
            if (!found) gapFilled = false;
        }
        check(gapFilled, "tras el reintento no queda hueco 06-20");

        // Corte por reloj perdido: solo descarta lo anterior a la
        // hora siguiente; no explica un hueco 06-17 si el corte fue
        // el 13/12 por la tarde.
        long cutoff = HistoryGuard.historyCutoffMinute(
                ZonedDateTime.of(2026, 12, 13, 16, 20, 0, 0, mad)
                        .toInstant().toEpochMilli());
        check(HistoryGuard.historyPositionAllowed(at06, cutoff)
                        && HistoryGuard.historyPositionAllowed(at17, cutoff),
                "corte del 13/12 no bloquea el 14/12 06-17");

        // Dormitorio sin datos al principio: centinelas
        // recibidos cuentan como recibidos, no como validos, y la
        // descarga puede estar completa aunque no haya temperatura.
        History.Assembler dor = new History.Assembler(
                Protocol.historyDataTypeTh(3), false);
        for (int j = 0; j < 34; j++) {
            int start = ((100 - 5 * j) % 168 + 168) % 168;
            byte[] f = thFrame(Protocol.historyDataTypeTh(3),
                    start, 100, 20.0f, 50);
            if (j > 0) {
                for (int k = 0; k < 5; k++) {
                    f[2 + k * 3] = (byte) 0xFF;
                    f[3 + k * 3] = 0x7F;
                    f[4 + k * 3] = 127;
                }
            }
            dor.onFrame(f);
        }
        check(dor.thComplete() && dor.receivedThCount() == 168
                        && dor.countThHours() == 5,
                "Dormitorio reparada: completa con centinelas antiguos");

        // Textos: incompleta nunca se disfraza de completa.
        check(HistoryUi.lastDownloadText("14/12 20:57", "Interior", 23,
                        "Interior").contains("INCOMPLETA"),
                "ultima descarga incompleta se dice incompleta");
        check(HistoryUi.incompleteText("Interior").contains("diagnóstico")
                        && HistoryUi.retryText("Interior", 2, 3, "x")
                                .contains("Reintentando"),
                "avisos de reintento/incompleta en espanol claro");

        // Peticion como la original y identidad real de trama.
        byte[] cmd = HistoryRequestLogic.command(16);
        check(cmd.length == 3 && (cmd[0] & 0xFF) == 0x81
                && cmd[1] == 16 && (cmd[2] & 0xFF) == 0xFF
                && HistoryRequestLogic.WAIT_AFTER_CCCD_MS == 2000
                && HistoryRequestLogic.PLAN.length == 6,
                "peticion original: aislar, CCCD, 2 s, [81 tipo FF]");
        check(HistoryRequestLogic.sameFrame(100, 100, 100, 100)
                && !HistoryRequestLogic.sameFrame(95, 100, 100, 100),
                "identidad trama: start_hour, no sequence repetida");

        // v4.3: recibido no es guardado.
        check(HistoryDownloadLogic.completeAndSaved(true, true)
                && !HistoryDownloadLogic.completeAndSaved(true, false)
                && !HistoryDownloadLogic.completeAndSaved(false, true),
                "v4.3: completa solo si llego y se guardo");
        check(HistoryDownloadLogic.queueComplete(false, false, false, true)
                && !HistoryDownloadLogic.queueComplete(false, false, true, true)
                && !HistoryDownloadLogic.queueComplete(false, true, false, true)
                && !HistoryDownloadLogic.queueComplete(true, false, false, true)
                && !HistoryDownloadLogic.queueComplete(false, false, false, false),
                "v4.3: cola completa solo sin fallos ni sin guardar");

        // v4.5 REGRESION + SIMULACION COMPLETA (diagnóstico sintético): Interior T/H llego entero (34/34,
        // seq=70, start_hour descendentes) pero pedir presion y
        // despues Exterior y Dormitorio devolvia «ya hay una
        // peticion en curso». Se simula la cola entera de principio
        // a fin con tramas como las del diagnostico: cada peticion
        // se escribe, llega su rafaga completa y la siguiente debe
        // poder pedirse sin restaurar en vivo entre canales.
        HistoryRequestLogic.Gate gate = new HistoryRequestLogic.Gate();
        check(!gate.begin(0, true),
                "v4.5: historico espera a sincronizar la hora");
        // Interior T/H (data_type 0), seq=70 como en el diagnostico.
        History.Assembler simIn = new History.Assembler(0, true);
        check(gate.begin(0, false) && !gate.begin(1, false),
                "v4.5: segunda peticion bloqueada solo hasta escribir");
        check(!gate.writeFinished(true, false)
                        && gate.pendingDataType() < 0 && gate.modeActive(),
                "v4.5: comando escrito libera la peticion, no la cola");
        check(!gate.syncAllowed(false),
                "v4.5: la hora sigue excluida durante la cola");
        for (int j = 0; j < 34; j++) {
            int start = ((70 - 5 * j) % 168 + 168) % 168;
            simIn.onFrame(thFrame(0, start, 70, 21.0f, 45));
        }
        check(simIn.thComplete() && simIn.receivedThCount() == 168,
                "simulacion: Interior T/H 34/34, 168/168 horas");
        // Presion (data_type 1): el punto exacto del fallo.
        check(gate.begin(Protocol.HISTORY_DATA_TYPE_PRESSURE, false),
                "v4.5: tras Interior T/H se puede pedir la presion");
        check(!gate.writeFinished(true, false),
                "v4.5: comando de presion escrito");
        for (int j = 0; j < 21; j++) {
            int start = ((70 - 8 * j) % 168 + 168) % 168;
            simIn.onFrame(pressureFrame(start, 70, 951.0f));
        }
        check(simIn.complete(null) && simIn.receivedPressureCount() == 168,
                "simulacion: Interior completo con presion 168/168");
        // Exterior (16) y Dormitorio (17), misma cola.
        int[] simChannels = {16, 17};
        String[] simNames = {"Exterior", "Dormitorio"};
        for (int c = 0; c < simChannels.length; c++) {
            History.Assembler sim = new History.Assembler(
                    simChannels[c], false);
            check(gate.begin(simChannels[c], false),
                    "v4.5: la cola avanza a " + simNames[c]);
            check(!gate.writeFinished(true, false),
                    "v4.5: comando de " + simNames[c] + " escrito");
            for (int j = 0; j < 34; j++) {
                int start = ((70 - 5 * j) % 168 + 168) % 168;
                sim.onFrame(thFrame(simChannels[c], start, 70,
                        10.0f + c, 60));
            }
            check(sim.thComplete() && sim.receivedThCount() == 168,
                    "simulacion: " + simNames[c] + " 34/34, 168/168");
        }
        gate.reset();
        check(gate.syncAllowed(false) && !gate.modeActive(),
                "v4.5: al terminar la cola la hora ya puede sincronizar");
        // Fallo de escritura: un respaldo y, si tambien falla,
        // la peticion se libera para el reintento.
        check(gate.begin(0, false) && gate.writeFinished(false, false)
                        && gate.pendingDataType() == 0
                        && !gate.writeFinished(false, true)
                        && gate.pendingDataType() < 0
                        && gate.begin(0, false),
                "v4.5: respaldo unico y reintento posible tras fallar");
        gate.reset();

        // ===== v4.6 gate token / cruce de hora / reintentos =====
        {
            HistoryRequestLogic.Gate g = new HistoryRequestLogic.Gate();
            long tok1 = g.beginToken(0, false);
            g.invalidatePending();
            long tok2 = g.beginToken(3, false);
            check(tok1 > 0 && tok2 > tok1
                    && !g.writeFinished(tok1, false, false)
                    && g.pendingDataType() == 3
                    && g.isCurrent(tok2),
                    "v4.6 callback viejo no libera peticion nueva");
            check(!g.writeFinished(tok2, true, true)
                    && g.pendingDataType() < 0,
                    "v4.6 token actual si libera");

            // Cola cruzando la hora: epoca nueva reinicia acumulador
            History.Assembler asm = new History.Assembler(0, true);
            long h0 = 1700000000000L / 3600000L * 3600000L;
            asm.onFrame(thFrame(0, 100, 70, 20f, 50), h0 + 3590000L);
            check(asm.framesTh == 1 && asm.thAnchorMs == h0 + 3590000L,
                    "v4.6 ancla por canal/epoca recibida");
            asm.onFrame(thFrame(0, 101, 71, 21f, 51), h0 + 3610000L);
            check(asm.framesRestarted == 1 && asm.thSequence == 71
                    && asm.framesTh == 1
                    && asm.thAnchorMs == h0 + 3610000L,
                    "v4.6 sequence nueva tras hora reinicia, no envenena");
            String late = asm.onFrame(thFrame(0, 100, 70, 20f, 50),
                    h0 + 3620000L);
            check("invalid".equals(late) && asm.framesTh == 1,
                    "v4.6 trama tardia vieja no mezcla ni rearman");
            // Reintentos sin escribir no queman: shouldRetry con
            // intento no incrementado sigue permitiendo reintento.
            check(HistoryDownloadLogic.shouldRetry(false, 1, true),
                    "v4.6 reintento sin escribir no quema intentos");

            // v4.7 B1: reintentos sin escritura probada acotados
            check(HistoryDownloadLogic.unprovenRetryAllowed(0)
                    && HistoryDownloadLogic.unprovenRetryAllowed(
                            HistoryDownloadLogic.MAX_UNPROVEN_RETRIES - 1)
                    && !HistoryDownloadLogic.unprovenRetryAllowed(
                            HistoryDownloadLogic.MAX_UNPROVEN_RETRIES),
                    "v4.7 B1 reintento sin escritura acotado");
            check(HistoryDownloadLogic.queueWaitAllowed(0)
                    && !HistoryDownloadLogic.queueWaitAllowed(
                            HistoryDownloadLogic.MAX_QUEUE_WAITS),
                    "v4.7 B1 espera de cola acotada");
            // v4.7 B4: ancla = escritura del comando, no 1a trama
            History.Assembler a47 = new History.Assembler(0, true);
            long cmd47 = 1797289200000L; // instante de escritura
            a47.setCommandAnchor(0, cmd47);
            a47.onFrame(thFrame(0, 100, 100, 20f, 50),
                    cmd47 + 3600000L); // trama 1 h despues
            check(a47.thAnchorMs == cmd47,
                    "v4.7 B4 ancla a escritura, cruce de hora no +1h");
            // v4.7 A5: CSV v1 con no parseables/conflictos contado
            java.io.File csv47 = new java.io.File(
                    System.getProperty("java.io.tmpdir"),
                    "historico_canal0-v47.csv");
            java.nio.file.Files.write(csv47.toPath(),
                    ("# canal=0 descargado=1797289200000\n"
                            + "pos,temp,hum,presion\n"
                            + "0,20.0,50,1000.0\n"
                            + "1,basura,50,\n"
                            + "0,21.0,50,1000.0\n"
                            + "999,20,50,\n").getBytes("UTF-8"));
            History.Data d47 = History.loadFile(csv47, 0);
            check(d47 != null && d47.parseProblems >= 2
                    && d47.duplicateConflicts == 1,
                    "v4.7 A5 CSV no parseable/conflicto contado, no borrable");
            csv47.delete();
        }

        // ---- Auditoria seguridad v4.8 (M1/M3/B4) ----
        {
            java.util.Map<java.util.UUID, Integer> profile =
                    new java.util.HashMap<java.util.UUID, Integer>();
            for (java.util.UUID u : Protocol.REQUIRED_CHARS) {
                profile.put(u, 1);
            }
            check(Protocol.stationProfileOk(profile),
                    "M1 perfil completo una vez: ok");
            profile.put(Protocol.COMMAND, 2);
            check(!Protocol.stationProfileOk(profile),
                    "M3 UUID esencial duplicado: perfil rechazado");
            profile.put(Protocol.COMMAND, 1);
            profile.remove(Protocol.SETTINGS);
            check(!Protocol.stationProfileOk(profile)
                    && !Protocol.stationProfileOk(null),
                    "M1 perfil incompleto: rechazado");
            check(Protocol.isProprietary(Protocol.COMMAND)
                    && !Protocol.isProprietary(Protocol.BATTERY)
                    && !Protocol.isProprietary(null),
                    "M1 UUID propietario solo sufijo de la estacion");
            check(Protocol.hex(new byte[10000]).length() < 300,
                    "M2/M3 hex de trama enorme acotado");
            // CSV legado: Infinity/rangos/columnas/fecha absurda
            // cuentan problema y no entran como medida.
            java.io.File csv48 = new java.io.File(
                    System.getProperty("java.io.tmpdir"),
                    "historico_canal0-v48.csv");
            long now48 = System.currentTimeMillis();
            java.nio.file.Files.write(csv48.toPath(),
                    ("# canal=0 descargado=" + now48 + "\n"
                            + "pos,temp,hum,presion\n"
                            + "0,Infinity,50,1000.0\n"
                            + "1,20.0,150,1000.0\n"
                            + "2,20.0,50,99999\n"
                            + "3,20.0,50,1000.0,extra\n"
                            + "4,21.0,50,1001.0\n").getBytes("UTF-8"));
            History.Data d48 = History.loadFile(csv48, 0);
            check(d48 != null && d48.parseProblems >= 4
                    && Float.isNaN(d48.temp[0])
                    && Float.isNaN(d48.hum[1])
                    && Float.isNaN(d48.pressure[2])
                    && d48.temp[4] == 21.0f,
                    "B4 CSV Infinity/rangos/columnas contados, "
                            + "fila buena entra");
            java.nio.file.Files.write(csv48.toPath(),
                    ("# canal=0 descargado=99999999999999999\n"
                            + "pos,temp,hum,presion\n"
                            + "0,20.0,50,1000.0\n").getBytes("UTF-8"));
            History.Data d48b = History.loadFile(csv48, 0);
            check(d48b != null && d48b.parseProblems >= 1
                    && d48b.downloadedAt == 0,
                    "B4 CSV fecha absurda no se acepta");
            // Fichero enorme: problema sin cargarlo entero.
            java.io.FileOutputStream bigOut =
                    new java.io.FileOutputStream(csv48);
            byte[] chunk = new byte[65536];
            java.util.Arrays.fill(chunk, (byte) '9');
            for (int i = 0; i < 8; i++) bigOut.write(chunk);
            bigOut.close();
            History.Data d48c = History.loadFile(csv48, 0);
            check(d48c != null && d48c.parseProblems >= 1,
                    "B4 CSV enorme rechazado por tamano");
            csv48.delete();
        }


        // ---- v4.19: minimizar no corta la descarga ----
        // Simulación del flujo completo: arranca la cola (servicio
        // en primer plano en marcha), se minimiza (no desconecta),
        // la descarga sigue y termina (servicio parado), se vuelve
        // a primer plano y al minimizar ya sin descarga sí suelta
        // la estación como siempre. Cancelar también para el
        // servicio. Sin descarga, minimizar desconecta (ahorro).
        {
            boolean queue = true, channel = true;
            check(HistoryDownloadLogic.downloadServiceShouldRun(
                            queue, channel),
                    "v4.19 minimizar: servicio en marcha al descargar");
            check(!HistoryDownloadLogic.disconnectOnStop(
                            false, false, false, true, queue, channel),
                    "v4.19 minimizar: con descarga no desconecta");
            // Sigue en segundo plano canal a canal hasta terminar.
            channel = false;
            check(HistoryDownloadLogic.downloadServiceShouldRun(
                            queue, channel)
                            && !HistoryDownloadLogic.disconnectOnStop(
                                    false, false, false, true,
                                    queue, channel),
                    "v4.19 minimizar: entre canales sigue bajando");
            queue = false;
            check(!HistoryDownloadLogic.downloadServiceShouldRun(
                            queue, channel),
                    "v4.19 minimizar: al terminar se para el servicio");
            check(HistoryDownloadLogic.disconnectOnStop(
                            false, false, false, true, queue, channel),
                    "v4.19 minimizar: sin descarga suelta como siempre");
            check(!HistoryDownloadLogic.downloadServiceShouldRun(
                            false, false)
                            && HistoryDownloadLogic.disconnectOnStop(
                                    false, false, false, true,
                                    false, false),
                    "v4.19 minimizar: cancelar deja servicio parado");
            check(!HistoryDownloadLogic.disconnectOnStop(
                            true, false, false, true, false, false)
                            && !HistoryDownloadLogic.disconnectOnStop(
                                    false, true, false, true,
                                    false, false)
                            && !HistoryDownloadLogic.disconnectOnStop(
                                    false, false, true, true,
                                    false, false)
                            && !HistoryDownloadLogic.disconnectOnStop(
                                    false, false, false, false,
                                    false, false),
                    "v4.19 minimizar: selector/giro/mantener/sin "
                            + "conexion no desconectan al salir");
        }

        System.out.println("TestHistoryDownload OK");
    }
}
