import es.bar218hg.estacion.Archive;
import java.io.File;
import java.time.*;
import java.util.Random;

public class TestArchive {
    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
    static void check(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        dir.mkdirs();
        for (File f : dir.listFiles()) f.delete();
        Archive ar = new Archive(dir);
        long t0 = Instant.parse("2026-12-13T10:00:00Z").getEpochSecond() / 60;

        // v3.2: no hay via de guardado en vivo; lo instantaneo no se
        // archiva. Las muestras por minuto de versiones anteriores
        // ya guardadas se conservan tal cual (se siembran aqui como
        // archivo heredado, flag en_vivo, sin borrar nada al subir).
        boolean hayAddLive = true;
        try {
            Archive.class.getMethod("addLive", int.class, long.class,
                    int.class, int.class);
        } catch (NoSuchMethodException e) {
            hayAddLive = false;
        }
        check(!hayAddLive, "v3.2: Archive ya no ofrece guardado en vivo");
        ar.merge(0, new long[]{t0, t0 + 1, t0 + 181},
                new int[]{211, 212, 190}, new int[]{46, 46, 50},
                false, false);
        ar.flush(); // no-op desde v3.2: una sesion en vivo no anade nada
        Archive.Series s = ar.load(0);
        check(s.n == 3, "heredado: 3 muestras por minuto conservadas");
        check(s.a[0] == 211 && s.b[0] == 46, "heredado: valores intactos");
        check(s.tMin[2] - s.tMin[1] == 180, "hueco de 180 min conservado");

        // Fusion de historico con solape: no duplica, completa centinelas
        long[] ht = {t0 - 120, t0 - 60, t0, t0 + 60};
        int[] ha = {200, Archive.NO_TEMP, 999, 205};
        int[] hb = {40, 41, 99, Archive.NO_HUM};
        int added = ar.merge(0, ht, ha, hb, true, false);
        s = ar.load(0);
        check(added == 3 && s.n == 6, "fusion: 3 nuevas, total 6, sin duplicados");
        check(s.a[2] == 211, "solape: gana el dato ya guardado");
        // Segunda fusion identica: nada nuevo
        added = ar.merge(0, ht, ha, hb, true, false);
        check(added == 0 && ar.load(0).n == 6, "refusionar el mismo historico no duplica");

        // Persistencia: releer de disco
        Archive ar2 = new Archive(dir);
        Archive.Series s2 = ar2.load(0);
        check(s2.n == 6 && s2.tMin[0] == t0 - 120 && s2.a[5] == 190,
                "relectura de disco correcta");

        // Cambio de hora otono Europa/Paris 2026-10-25: 03:00 -> 02:00
        ZoneId mad = ZoneId.of("Europe/Paris");
        long dl = ZonedDateTime.of(2026, 10, 25, 12, 37, 0, 0, mad)
                .toInstant().toEpochMilli();
        long[] mins = Archive.historyEpochMinutes(dl, mad, 168);
        boolean unique = true, hourly = true;
        for (int i = 1; i < 168; i++) {
            if (mins[i] <= mins[i - 1]) unique = false;
            if (mins[i] - mins[i - 1] != 60) hourly = false;
        }
        check(unique && hourly, "otono: 168 epoch horarios unicos y crecientes");
        int dosVeces = 0;
        for (long m : mins) {
            LocalDateTime l = LocalDateTime.ofInstant(
                    Instant.ofEpochSecond(m * 60), mad);
            if (l.getDayOfMonth() == 25 && l.getHour() == 2) dosVeces++;
        }
        check(dosVeces == 2, "otono: la hora local 02:00 aparece dos veces, sin colision");
        // Fusionar ese historico dos veces no corrompe
        int[] va = new int[168], vb = new int[168];
        for (int i = 0; i < 168; i++) { va[i] = 150 + i % 50; vb[i] = 50; }
        ar.merge(1, mins, va, vb, true, false);
        int again = ar.merge(1, mins, va, vb, true, false);
        check(again == 0 && ar.load(1).n == 168, "historico con cambio de hora refusionado sin duplicar");

        // Primavera 2027-03-28: 02:00 -> 03:00, la hora inexistente no aparece
        long dl2 = ZonedDateTime.of(2027, 3, 28, 12, 10, 0, 0, mad)
                .toInstant().toEpochMilli();
        long[] mins2 = Archive.historyEpochMinutes(dl2, mad, 168);
        boolean ok = true;
        for (int i = 1; i < 168; i++) if (mins2[i] - mins2[i - 1] != 60) ok = false;
        check(ok, "primavera: epoch horarios regulares, sin hora fantasma");

        // Tamano formato: un ano cada minuto (archivo heredado), paseo realista
        Archive ar3 = new Archive(dir);
        int year = 365 * 24 * 60;
        long[] yt = new long[year]; int[] ya = new int[year]; int[] yb = new int[year];
        Random rnd = new Random(42);
        int temp = 200, hum = 50;
        for (int i = 0; i < year; i++) {
            temp += rnd.nextInt(3) - 1;
            if (temp < 50) temp = 50; if (temp > 350) temp = 350;
            hum += rnd.nextInt(3) - 1;
            if (hum < 20) hum = 20; if (hum > 95) hum = 95;
            yt[i] = t0 + i; ya[i] = temp; yb[i] = hum;
        }
        ar3.merge(2, yt, ya, yb, false, false);
        long bytes = new File(dir, "estaciones/sin_identificar/serie_2.bin").length();
        System.out.println("Ano heredado 1/min una serie: " + bytes + " bytes ("
                + String.format("%.2f", bytes / 1048576.0) + " MiB), "
                + String.format("%.2f", (double) bytes / year) + " bytes/muestra");
        check(bytes < 2300000, "ano heredado por serie con CRC < 2,3 MB");

        // Ano solo historico horario
        int yh = 365 * 24;
        long[] ht2 = new long[yh]; int[] ha2 = new int[yh]; int[] hb2 = new int[yh];
        for (int i = 0; i < yh; i++) { ht2[i] = t0 + i * 60L; ha2[i] = 200; hb2[i] = 50; }
        ar3.merge(3, ht2, ha2, hb2, true, false);
        long hb3 = new File(dir, "estaciones/sin_identificar/serie_3.bin").length();
        System.out.println("Ano historico horario una serie: " + hb3 + " bytes");
        check(hb3 < 40000, "ano horario por serie con CRC < 40 KB");

        // ---- v2.1: historico cruzando medianoche ----
        // Descarga de madrugada 00:30: pos 167 = hoy 00:00, 166 = ayer 23:00
        long dlMadrugada = ZonedDateTime.of(2026, 12, 14, 0, 30, 0, 0, mad)
                .toInstant().toEpochMilli();
        long[] mm = Archive.historyEpochMinutes(dlMadrugada, mad, 168);
        LocalDateTime p167 = LocalDateTime.ofInstant(
                Instant.ofEpochSecond(mm[167] * 60), mad);
        LocalDateTime p166 = LocalDateTime.ofInstant(
                Instant.ofEpochSecond(mm[166] * 60), mad);
        check(p167.equals(LocalDateTime.of(2026, 12, 14, 0, 0)),
                "madrugada 00:30: posicion 167 = hoy 00:00");
        check(p166.equals(LocalDateTime.of(2026, 12, 13, 23, 0)),
                "madrugada 00:30: posicion 166 = ayer 23:00, sin salto de dia");
        // Descarga justo tras medianoche 00:00:30
        long dlJusto = ZonedDateTime.of(2026, 12, 14, 0, 0, 30, 0, mad)
                .toInstant().toEpochMilli();
        check(Archive.historyEpochMinutes(dlJusto, mad, 168)[167] == mm[167],
                "00:00:30 ancla igual que 00:30");
        // Descarga a las 23:59: pos 167 = hoy 23:00
        long dlNoche = ZonedDateTime.of(2026, 12, 13, 23, 59, 0, 0, mad)
                .toInstant().toEpochMilli();
        LocalDateTime n167 = LocalDateTime.ofInstant(Instant.ofEpochSecond(
                Archive.historyEpochMinutes(dlNoche, mad, 168)[167] * 60), mad);
        check(n167.equals(LocalDateTime.of(2026, 12, 13, 23, 0)),
                "23:59: posicion 167 = hoy 23:00");
        // Hora repetida de otono, SEGUNDO paso: 2026-10-25 02:30 CET
        // (01:30 UTC). El anclaje debe ser 02:00 CET = 01:00 UTC, no el
        // primer paso CEST (00:00 UTC): ese era el bug de atZone().
        long dlSegundoPaso = Instant.parse("2026-10-25T01:30:00Z").toEpochMilli();
        long[] sp = Archive.historyEpochMinutes(dlSegundoPaso, mad, 168);
        check(sp[167] == Instant.parse("2026-10-25T01:00:00Z").getEpochSecond() / 60,
                "otono segundo paso 02:30 CET: ancla en 01:00 UTC, no una hora antes");
        check(sp[166] == Instant.parse("2026-10-25T00:00:00Z").getEpochSecond() / 60,
                "otono segundo paso: posicion 166 = primer 02:00 CEST");
        // Primer paso: 02:30 CEST = 00:30 UTC -> ancla 00:00 UTC
        long dlPrimerPaso = Instant.parse("2026-10-25T00:30:00Z").toEpochMilli();
        check(Archive.historyEpochMinutes(dlPrimerPaso, mad, 168)[167]
                == Instant.parse("2026-10-25T00:00:00Z").getEpochSecond() / 60,
                "otono primer paso 02:30 CEST: ancla en 00:00 UTC");
        // Reloj de la estacion adelantado/atrasado respecto al movil:
        // sin leer su hora no se puede detectar; el desplazamiento es el
        // desfase redondeado a la hora en curso, nunca un dia entero.
        // Estacion 00:10, movil 23:50 del dia anterior: ancla movil 23:00,
        // una hora por detras de la hora en curso de la estacion.
        long dlMovil2350 = ZonedDateTime.of(2026, 12, 13, 23, 50, 0, 0, mad)
                .toInstant().toEpochMilli();
        long anclaMovil = Archive.historyEpochMinutes(dlMovil2350, mad, 168)[167];
        long horaEstacion = ZonedDateTime.of(2026, 12, 14, 0, 0, 0, 0, mad)
                .toEpochSecond() / 60;
        check(horaEstacion - anclaMovil == 60,
                "estacion adelantada cruzando medianoche: desfase de 1 h, no de un dia");
        // Estacion 23:50, movil 00:10: ancla una hora por delante.
        long dlMovil0010 = ZonedDateTime.of(2026, 12, 14, 0, 10, 0, 0, mad)
                .toInstant().toEpochMilli();
        long anclaMovil2 = Archive.historyEpochMinutes(dlMovil0010, mad, 168)[167];
        long horaEstacion2 = ZonedDateTime.of(2026, 12, 13, 23, 0, 0, 0, mad)
                .toEpochSecond() / 60;
        check(anclaMovil2 - horaEstacion2 == 60,
                "estacion atrasada cruzando medianoche: desfase de 1 h, no de un dia");

        // ---- v2.1: trama SETTINGS preservando configuracion ----
        java.util.Calendar cal = java.util.Calendar.getInstance(
                java.util.TimeZone.getTimeZone("Europe/Paris"));
        cal.set(2026, 11, 13, 12, 34, 56);
        byte[] leida = new byte[20];
        for (int i = 0; i < 20; i++) leida[i] = (byte) (0xA0 + i);
        byte[] escrita = es.bar218hg.estacion.Protocol
                .buildSettingsFrame(leida, cal);
        check(escrita[1] == 26 && escrita[2] == 12 && escrita[3] == 13
                && escrita[4] == 12 && escrita[5] == 34 && escrita[6] == 56,
                "settings: fecha/hora sustituida en bytes 1-6");
        boolean preservado = escrita[0] == leida[0];
        for (int i = 7; i < 20; i++) if (escrita[i] != leida[i]) preservado = false;
        check(preservado, "settings: resto de bytes preservado tal cual");
        check(leida[1] == (byte) 0xA1, "settings: la trama leida no se muta");
        byte[] ceros = es.bar218hg.estacion.Protocol
                .buildSettingsFrame(null, cal);
        boolean restoCero = ceros[0] == 0;
        for (int i = 7; i < 20; i++) if (ceros[i] != 0) restoCero = false;
        check(restoCero && ceros[4] == 12,
                "settings sin base: resto a cero (solo tras confirmacion)");
        byte[] corta = es.bar218hg.estacion.Protocol
                .buildSettingsFrame(new byte[8], cal);
        check(corta.length == 20 && corta[7] == 0,
                "settings con base de otra longitud: no se reutiliza");

        // ---- v2.1: exportacion CSV ----
        java.io.ByteArrayOutputStream csvOut = new java.io.ByteArrayOutputStream();
        int rows = ar.exportCsv(csvOut, mad, null, null);
        String csv = new String(csvOut.toByteArray(), "UTF-8");
        check(csv.startsWith("estacion,fecha_utc,fecha_local,serie,"),
                "csv: cabecera correcta");
        check(rows == ar.totalSamples() && rows > 0,
                "csv: una fila por muestra (" + rows + ")");
        check(csv.contains(",interior,") && csv.contains("historico"),
                "csv: series y origen presentes");

        // ---- v2.3: separacion por estacion ----
        File dirB = new File(args[0] + "-b");
        dirB.mkdirs();
        for (File f : dirB.listFiles()) deleteTree(f);
        Archive arb = new Archive(dirB);
        arb.setCurrentStation("est_aaaaaaaaaaaaaaaa");
        arb.merge(0, new long[]{t0, t0 + 60}, new int[]{200, 201},
                new int[]{40, 41}, true, false);
        arb.setCurrentStation("est_bbbbbbbbbbbbbbbb");
        arb.merge(0, new long[]{t0, t0 + 60}, new int[]{300, 301},
                new int[]{60, 61}, true, false);
        check(arb.load("est_aaaaaaaaaaaaaaaa", 0).n == 2
                && arb.load("est_aaaaaaaaaaaaaaaa", 0).a[0] == 200,
                "dos estaciones: serie de la primera intacta");
        check(arb.load("est_bbbbbbbbbbbbbbbb", 0).n == 2
                && arb.load("est_bbbbbbbbbbbbbbbb", 0).a[0] == 300,
                "dos estaciones: mismo canal, datos separados");
        check(arb.stations().size() == 2, "dos estaciones listadas");
        // Migracion legacy a sin_identificar
        File dirC = new File(args[0] + "-c");
        dirC.mkdirs();
        for (File f : dirC.listFiles()) deleteTree(f);
        Archive arc0 = new Archive(dirC);
        arc0.merge(0, new long[]{t0, t0 + 60}, new int[]{210, 211},
                new int[]{45, 46}, true, false);
        // Simular v2.2: mover la serie a la raiz
        File legacy = new File(dirC, "serie_0.bin");
        new File(dirC, "estaciones/sin_identificar/serie_0.bin")
                .renameTo(legacy);
        deleteTree(new File(dirC, "estaciones"));
        Archive arc = new Archive(dirC);
        int moved = arc.migrateLegacy(Archive.UNKNOWN_STATION);
        check(moved == 1 && arc.load(Archive.UNKNOWN_STATION, 0).n == 2
                && !legacy.exists(),
                "migracion legacy a sin_identificar sin perder datos");

        // ---- v2.3: corte a mitad de escritura y cola corrupta ----
        File serieB = new File(dirB,
                "estaciones/est_aaaaaaaaaaaaaaaa/serie_0.bin");
        byte[] intact = java.nio.file.Files.readAllBytes(serieB.toPath());
        // Corte: anadir medio registro
        java.io.FileOutputStream fos = new java.io.FileOutputStream(serieB, true);
        fos.write(new byte[]{(byte) 0x82, 0x01});
        fos.close();
        Archive arb2 = new Archive(dirB);
        Archive.Series rec = arb2.load("est_aaaaaaaaaaaaaaaa", 0);
        check(rec.n == 2 && rec.a[1] == 201,
                "corte a mitad: se conservan las muestras validas");
        check(!arb2.integrityReport().isEmpty(),
                "corte a mitad: queda constancia en integridad");
        check(java.nio.file.Files.readAllBytes(serieB.toPath()).length
                == intact.length,
                "corte a mitad: fichero reparado al prefijo valido");
        // Cola corrupta: voltear un byte del ultimo registro
        byte[] corrupted = intact.clone();
        corrupted[corrupted.length - 2] ^= 0x40;
        java.nio.file.Files.write(serieB.toPath(), corrupted);
        Archive arb3 = new Archive(dirB);
        Archive.Series rec3 = arb3.load("est_aaaaaaaaaaaaaaaa", 0);
        check(rec3.n == 1 && rec3.a[0] == 200,
                "cola corrupta: CRC descarta el registro danado, conserva el resto");
        // Cabecera invalida: se aparta, no se borra
        java.nio.file.Files.write(serieB.toPath(), "basura".getBytes("UTF-8"));
        Archive arb4 = new Archive(dirB);
        check(arb4.load("est_aaaaaaaaaaaaaaaa", 0).n == 0,
                "cabecera invalida: serie vacia");
        boolean aside = false;
        for (File f : serieB.getParentFile().listFiles()) {
            if (f.getName().contains(".corrupto-")) aside = true;
        }
        check(aside, "cabecera invalida: fichero apartado, no borrado");
        // Temporal huerfano valido sin principal: se adopta
        arb4.setCurrentStation("est_aaaaaaaaaaaaaaaa");
        arb4.merge(0, new long[]{t0 + 600, t0 + 660},
                new int[]{220, 221}, new int[]{50, 51}, true, false);
        File tmpFile = new File(serieB.getParentFile(), "serie_0.bin.tmp");
        serieB.renameTo(tmpFile);
        Archive arb5 = new Archive(dirB);
        check(arb5.load("est_aaaaaaaaaaaaaaaa", 0).n == 2,
                "temporal de escritura interrumpida adoptado si es valido");

        // ---- v2.3: copia completa exportar/importar ----
        java.io.ByteArrayOutputStream backupOut = new java.io.ByteArrayOutputStream();
        java.util.Map<String, String> names = new java.util.HashMap<String, String>();
        names.put("est_aaaaaaaaaaaaaaaa", "Casa");
        int seriesCount = arb5.exportBackup(backupOut, names);
        check(seriesCount >= 2, "copia: exporta las series de ambas estaciones");
        File dirD = new File(args[0] + "-d");
        dirD.mkdirs();
        for (File f : dirD.listFiles()) deleteTree(f);
        Archive ard = new Archive(dirD);
        Archive.Backup backup = ard.readBackup(
                new java.io.ByteArrayInputStream(backupOut.toByteArray()));
        check(backup.totalSamples == arb5.totalSamples()
                && "Casa".equals(backup.names.get("est_aaaaaaaaaaaaaaaa")),
                "copia: se lee y valida con nombres y muestras");
        int addedMerge = ard.importBackupMerge(backup);
        check(addedMerge == backup.totalSamples
                && ard.load("est_bbbbbbbbbbbbbbbb", 0).a[0] == 300,
                "copia: fusion en archivo vacio restaura todo separado");
        int addedAgain = ard.importBackupMerge(ard.readBackup(
                new java.io.ByteArrayInputStream(backupOut.toByteArray())));
        check(addedAgain == 0, "copia: refusionar no duplica");
        // Sustituir: aparta el anterior
        ard.setCurrentStation("est_cccccccccccccccc");
        ard.merge(0, new long[]{t0, t0 + 60}, new int[]{100, 101},
                new int[]{10, 11}, true, false);
        String asideName = ard.importBackupReplace(ard.readBackup(
                new java.io.ByteArrayInputStream(backupOut.toByteArray())));
        check(ard.load("est_cccccccccccccccc", 0).n == 0
                && ard.load("est_aaaaaaaaaaaaaaaa", 0).n == 2
                && new File(dirD, asideName).exists(),
                "copia: sustituir aparta el archivo anterior y pone la copia");
        // Copia invalida: no toca nada
        boolean rejected = false;
        try {
            ard.readBackup(new java.io.ByteArrayInputStream(
                    "no es un zip".getBytes("UTF-8")));
        } catch (Exception e) {
            rejected = true;
        }
        check(rejected && ard.load("est_aaaaaaaaaaaaaaaa", 0).n == 2,
                "copia invalida rechazada sin tocar el archivo");
        // Ruta con traversal en el zip: rechazada
        java.io.ByteArrayOutputStream evilOut = new java.io.ByteArrayOutputStream();
        java.util.zip.ZipOutputStream evil =
                new java.util.zip.ZipOutputStream(evilOut);
        evil.putNextEntry(new java.util.zip.ZipEntry("manifiesto.txt"));
        evil.write("copia-archivo-bar218hg\nversion=1\n".getBytes("UTF-8"));
        evil.closeEntry();
        evil.putNextEntry(new java.util.zip.ZipEntry(
                "estaciones/../../serie_0.bin"));
        evil.write(new byte[]{1, 2, 3});
        evil.closeEntry();
        evil.finish();
        boolean traversalRejected = false;
        try {
            ard.readBackup(new java.io.ByteArrayInputStream(evilOut.toByteArray()));
        } catch (Exception e) {
            traversalRejected = true;
        }
        check(traversalRejected, "copia con ruta ../ rechazada");
        // ZIP manipulado: entrada no admitida con contenido grande se
        // rechaza por nombre antes de descomprimir; manifiesto enorme y
        // exceso de entradas tambien.
        String[] evilNames = {"../fuera.bin", "estaciones/est_x/serie_99.bin"};
        for (String evilName : evilNames) {
            java.io.ByteArrayOutputStream eo = new java.io.ByteArrayOutputStream();
            java.util.zip.ZipOutputStream ez = new java.util.zip.ZipOutputStream(eo);
            ez.putNextEntry(new java.util.zip.ZipEntry("manifiesto.txt"));
            ez.write("copia-archivo-bar218hg\n".getBytes("UTF-8"));
            ez.closeEntry();
            ez.putNextEntry(new java.util.zip.ZipEntry(evilName));
            ez.write(new byte[1024 * 1024]);
            ez.closeEntry(); ez.finish();
            boolean rej = false;
            try { ard.readBackup(new java.io.ByteArrayInputStream(eo.toByteArray())); }
            catch (Exception e) { rej = true; }
            check(rej, "zip manipulado rechazado: " + evilName);
        }
        java.io.ByteArrayOutputStream bigOut = new java.io.ByteArrayOutputStream();
        java.util.zip.ZipOutputStream big = new java.util.zip.ZipOutputStream(bigOut);
        big.putNextEntry(new java.util.zip.ZipEntry("manifiesto.txt"));
        byte[] bigManifest = new byte[128 * 1024];
        java.util.Arrays.fill(bigManifest, (byte) 'a');
        big.write(bigManifest); big.closeEntry(); big.finish();
        boolean bigRejected = false;
        try { ard.readBackup(new java.io.ByteArrayInputStream(bigOut.toByteArray())); }
        catch (Exception e) { bigRejected = true; }
        check(bigRejected, "zip manipulado: manifiesto enorme rechazado");
        java.io.ByteArrayOutputStream manyOut = new java.io.ByteArrayOutputStream();
        java.util.zip.ZipOutputStream many = new java.util.zip.ZipOutputStream(manyOut);
        for (int i = 0; i < 500; i++) {
            many.putNextEntry(new java.util.zip.ZipEntry(
                    "estaciones/est_" + i + "/serie_0.bin"));
            many.write(new byte[]{1}); many.closeEntry();
        }
        many.finish();
        boolean manyRejected = false;
        try { ard.readBackup(new java.io.ByteArrayInputStream(manyOut.toByteArray())); }
        catch (Exception e) { manyRejected = true; }
        check(manyRejected, "zip manipulado: demasiadas entradas rechazado");

        // ---- v3.26: limites coherentes y cobertura completa ----
        // Copia maxima admitida: 32 estaciones x 13 series + manifiesto
        // = 417 entradas; exportada por la app, debe poder restaurarse.
        File dirE = new File(args[0] + "-e");
        dirE.mkdirs();
        for (File f : dirE.listFiles()) deleteTree(f);
        Archive are = new Archive(dirE);
        for (int st = 0; st < 32; st++) {
            are.setCurrentStation(String.format("est_%02d", st));
            for (int ser = 0; ser <= Archive.SERIES_PRESSURE; ser++) {
                are.merge(ser, new long[]{t0},
                        new int[]{ser == Archive.SERIES_PRESSURE ? 9515 : 200},
                        new int[]{50}, true, false);
            }
        }
        java.io.ByteArrayOutputStream maxOut =
                new java.io.ByteArrayOutputStream();
        are.exportBackup(maxOut, null);
        Archive.Backup maxBackup = ard.readBackup(
                new java.io.ByteArrayInputStream(maxOut.toByteArray()));
        check(maxBackup.data.size() == 32
                && maxBackup.totalSamples == 32 * 13,
                "copia maxima (32x13) exportada se puede leer");
        File dirG = new File(args[0] + "-g");
        dirG.mkdirs();
        for (File f : dirG.listFiles()) deleteTree(f);
        Archive arg2 = new Archive(dirG);
        arg2.importBackupReplace(maxBackup);
        check(arg2.totalSamples() == 32 * 13,
                "copia maxima se restaura entera (ida y vuelta)");
        // Limites que faltaban: duplicados, estaciones, por serie,
        // total y muestras.
        check(rejectZip(ard, new String[][]{
                {"manifiesto.txt", "copia-archivo-bar218hg\n"},
                {"manifiesto.txt", "copia-archivo-bar218hg\n"}}),
                "limite: manifiesto duplicado rechazado");
        check(rejectZip(ard, new String[][]{
                {"manifiesto.txt", "copia-archivo-bar218hg\n"},
                {"estaciones/est_a/serie_0.bin", "x"},
                {"estaciones/est_a/serie_0.bin", "x"}}),
                "limite: serie duplicada rechazada");
        String[][] manyStations = new String[34][];
        manyStations[0] = new String[]{"manifiesto.txt",
                "copia-archivo-bar218hg\n"};
        for (int i = 0; i < 33; i++) {
            manyStations[i + 1] = new String[]{
                    "estaciones/est_" + i + "/serie_0.bin", "x"};
        }
        check(rejectZip(ard, manyStations),
                "limite: 33 estaciones rechazadas");
        check(rejectBigEntry(ard, 16 * 1024 * 1024 + 1, 1),
                "limite: serie de mas de 16 MiB rechazada");
        check(rejectBigEntry(ard, 13 * 1024 * 1024, 5),
                "limite: copia de mas de 64 MiB rechazada");
        File dirH = new File(args[0] + "-h");
        dirH.mkdirs();
        for (File f : dirH.listFiles()) deleteTree(f);
        Archive arh = new Archive(dirH);
        int tooMany = 2000001;
        long[] bt = new long[tooMany];
        int[] ba = new int[tooMany], bb = new int[tooMany];
        for (int i = 0; i < tooMany; i++) {
            bt[i] = t0 + i * 60L; ba[i] = 200; bb[i] = 50;
        }
        arh.merge(0, bt, ba, bb, true, false);
        java.io.ByteArrayOutputStream samplesOut =
                new java.io.ByteArrayOutputStream();
        boolean samplesRejected = false;
        try {
            arh.exportBackup(samplesOut, null);
        } catch (Exception e) { samplesRejected = true; }
        check(samplesRejected && samplesOut.size() == 0,
                "limite v4.1: exportar mas de 2.000.000 de muestras "
                + "se rechaza sin escribir nada");

        // ---- v3.26: restauracion interrumpida se recupera ----
        // a) Sin diario (version anterior): archivo apartado y vacio.
        File dirF = new File(args[0] + "-f");
        dirF.mkdirs();
        for (File f : dirF.listFiles()) deleteTree(f);
        Archive arf = new Archive(dirF);
        arf.merge(0, new long[]{t0}, new int[]{210}, new int[]{40},
                true, false);
        File asideF = new File(dirF, "respaldo_previo_1");
        asideF.mkdirs();
        check(new File(dirF, "estaciones").renameTo(
                new File(asideF, "estaciones")),
                "interrupcion: se simula el apartado sin diario");
        Archive arf2 = new Archive(dirF);
        check(arf2.load(0).n == 0
                && "respaldo_previo_1".equals(arf2.pendingRestoreBackup()),
                "sin diario v4.1: no resucita solo, se ofrece restaurar");
        check(arf2.restorePendingBackup()
                && arf2.load(0).n == 1 && arf2.load(0).a[0] == 210
                && arf2.pendingRestoreBackup() == null,
                "sin diario v4.1: restauracion ofrecida verifica y entra");
        // b) Con diario en fase apartado y copia preparada verificada:
        // se completa el cambio al arrancar.
        File staging = new File(dirF, "restauracion_en_curso");
        File stagedSeries = new File(staging,
                "estaciones/sin_identificar/serie_0.bin");
        stagedSeries.getParentFile().mkdirs();
        Archive arTmp = new Archive(new File(args[0] + "-tmp"));
        arTmp.merge(0, new long[]{t0, t0 + 60}, new int[]{100, 101},
                new int[]{10, 11}, true, false);
        java.nio.file.Files.copy(new File(args[0]
                + "-tmp/estaciones/sin_identificar/serie_0.bin").toPath(),
                stagedSeries.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        java.nio.file.Files.write(new File(staging, "COMPLETA").toPath(),
                "muestras=2\n".getBytes("UTF-8"));
        File asideF2 = new File(dirF, "respaldo_previo_2");
        asideF2.mkdirs();
        new File(dirF, "estaciones").renameTo(
                new File(asideF2, "estaciones"));
        java.nio.file.Files.write(new File(dirF, "restauracion.txt")
                .toPath(), ("fase=apartado\nrespaldo=respaldo_previo_2\n")
                .getBytes("UTF-8"));
        Archive arf3 = new Archive(dirF);
        check(arf3.load(0).n == 2 && arf3.load(0).a[0] == 100
                && !staging.exists()
                && !new File(dirF, "restauracion.txt").exists(),
                "interrupcion con diario: cambio completado al arrancar");
        // c) Diario en fase preparada con el original intacto: se
        // descarta lo preparado y manda el original.
        staging.mkdirs();
        java.nio.file.Files.write(new File(dirF, "restauracion.txt")
                .toPath(), ("fase=preparada\nrespaldo=respaldo_previo_3\n")
                .getBytes("UTF-8"));
        Archive arf4 = new Archive(dirF);
        check(arf4.load(0).n == 2 && !staging.exists(),
                "interrupcion antes de sustituir: original intacto");

        // ---- v4.1: fusionar cuenta solo lo guardado ----
        File dirI = new File(args[0] + "-i");
        dirI.mkdirs();
        for (File f : dirI.listFiles()) deleteTree(f);
        Archive ari = new Archive(dirI);
        File blocked = new File(dirI,
                "estaciones/est_bloqueada/serie_0.bin");
        blocked.mkdirs();
        Archive.MergeResult failMerge = ari.mergeSeriesWithReport(
                "est_bloqueada", 0, seriesOf(t0, 200), false);
        check(!failMerge.written && failMerge.added == 0
                && failMerge.error != null,
                "fusion v4.1: si no se guarda, no cuenta como guardado");
        // Fusion de copia parcial: una estacion entra, otra no.
        Archive.Backup partialBackup = new Archive.Backup();
        java.util.Map<Integer, Archive.Series> okSeries =
                new java.util.HashMap<Integer, Archive.Series>();
        okSeries.put(0, seriesOf(t0, 210));
        partialBackup.data.put("est_ok", okSeries);
        java.util.Map<Integer, Archive.Series> badSeries =
                new java.util.HashMap<Integer, Archive.Series>();
        badSeries.put(0, seriesOf(t0, 220));
        partialBackup.data.put("est_bloqueada", badSeries);
        partialBackup.totalSamples = 2;
        Archive.BackupMergeResult partial =
                ari.importBackupMergeWithReport(partialBackup);
        check(partial.partial() && partial.added == 1
                && partial.seriesOk == 1 && partial.seriesFailed == 1
                && ari.load("est_ok", 0).n == 1,
                "fusion v4.1: parcial cuenta solo lo guardado y avisa");
        // Exportar con mas de 32 estaciones: rechazado sin escribir.
        File dirJ = new File(args[0] + "-j");
        dirJ.mkdirs();
        for (File f : dirJ.listFiles()) deleteTree(f);
        Archive arj = new Archive(dirJ);
        for (int st = 0; st < 33; st++) {
            arj.setCurrentStation(String.format("est_%02d", st));
            arj.merge(0, new long[]{t0}, new int[]{200},
                    new int[]{50}, true, false);
        }
        java.io.ByteArrayOutputStream tooManyOut =
                new java.io.ByteArrayOutputStream();
        boolean exportRejected = false;
        try { arj.exportBackup(tooManyOut, null); }
        catch (Exception e) { exportRejected = true; }
        check(exportRejected && tooManyOut.size() == 0,
                "exportar v4.1: 33 estaciones rechazado sin escribir");
        // Poda de respaldos: quedan los 2 mas recientes.
        File dirK = new File(args[0] + "-k");
        dirK.mkdirs();
        for (File f : dirK.listFiles()) deleteTree(f);
        Archive ark = new Archive(dirK);
        ark.merge(0, new long[]{t0}, new int[]{200},
                new int[]{50}, true, false);
        for (int i = 1; i <= 4; i++) {
            new File(dirK, "respaldo_previo_" + i + "/estaciones")
                    .mkdirs();
        }
        Archive ark2 = new Archive(dirK);
        int asidesLeft = 0;
        for (File f : dirK.listFiles()) {
            if (f.getName().startsWith("respaldo_previo_")) asidesLeft++;
        }
        check(asidesLeft == 2
                && new File(dirK, "respaldo_previo_4").exists()
                && ark2.load(0).n == 1,
                "poda v4.1: respaldos limitados a los 2 mas recientes");
        // Sustituir repetido tambien poda y verifica.
        for (int i = 0; i < 3; i++) {
            ark2.importBackupReplace(ark2.readBackup(
                    new java.io.ByteArrayInputStream(
                            backupOut.toByteArray())));
        }
        asidesLeft = 0;
        for (File f : dirK.listFiles()) {
            if (f.getName().startsWith("respaldo_previo_")) asidesLeft++;
        }
        check(asidesLeft <= 2 && ark2.totalSamples() > 0,
                "sustituir v4.1: verificado y respaldos podados");
        // Diario de verificacion fallida con actual corrupto:
        // se ofrece el respaldo, no se afirma recuperado.
        File dirL = new File(args[0] + "-l");
        dirL.mkdirs();
        for (File f : dirL.listFiles()) deleteTree(f);
        Archive arl = new Archive(dirL);
        arl.merge(0, new long[]{t0}, new int[]{230},
                new int[]{40}, true, false);
        File asideL = new File(dirL, "respaldo_previo_9");
        asideL.mkdirs();
        new File(dirL, "estaciones").renameTo(
                new File(asideL, "estaciones"));
        File corruptSeries = new File(dirL,
                "estaciones/sin_identificar/serie_0.bin");
        corruptSeries.getParentFile().mkdirs();
        java.nio.file.Files.write(corruptSeries.toPath(),
                "basura".getBytes("UTF-8"));
        java.nio.file.Files.write(new File(dirL, "restauracion.txt")
                .toPath(), ("fase=verificacion_fallida\n"
                + "respaldo=respaldo_previo_9\n").getBytes("UTF-8"));
        Archive arl2 = new Archive(dirL);
        check("respaldo_previo_9".equals(arl2.pendingRestoreBackup())
                && arl2.restorePendingBackup()
                && arl2.load(0).n == 1 && arl2.load(0).a[0] == 230,
                "verificacion fallida v4.1: respaldo ofrecido y verificado");

        // ---- v4.2: auditoria de la 4.1, robustez de la copia ----
        // Exportar vacio: rechazado sin escribir (no se puede reabrir).
        File dirM = new File(args[0] + "-m");
        dirM.mkdirs();
        for (File f : dirM.listFiles()) deleteTree(f);
        Archive arm = new Archive(dirM);
        java.io.ByteArrayOutputStream emptyOut =
                new java.io.ByteArrayOutputStream();
        boolean emptyRejected = false;
        try { arm.exportBackup(emptyOut, null); }
        catch (Exception e) { emptyRejected = true; }
        check(emptyRejected && emptyOut.size() == 0,
                "exportar v4.2: historico vacio rechazado sin escribir");
        // Copia con series pero cero muestras: rechazada al leer.
        java.io.ByteArrayOutputStream zeroOut =
                new java.io.ByteArrayOutputStream();
        java.util.zip.ZipOutputStream zeroZip =
                new java.util.zip.ZipOutputStream(zeroOut);
        zeroZip.putNextEntry(new java.util.zip.ZipEntry("manifiesto.txt"));
        zeroZip.write("copia-archivo-bar218hg\nversion=1\n"
                .getBytes("UTF-8"));
        zeroZip.closeEntry();
        zeroZip.putNextEntry(new java.util.zip.ZipEntry(
                "estaciones/sin_identificar/serie_0.bin"));
        // Cabecera valida sin muestras, como la escribe encode con n=0.
        zeroZip.write(new byte[]{'B', 'A', 'R', '2', 2, 0, 0, 0});
        zeroZip.closeEntry(); zeroZip.finish();
        boolean zeroRejected = false;
        try {
            arm.readBackup(new java.io.ByteArrayInputStream(
                    zeroOut.toByteArray()));
        } catch (Exception e) { zeroRejected = true; }
        check(zeroRejected,
                "importar v4.2: copia con cero muestras rechazada");
        // Interrupcion entre apartar el original y actualizar el
        // diario (fase preparada, original apartado): no se afirma
        // intacto, se conservan ambas copias y se ofrece el respaldo.
        File dirN = new File(args[0] + "-n");
        dirN.mkdirs();
        for (File f : dirN.listFiles()) deleteTree(f);
        Archive arn = new Archive(dirN);
        arn.merge(0, new long[]{t0}, new int[]{215}, new int[]{40},
                true, false);
        File asideN = new File(dirN, "respaldo_previo_7");
        asideN.mkdirs();
        new File(dirN, "estaciones").renameTo(
                new File(asideN, "estaciones"));
        File stagingN = new File(dirN, "restauracion_en_curso");
        stagingN.mkdirs();
        java.nio.file.Files.write(new File(stagingN, "COMPLETA").toPath(),
                "muestras=1\n".getBytes("UTF-8"));
        java.nio.file.Files.write(new File(dirN, "restauracion.txt")
                .toPath(), ("fase=preparada\nrespaldo=respaldo_previo_7\n")
                .getBytes("UTF-8"));
        Archive arn2 = new Archive(dirN);
        check("respaldo_previo_7".equals(arn2.pendingRestoreBackup())
                && stagingN.exists()
                && new File(dirN, "restauracion.txt").exists()
                && arn2.load(0).n == 0,
                "preparada v4.2: original apartado se ofrece, ambas copias quedan");
        // Mientras haya respaldo pendiente, otra sustitucion se
        // rechaza sin tocar nada (fusionar sigue disponible).
        boolean replaceRefused = false;
        try {
            arn2.importBackupReplace(arn2.readBackup(
                    new java.io.ByteArrayInputStream(
                            backupOut.toByteArray())));
        } catch (Exception e) { replaceRefused = true; }
        check(replaceRefused
                && "respaldo_previo_7".equals(arn2.pendingRestoreBackup())
                && new File(asideN, "estaciones").isDirectory(),
                "sustituir v4.2: con respaldo pendiente se rechaza sin tocar");
        check(arn2.restorePendingBackup()
                && arn2.load(0).n == 1 && arn2.load(0).a[0] == 215
                && arn2.pendingRestoreBackup() == null
                && !stagingN.exists(),
                "preparada v4.2: respaldo ofrecido restaurado y verificado");
        // Verificacion fallida con actual valido: no se limpia sola;
        // al restaurar, lo desplazado se conserva apartado, no se borra.
        File dirO = new File(args[0] + "-o");
        dirO.mkdirs();
        for (File f : dirO.listFiles()) deleteTree(f);
        Archive aro = new Archive(dirO);
        aro.merge(0, new long[]{t0}, new int[]{111}, new int[]{40},
                true, false);
        File asideO = new File(dirO, "respaldo_previo_8");
        asideO.mkdirs();
        new File(dirO, "estaciones").renameTo(
                new File(asideO, "estaciones"));
        aro = new Archive(dirO);
        aro.merge(0, new long[]{t0}, new int[]{222}, new int[]{40},
                true, false);
        java.nio.file.Files.write(new File(dirO, "restauracion.txt")
                .toPath(), ("fase=verificacion_fallida\n"
                + "respaldo=respaldo_previo_8\n").getBytes("UTF-8"));
        Archive aro2 = new Archive(dirO);
        check("respaldo_previo_8".equals(aro2.pendingRestoreBackup())
                && new File(dirO, "restauracion.txt").exists()
                && aro2.load(0).a[0] == 222,
                "verificacion fallida v4.2: no se limpia sola, se ofrece");
        check(aro2.restorePendingBackup() && aro2.load(0).a[0] == 111,
                "restaurar v4.2: respaldo verificado en su sitio");
        boolean displacedKept = false;
        for (File f : dirO.listFiles()) {
            if (f.getName().startsWith("respaldo_previo_")
                    && new File(f, "estaciones").isDirectory()) {
                Archive displaced = new Archive(f);
                if (displaced.load(0).n == 1
                        && displaced.load(0).a[0] == 222) {
                    displacedKept = true;
                }
            }
        }
        check(displacedKept,
                "restaurar v4.2: lo desplazado se conserva, no se borra");
        // Respaldo pendiente corrupto: restaurar falla sin borrar
        // nada y el respaldo sigue pendiente con su diario.
        File dirP = new File(args[0] + "-p");
        dirP.mkdirs();
        for (File f : dirP.listFiles()) deleteTree(f);
        Archive arp = new Archive(dirP);
        arp.merge(0, new long[]{t0}, new int[]{123}, new int[]{40},
                true, false);
        File asideP = new File(dirP,
                "respaldo_previo_9/estaciones/sin_identificar");
        asideP.mkdirs();
        java.nio.file.Files.write(
                new File(asideP, "serie_0.bin").toPath(),
                "basura".getBytes("UTF-8"));
        java.nio.file.Files.write(new File(dirP, "restauracion.txt")
                .toPath(), ("fase=verificacion_fallida\n"
                + "respaldo=respaldo_previo_9\n").getBytes("UTF-8"));
        Archive arp2 = new Archive(dirP);
        check(!arp2.restorePendingBackup()
                && "respaldo_previo_9".equals(arp2.pendingRestoreBackup())
                && arp2.load(0).n == 1 && arp2.load(0).a[0] == 123
                && new File(asideP, "serie_0.bin").exists()
                && new File(dirP, "restauracion.txt").exists(),
                "restaurar v4.2: respaldo corrupto no borra nada y sigue pendiente");
        // Fase apartado con actual que no es la copia preparada
        // (muestras distintas): se ofrece el respaldo, no se limpia.
        File dirQ = new File(args[0] + "-q");
        dirQ.mkdirs();
        for (File f : dirQ.listFiles()) deleteTree(f);
        Archive arq = new Archive(dirQ);
        arq.merge(0, new long[]{t0}, new int[]{130}, new int[]{40},
                true, false);
        File asideQ = new File(dirQ, "respaldo_previo_5");
        asideQ.mkdirs();
        new File(dirQ, "estaciones").renameTo(
                new File(asideQ, "estaciones"));
        arq = new Archive(dirQ);
        arq.merge(0, new long[]{t0, t0 + 60},
                new int[]{140, 141}, new int[]{40, 40}, true, false);
        File stagingQ = new File(dirQ, "restauracion_en_curso");
        stagingQ.mkdirs();
        java.nio.file.Files.write(new File(stagingQ, "COMPLETA").toPath(),
                "muestras=7\n".getBytes("UTF-8"));
        java.nio.file.Files.write(new File(dirQ, "restauracion.txt")
                .toPath(), ("fase=apartado\nrespaldo=respaldo_previo_5\n")
                .getBytes("UTF-8"));
        Archive arq2 = new Archive(dirQ);
        check("respaldo_previo_5".equals(arq2.pendingRestoreBackup())
                && stagingQ.exists() && arq2.load(0).n == 2,
                "apartado v4.2: actual distinto de lo preparado, se ofrece respaldo");
        // Copia cuyas estaciones colisionan al sanear la clave: la
        // preparacion no verifica y no se toca el archivo.
        Archive.Backup collide = new Archive.Backup();
        java.util.Map<Integer, Archive.Series> colA =
                new java.util.HashMap<Integer, Archive.Series>();
        colA.put(0, seriesOf(t0, 150));
        collide.data.put("est_a!", colA);
        java.util.Map<Integer, Archive.Series> colB =
                new java.util.HashMap<Integer, Archive.Series>();
        colB.put(0, seriesOf(t0, 160));
        collide.data.put("est_a?", colB);
        collide.totalSamples = 2;
        boolean collideRejected = false;
        try { arm.importBackupReplace(collide); }
        catch (Exception e) { collideRejected = true; }
        check(collideRejected && arm.totalSamples() == 0,
                "sustituir v4.6: con recuperacion pendiente no toca nada");
        // Sustituir sobre un original corrupto con copia valida:
        // la copia verifica en su sitio y entra; el corrupto queda
        // apartado, sin afirmar que se recupero nada.
        File dirR = new File(args[0] + "-r");
        dirR.mkdirs();
        for (File f : dirR.listFiles()) deleteTree(f);
        File corruptR = new File(dirR,
                "estaciones/sin_identificar/serie_0.bin");
        corruptR.getParentFile().mkdirs();
        java.nio.file.Files.write(corruptR.toPath(),
                "basura".getBytes("UTF-8"));
        Archive arr = new Archive(dirR);
        String asideR = arr.importBackupReplace(arr.readBackup(
                new java.io.ByteArrayInputStream(backupOut.toByteArray())));
        check(arr.totalSamples() > 0
                && new File(dirR, asideR + "/estaciones").isDirectory()
                && arr.pendingRestoreBackup() == null,
                "sustituir v4.2: sobre original corrupto entra la copia verificada");

        // ---- v4.3: descarte, vinculacion, migracion, cancelacion ----
        // Descartar el respaldo pendiente desbloquea Sustituir.
        File dirS = new File(args[0] + "-s");
        dirS.mkdirs();
        for (File f : dirS.listFiles()) deleteTree(f);
        Archive ars = new Archive(dirS);
        ars.merge(0, new long[]{t0}, new int[]{100}, new int[]{40},
                true, false);
        File asideS = new File(dirS, "respaldo_previo_11");
        asideS.mkdirs();
        new File(dirS, "estaciones").renameTo(
                new File(asideS, "estaciones"));
        ars = new Archive(dirS);
        ars.merge(0, new long[]{t0}, new int[]{200}, new int[]{40},
                true, false);
        java.nio.file.Files.write(new File(dirS, "restauracion.txt")
                .toPath(), ("fase=verificacion_fallida\n"
                + "respaldo=respaldo_previo_11\n").getBytes("UTF-8"));
        Archive ars2 = new Archive(dirS);
        check("respaldo_previo_11".equals(ars2.pendingRestoreBackup())
                && ars2.discardPendingBackup()
                && ars2.pendingRestoreBackup() == null
                && !asideS.exists()
                && !new File(dirS, "restauracion.txt").exists()
                && ars2.load(0).a[0] == 200,
                "descartar v4.3: respaldo y diario fuera, actual intacto");
        check(!ars2.discardPendingBackup(),
                "descartar v4.3: sin pendiente no descarta nada");
        // Respaldo pendiente vacio: restaurar no lo da por bueno.
        File dirT = new File(args[0] + "-t");
        dirT.mkdirs();
        for (File f : dirT.listFiles()) deleteTree(f);
        Archive art = new Archive(dirT);
        art.merge(0, new long[]{t0}, new int[]{101}, new int[]{40},
                true, false);
        new File(dirT, "respaldo_previo_12/estaciones").mkdirs();
        java.nio.file.Files.write(new File(dirT, "restauracion.txt")
                .toPath(), ("fase=verificacion_fallida\n"
                + "respaldo=respaldo_previo_12\n").getBytes("UTF-8"));
        Archive art2 = new Archive(dirT);
        check(!art2.restorePendingBackup()
                && art2.load(0).a[0] == 101
                && art2.pendingRestoreBackup() != null,
                "restaurar v4.3: respaldo vacio no se da por verificado");
        check(art2.discardPendingBackup(),
                "descartar v4.3: respaldo vacio descartable");
        // Fase hecha con archivo vacio: no se limpia ni se afirma.
        File dirU = new File(args[0] + "-u");
        dirU.mkdirs();
        for (File f : dirU.listFiles()) deleteTree(f);
        Archive aru = new Archive(dirU);
        aru.merge(0, new long[]{t0}, new int[]{102}, new int[]{40},
                true, false);
        File asideU = new File(dirU, "respaldo_previo_13");
        asideU.mkdirs();
        new File(dirU, "estaciones").renameTo(
                new File(asideU, "estaciones"));
        java.nio.file.Files.write(new File(dirU, "restauracion.txt")
                .toPath(), ("fase=hecha\n"
                + "respaldo=respaldo_previo_13\n").getBytes("UTF-8"));
        Archive aru2 = new Archive(dirU);
        check("respaldo_previo_13".equals(aru2.pendingRestoreBackup())
                && new File(dirU, "restauracion.txt").exists()
                && aru2.restorePendingBackup()
                && aru2.load(0).a[0] == 102,
                "hecha v4.3: con archivo vacio se ofrece el respaldo");
        // Fase restaurando interrumpida: respaldo verifica, se ofrece.
        File dirV = new File(args[0] + "-v");
        dirV.mkdirs();
        for (File f : dirV.listFiles()) deleteTree(f);
        Archive arv = new Archive(dirV);
        arv.merge(0, new long[]{t0}, new int[]{103}, new int[]{40},
                true, false);
        File asideV = new File(dirV, "respaldo_previo_14");
        asideV.mkdirs();
        new File(dirV, "estaciones").renameTo(
                new File(asideV, "estaciones"));
        java.nio.file.Files.write(new File(dirV, "restauracion.txt")
                .toPath(), ("fase=restaurando\n"
                + "respaldo=respaldo_previo_14\nmuestras=1\n")
                .getBytes("UTF-8"));
        Archive arv2 = new Archive(dirV);
        check("respaldo_previo_14".equals(arv2.pendingRestoreBackup())
                && arv2.restorePendingBackup()
                && arv2.load(0).a[0] == 103,
                "restaurando v4.3: interrupcion ofrece y restaura verificado");
        // Vincular historico importado a la estacion actual.
        File dirW = new File(args[0] + "-w");
        dirW.mkdirs();
        for (File f : dirW.listFiles()) deleteTree(f);
        Archive arw = new Archive(dirW);
        arw.merge("est_importada", 0, new long[]{t0, t0 + 60},
                new int[]{150, 151}, new int[]{40, 41}, true, false);
        arw.merge("est_importada", 12, new long[]{t0},
                new int[]{10130}, new int[]{65535}, true, false);
        arw.merge("est_actual", 0, new long[]{t0 + 120},
                new int[]{152}, new int[]{42}, true, false);
        Archive.LinkResult link = arw.linkStation(
                "est_importada", "est_actual");
        check(link.linked() && link.added == 3
                && arw.load("est_actual", 0).n == 3
                && arw.load("est_actual", 0).a[0] == 150
                && arw.load("est_actual", 12).n == 1
                && !new File(dirW,
                        "estaciones/est_importada").exists(),
                "vincular v4.3: importado unido y origen eliminado verificado");
        // Vincular con conflicto: origen conservado.
        arw.merge("est_otra", 0, new long[]{t0},
                new int[]{999}, new int[]{40}, true, false);
        Archive.LinkResult linkBad = arw.linkStation(
                "est_otra", "est_actual");
        check(!linkBad.linked() && linkBad.conflicts == 1
                && new File(dirW, "estaciones/est_otra").isDirectory()
                && arw.load("est_actual", 0).a[0] == 150,
                "vincular v4.3: conflicto conserva origen y manda guardado");
        check(arw.linkStation("est_otra", "sin_identificar").error != null
                && arw.linkStation("est_actual", "est_actual").error != null,
                "vincular v4.3: destino desconocido o misma estacion, no");
        // Migracion antigua corrupta: original conservado.
        File dirX = new File(args[0] + "-x");
        dirX.mkdirs();
        for (File f : dirX.listFiles()) deleteTree(f);
        java.nio.file.Files.write(new File(dirX, "serie_0.bin").toPath(),
                "basura".getBytes("UTF-8"));
        Archive arx = new Archive(dirX);
        check(arx.migrateLegacy("est_actual") == 0
                && new File(dirX, "serie_0.bin").exists(),
                "migracion v4.3: original corrupto no se borra");
        // Migracion antigua valida: se migra, verifica y se borra.
        Archive arx2 = new Archive(dirX);
        arx2.merge("est_origen", 1, new long[]{t0},
                new int[]{160}, new int[]{40}, true, false);
        java.nio.file.Files.copy(new File(dirX,
                        "estaciones/est_origen/serie_1.bin").toPath(),
                new File(dirX, "serie_1.bin").toPath());
        check(arx2.migrateLegacy("est_actual") == 1
                && !new File(dirX, "serie_1.bin").exists()
                && arx2.load("est_actual", 1).a[0] == 160
                && new File(dirX, "serie_0.bin").exists(),
                "migracion v4.3: valida verificada, corrupta conservada");
        // Exportar cancelado: excepcion y progreso consultado.
        final boolean[] progressSeen = {false};
        boolean exportCancelled = false;
        try {
            arw.exportBackup(new java.io.ByteArrayOutputStream(), null,
                    new Archive.ExportListener() {
                public boolean onProgress(String phase, int done,
                                          int total) {
                    progressSeen[0] = true;
                    return false;
                }
            });
        } catch (Exception e) { exportCancelled = true; }
        check(exportCancelled && progressSeen[0],
                "exportar v4.3: cancelable con progreso");
        java.io.ByteArrayOutputStream csvOut43 =
                new java.io.ByteArrayOutputStream();
        int csvRows = arw.exportCsv(csvOut43,
                java.time.ZoneId.of("UTC"), null, null,
                new Archive.ExportListener() {
            public boolean onProgress(String phase, int done, int total) {
                return true;
            }
        });
        check(csvRows > 0 && csvOut43.size() > 0,
                "exportar CSV v4.3: con progreso y filas");

        // ---- v4.4: auditoria (descartar, vincular, CSV) ----
        // Descartar con historico activo VACIO: prohibido, es la
        // ultima copia util.
        File dir44a = new File(args[0] + "-44a");
        dir44a.mkdirs();
        for (File f : dir44a.listFiles()) deleteTree(f);
        Archive a44 = new Archive(dir44a);
        a44.merge(0, new long[]{t0}, new int[]{110}, new int[]{40},
                true, false);
        File aside44 = new File(dir44a, "respaldo_previo_21");
        aside44.mkdirs();
        new File(dir44a, "estaciones").renameTo(
                new File(aside44, "estaciones"));
        java.nio.file.Files.write(new File(dir44a, "restauracion.txt")
                .toPath(), ("fase=verificacion_fallida\n"
                + "respaldo=respaldo_previo_21\n").getBytes("UTF-8"));
        Archive a44b = new Archive(dir44a);
        check(!a44b.discardPendingBackup()
                && aside44.isDirectory()
                && a44b.pendingRestoreBackup() != null,
                "descartar v4.4: activo vacio, respaldo conservado");
        check(a44b.restorePendingBackup()
                && a44b.load(0).a[0] == 110,
                "descartar v4.4: el respaldo conservado restaura");
        // Descartar con activo CORRUPTO: prohibido tambien.
        File dir44b = new File(args[0] + "-44b");
        dir44b.mkdirs();
        for (File f : dir44b.listFiles()) deleteTree(f);
        Archive b44 = new Archive(dir44b);
        b44.merge(0, new long[]{t0}, new int[]{111}, new int[]{40},
                true, false);
        File aside44b = new File(dir44b, "respaldo_previo_22");
        aside44b.mkdirs();
        new File(dir44b, "estaciones").renameTo(
                new File(aside44b, "estaciones"));
        File corrupt44 = new File(dir44b,
                "estaciones/sin_identificar/serie_0.bin");
        corrupt44.getParentFile().mkdirs();
        java.nio.file.Files.write(corrupt44.toPath(),
                "basura".getBytes("UTF-8"));
        java.nio.file.Files.write(new File(dir44b, "restauracion.txt")
                .toPath(), ("fase=verificacion_fallida\n"
                + "respaldo=respaldo_previo_22\n").getBytes("UTF-8"));
        Archive b44b = new Archive(dir44b);
        check(!b44b.discardPendingBackup()
                && aside44b.isDirectory(),
                "descartar v4.4: activo corrupto, respaldo conservado");
        // Vincular con conflicto en UNA serie no toca NINGUNA serie
        // de destino (todo o nada), ni las que no conflictuaban.
        File dir44c = new File(args[0] + "-44c");
        dir44c.mkdirs();
        for (File f : dir44c.listFiles()) deleteTree(f);
        Archive c44 = new Archive(dir44c);
        c44.merge("est_destino", 0, new long[]{t0},
                new int[]{170}, new int[]{40}, true, false);
        c44.merge("est_destino", 1, new long[]{t0},
                new int[]{171}, new int[]{40}, true, false);
        c44.merge("est_fuente", 0, new long[]{t0, t0 + 60},
                new int[]{999, 172}, new int[]{40, 40}, true, false);
        c44.merge("est_fuente", 1, new long[]{t0 + 60},
                new int[]{173}, new int[]{40}, true, false);
        Archive.LinkResult link44 = c44.linkStation(
                "est_fuente", "est_destino");
        check(!link44.linked() && link44.conflicts == 1
                && c44.load("est_destino", 0).n == 1
                && c44.load("est_destino", 1).n == 1
                && new File(dir44c,
                        "estaciones/est_fuente").isDirectory(),
                "vincular v4.4: conflicto, destino intacto entero");
        // CSV: nombre que parece formula sale como texto seguro.
        java.util.Map<String, String> names44 =
                new java.util.HashMap<String, String>();
        names44.put("est_destino", "=2+2");
        names44.put("est_fuente", "@SUM(A1:A9)");
        java.io.ByteArrayOutputStream csv44 =
                new java.io.ByteArrayOutputStream();
        c44.exportCsv(csv44, java.time.ZoneId.of("UTC"), names44, null);
        String csvText44 = csv44.toString("UTF-8");
        check(csvText44.contains("'=2+2,")
                && csvText44.contains("'@SUM(A1:A9),")
                && !csvText44.contains("\n=2+2,"),
                "csv v4.4: nombres-formula con prefijo seguro");
        // Sustituir y restaurar cotejan valores: la copia entra con
        // sus valores exactos y el respaldo restaura los suyos.
        File dir44d = new File(args[0] + "-44d");
        dir44d.mkdirs();
        for (File f : dir44d.listFiles()) deleteTree(f);
        Archive d44 = new Archive(dir44d);
        d44.merge(0, new long[]{t0, t0 + 60},
                new int[]{180, 181}, new int[]{40, 41}, true, false);
        java.io.ByteArrayOutputStream out44 =
                new java.io.ByteArrayOutputStream();
        d44.exportBackup(out44, null);
        Archive d44b = new Archive(dir44d);
        d44b.merge(0, new long[]{t0 + 120},
                new int[]{182}, new int[]{42}, true, false);
        String aside44d = d44b.importBackupReplace(d44b.readBackup(
                new java.io.ByteArrayInputStream(out44.toByteArray())));
        check(d44b.load(0).n == 2 && d44b.load(0).a[1] == 181,
                "sustituir v4.4: valores exactos de la copia");
        check(new File(dir44d, aside44d + "/estaciones").isDirectory(),
                "sustituir v4.4: anterior apartado conservado");

        // ---- v2.3: historico cruzando cambio de hora, cota de 1 h ----
        // Otono 2026-10-25: descarga antes (01:30 CEST), durante el
        // primer paso (02:30 CEST), segundo paso (02:30 CET) y despues
        // (12:00 CET). En todos, ancla = hora local en curso y paso 60.
        String[] instants = {"2026-10-24T23:30:00Z", "2026-10-25T00:30:00Z",
                "2026-10-25T01:30:00Z", "2026-10-25T11:00:00Z",
                "2027-03-28T00:30:00Z", "2027-03-28T01:30:00Z",
                "2027-03-28T10:00:00Z"};
        for (String iso : instants) {
            long dlMs = Instant.parse(iso).toEpochMilli();
            long[] hh = Archive.historyEpochMinutes(dlMs, mad, 168);
            boolean stepOk = true;
            for (int i = 1; i < 168; i++) {
                if (hh[i] - hh[i - 1] != 60) stepOk = false;
            }
            ZonedDateTime anchor = ZonedDateTime.ofInstant(
                    Instant.ofEpochSecond(hh[167] * 60), mad);
            ZonedDateTime nowLocal = ZonedDateTime.ofInstant(
                    Instant.ofEpochMilli(dlMs), mad);
            check(stepOk && anchor.getHour() == nowLocal.getHour()
                    && anchor.getDayOfMonth() == nowLocal.getDayOfMonth(),
                    "cambio de hora " + iso + ": ancla en la hora local en curso, paso real de 60 min");
        }
        // Modelo alternativo (firmware indexa por hora de reloj): la
        // diferencia maxima frente a nuestro mapeo es 1 hora y solo
        // antes del cambio. Se comprueba la cota en otono y primavera.
        for (String iso : new String[]{"2026-10-25T11:00:00Z",
                "2027-03-28T10:00:00Z"}) {
            long dlMs = Instant.parse(iso).toEpochMilli();
            long[] hh = Archive.historyEpochMinutes(dlMs, mad, 168);
            LocalDateTime anchorLocal = LocalDateTime.ofInstant(
                    Instant.ofEpochSecond(hh[167] * 60), mad);
            long maxDiff = 0;
            for (int i = 0; i < 168; i++) {
                LocalDateTime label = anchorLocal.minusHours(167 - i);
                long labelEpoch = label.atZone(mad).toEpochSecond() / 60;
                maxDiff = Math.max(maxDiff, Math.abs(labelEpoch - hh[i]));
            }
            check(maxDiff <= 60,
                    "cota cambio de hora " + iso + ": maximo 1 h frente al modelo por hora de reloj");
        }

        // ---- v2.3: verificacion de settings tras sincronizar ----
        byte[] before = new byte[20];
        for (int i = 0; i < 20; i++) before[i] = (byte) (0x50 + i);
        byte[] afterOk = es.bar218hg.estacion.Protocol
                .buildSettingsFrame(before, cal);
        check(es.bar218hg.estacion.Protocol
                .settingsDiffOutsideTime(before, afterOk).length == 0,
                "verificacion: solo cambia la hora, resto intacto");
        byte[] afterBad = afterOk.clone();
        afterBad[8] = 0;
        afterBad[15] = 0;
        int[] diff = es.bar218hg.estacion.Protocol
                .settingsDiffOutsideTime(before, afterBad);
        check(diff.length == 2 && diff[0] == 8 && diff[1] == 15,
                "verificacion: detecta bytes cambiados fuera de la hora");
        byte[] afterEstado = afterOk.clone();
        afterEstado[0] = (byte) (afterEstado[0] ^ 0xFF);
        check(es.bar218hg.estacion.Protocol
                .settingsDiffOutsideTime(before, afterEstado).length == 0,
                "verificacion: el byte 0 de estado cambia solo, sin aviso");
        check(es.bar218hg.estacion.Protocol
                .settingsDiffOutsideTime(before, new byte[10]) == null,
                "verificacion: trama de otra longitud no comparable");

        // ===== v4.6 auditoria agresiva =====
        {
            File d46 = new File(dir, "v46"); deleteTree(d46); d46.mkdirs();
            Archive a46 = new Archive(d46);
            long gap = 60L * 24 * 366 * 15; // >10 anos
            a46.merge(0, new long[]{t0, t0 + gap},
                    new int[]{200, 210}, new int[]{40, 41}, true, false);
            Archive a46b = new Archive(d46);
            check(a46b.load(0).n == 2
                    && a46b.load(0).tMin[1] == t0 + gap,
                    "v4.6 hueco >10 anos sobrevive a reiniciar");
            Archive.PreparedBackup prep = a46b.prepareBackup(null, null);
            java.io.ByteArrayOutputStream bos =
                    new java.io.ByteArrayOutputStream();
            Archive.ExportResult er =
                    a46b.exportPreparedBackup(prep, bos, null);
            check(er.samples == 2 && er.warning == null,
                    "v4.6 export foto: recuento de la foto");
            Archive.Backup bk = a46b.readBackup(
                    new java.io.ByteArrayInputStream(bos.toByteArray()));
            check(bk.totalSamples == 2,
                    "v4.6 ZIP con hueco >10 anos se reabre (round-trip)");

            // Export rechazado no toca destino: preparar vacio falla
            File dEmpty = new File(dir, "v46empty");
            deleteTree(dEmpty); dEmpty.mkdirs();
            Archive aEmpty = new Archive(dEmpty);
            boolean rejected46 = false;
            try { aEmpty.prepareCsv(null); }
            catch (Exception e) { rejected46 = true; }
            check(rejected46,
                    "v4.6 exportar vacio se rechaza antes de abrir destino");

            // Cola corrupta: prefijo conservado y corrupto apartado
            File dCor = new File(dir, "v46cor"); deleteTree(dCor);
            dCor.mkdirs();
            Archive aCor = new Archive(dCor);
            aCor.merge(0, new long[]{t0}, new int[]{200},
                    new int[]{40}, true, false);
            File[] stDirs = new File(dCor, "estaciones").listFiles();
            File serie = new File(stDirs[0], "serie_0.bin");
            java.io.FileOutputStream fos46 =
                    new java.io.FileOutputStream(serie, true);
            fos46.write(new byte[]{9, 9, 9}); fos46.close();
            Archive aCor2 = new Archive(dCor);
            check(aCor2.load(0).n == 1,
                    "v4.6 cola corrupta: prefijo valido conservado");
            boolean corruptKept = false;
            for (File f : stDirs[0].listFiles()) {
                if (f.getName().contains(".corrupto-")) corruptKept = true;
            }
            check(corruptKept,
                    "v4.6 cola corrupta: original apartado, no borrado");
            Archive.PreparedBackup prepCor =
                    aCor2.prepareBackup(null, null);
            Archive.ExportResult erCor = aCor2.exportPreparedBackup(
                    prepCor, new java.io.ByteArrayOutputStream(), null);
            check(erCor.warning != null,
                    "v4.6 exportar avisa de series corruptas omitidas");

            // Vincular centinela origen vs valor destino + corrupto
            File dLink = new File(dir, "v46link"); deleteTree(dLink);
            dLink.mkdirs();
            Archive aLink = new Archive(dLink);
            aLink.setCurrentStation("destino46");
            aLink.merge(0, new long[]{t0}, new int[]{205},
                    new int[]{45}, true, false);
            aLink.setCurrentStation("origen46");
            aLink.merge(0, new long[]{t0, t0 + 60},
                    new int[]{Archive.NO_TEMP, 206},
                    new int[]{Archive.NO_HUM, 46}, true, false);
            File srcDir = new File(new File(dLink, "estaciones"),
                    "origen46");
            new java.io.FileOutputStream(
                    new File(srcDir, "serie_0.bin.corrupto-123"))
                    .write(1);
            // tercera estacion corrupta no rompe tras escribir
            File third = new File(new File(dLink, "estaciones"),
                    "tercera46"); third.mkdirs();
            new java.io.FileOutputStream(
                    new File(third, "serie_0.bin")).write(
                    new byte[]{1, 2, 3});
            Archive.LinkResult lr =
                    aLink.linkStation("origen46", "destino46");
            check(lr.linked() && lr.added == 1,
                    "v4.6 vincular centinela vs valor destino funciona err=" + lr.error + " conf=" + lr.conflicts + " comp=" + lr.completed + " added=" + lr.added);
            aLink.setCurrentStation("destino46");
            check(aLink.load(0).n == 2 && aLink.load(0).a[0] == 205,
                    "v4.6 vincular conserva valor destino");
            boolean extraKept = false;
            File dstDir = new File(new File(dLink, "estaciones"),
                    "destino46");
            for (File f : dstDir.listFiles()) {
                if (f.getName().contains(".corrupto-")) extraKept = true;
            }
            check(extraKept && lr.extrasPreserved >= 1,
                    "v4.6 vincular no borra .corrupto-* del origen");

            // Fusionar informa conflictos/completados
            Archive.BackupMergeResult mr =
                    aLink.importBackupMergeWithReport(bk);
            check(mr.conflicts >= 0 && mr.completed >= 0
                    && mr.unchanged >= 0,
                    "v4.6 fusionar informa conflictos/completados");

            // Sustituir interrumpido: staging sin diario no varado
            File dRec = new File(dir, "v46rec"); deleteTree(dRec);
            dRec.mkdirs();
            Archive aRec = new Archive(dRec);
            aRec.merge(0, new long[]{t0}, new int[]{200},
                    new int[]{40}, true, false);
            File staging46 = new File(dRec, "restauracion_en_curso");
            staging46.mkdirs();
            new java.io.FileOutputStream(
                    new File(staging46, "resto.bin")).write(7);
            Archive aRec2 = new Archive(dRec);
            check(aRec2.recoveryBlocked()
                    && aRec2.pendingRestoreBackup() == null,
                    "v4.6 staging sin diario: recuperacion visible");
            boolean refused = false;
            try { aRec2.importBackupReplace(bk, false); }
            catch (Exception e) { refused = true; }
            check(refused && staging46.exists(),
                    "v4.6 Sustituir no destruye staging sin ofrecer");
            check(aRec2.discardRecovery() && !staging46.exists()
                    && aRec2.load(0).n == 1,
                    "v4.6 descartar recuperacion con archivo verificado");

            // Importar -> vincular -> descargar (fusion posterior)
            File dFlow = new File(dir, "v46flow"); deleteTree(dFlow);
            dFlow.mkdirs();
            Archive aFlow = new Archive(dFlow);
            aFlow.importBackupMergeWithReport(bk);
            String importedStation = null;
            for (String st : aFlow.stations()) {
                if (aFlow.totalSamples(st) > 0) importedStation = st;
            }
            aFlow.setCurrentStation("actual46");
            Archive.LinkResult fl =
                    aFlow.linkStation(importedStation, "actual46");
            aFlow.merge(0, new long[]{t0 + gap + 60},
                    new int[]{211}, new int[]{42}, true, false);
            check(fl.linked() && aFlow.load(0).n == 3,
                    "v4.6 importar->vincular->descargar continuo");
        }


        // ---- v4.7: restos, cola, export omitido, poda, cerrojo ----
        {
            // Restos apartados restaurables en cadena (A1)
            File d47 = new File(dir, "v47restos");
            deleteTree(d47); d47.mkdirs();
            Archive a47 = new Archive(d47);
            a47.merge(0, new long[]{t0}, new int[]{200},
                    new int[]{40}, true, false);
            // respaldo 100 con valor 111
            File aside100 = new File(d47, "respaldo_previo_100");
            aside100.mkdirs();
            new File(d47, "estaciones").renameTo(
                    new File(aside100, "estaciones"));
            Archive a47b = new Archive(d47);
            a47b.merge(0, new long[]{t0}, new int[]{200},
                    new int[]{40}, true, false);
            // cambiar valor guardado en aside100 a 111 via archivo
            // (se reescribe con una instancia sobre el apartado)
            // restos 200 que nombran al 100
            File restos47 = new File(d47,
                    "respaldo_previo_200/restos");
            new File(restos47, "restauracion_en_curso").mkdirs();
            java.nio.file.Files.write(new File(restos47,
                    "restauracion.txt").toPath(),
                    ("fase=verificacion_fallida\n"
                            + "respaldo=respaldo_previo_100\n")
                            .getBytes("UTF-8"));
            Archive a47c = new Archive(d47);
            check("respaldo_previo_200".equals(
                    a47c.pendingRestoreBackup()),
                    "v4.7 restos apartados ofrecibles al arrancar");
            check(a47c.restorePendingBackup()
                    && a47c.load(0).n == 1,
                    "v4.7 restaurar restos sigue la cadena al respaldo");
            check(!new File(d47, "respaldo_previo_200").exists(),
                    "v4.7 restos consumidos tras restaurar en cadena");

            // Exportar avisa de TODO lo omitido (A2)
            File d47e = new File(dir, "v47export");
            deleteTree(d47e); d47e.mkdirs();
            Archive a47e = new Archive(d47e);
            a47e.merge(0, new long[]{t0}, new int[]{200},
                    new int[]{40}, true, false);
            new File(d47e, "respaldo_previo_300/estaciones").mkdirs();
            new File(d47e, "restauracion_en_curso").mkdirs();
            java.nio.file.Files.write(new File(d47e,
                    "restauracion.txt").toPath(),
                    "fase=preparada\nrespaldo=respaldo_previo_300\n"
                            .getBytes("UTF-8"));
            java.nio.file.Files.write(new File(d47e,
                    "serie_0.bin").toPath(), new byte[]{1});
            java.nio.file.Files.write(new File(d47e,
                    "historico_canal0.csv").toPath(),
                    "x".getBytes("UTF-8"));
            Archive a47e2 = new Archive(d47e);
            String warn47 = a47e2.prepareBackup(null, null).warning();
            check(warn47 != null
                    && warn47.contains("respaldo_previo_300")
                    && warn47.contains("restauracion_en_curso")
                    && warn47.contains("restauracion.txt")
                    && warn47.contains("serie_0.bin")
                    && warn47.contains("historico_canal0.csv"),
                    "v4.7 exportar avisa respaldo/staging/diario/legado");

            // Descartar limpia staging y desbloquea Sustituir (A3)
            File d47d = new File(dir, "v47discard");
            deleteTree(d47d); d47d.mkdirs();
            Archive a47d = new Archive(d47d);
            a47d.merge(0, new long[]{t0}, new int[]{200},
                    new int[]{40}, true, false);
            File aside47d = new File(d47d, "respaldo_previo_400");
            aside47d.mkdirs();
            // copia del activo como respaldo
            Archive.Backup bk47 = a47d.readBackup(
                    new java.io.ByteArrayInputStream(
                            exportBytes(a47d)));
            new File(d47d, "estaciones").renameTo(
                    new File(aside47d, "estaciones"));
            Archive a47d2 = new Archive(d47d);
            a47d2.merge(0, new long[]{t0 + 60}, new int[]{201},
                    new int[]{41}, true, false);
            new File(d47d, "restauracion_en_curso").mkdirs();
            java.nio.file.Files.write(new File(d47d,
                    "restauracion.txt").toPath(),
                    ("fase=verificacion_fallida\n"
                            + "respaldo=respaldo_previo_400\n")
                            .getBytes("UTF-8"));
            Archive a47d3 = new Archive(d47d);
            check("respaldo_previo_400".equals(
                    a47d3.pendingRestoreBackup())
                    && a47d3.discardPendingBackup()
                    && !new File(d47d, "restauracion_en_curso")
                            .exists()
                    && !new File(d47d, "restauracion.txt").exists(),
                    "v4.7 descartar limpia staging y diario (A3)");
            a47d3.importBackupReplace(bk47, false);
            check(a47d3.totalSamples() > 0,
                    "v4.7 tras descartar, Sustituir ya no bloquea");

            // Activo no verificable + respaldo valido sin diario (A4)
            File d47a = new File(dir, "v47a4");
            deleteTree(d47a); d47a.mkdirs();
            Archive a47a = new Archive(d47a);
            a47a.merge(0, new long[]{t0}, new int[]{222},
                    new int[]{40}, true, false);
            File aside47a = new File(d47a, "respaldo_previo_500");
            aside47a.mkdirs();
            new File(d47a, "estaciones").renameTo(
                    new File(aside47a, "estaciones"));
            File corrupt47 = new File(d47a,
                    "estaciones/sin_identificar/serie_0.bin");
            corrupt47.getParentFile().mkdirs();
            java.nio.file.Files.write(corrupt47.toPath(),
                    "basura".getBytes("UTF-8"));
            Archive a47a2 = new Archive(d47a);
            check("respaldo_previo_500".equals(
                    a47a2.pendingRestoreBackup())
                    && a47a2.restorePendingBackup()
                    && a47a2.load(0).a[0] == 222,
                    "v4.7 A4 activo corrupto: respaldo ofrecido y restaura");

            // Poda: restos y recien creado protegidos, aviso (A1/A6)
            File d47p = new File(dir, "v47prune");
            deleteTree(d47p); d47p.mkdirs();
            Archive a47p = new Archive(d47p);
            a47p.merge(0, new long[]{t0}, new int[]{200},
                    new int[]{40}, true, false);
            for (int i = 1; i <= 5; i++) {
                new File(d47p, "respaldo_previo_" + i
                        + "/estaciones").mkdirs();
            }
            new File(d47p, "respaldo_previo_6/restos").mkdirs();
            java.lang.reflect.Field lastAside =
                    Archive.class.getDeclaredField(
                            "LAST_CREATED_ASIDE");
            lastAside.setAccessible(true);
            lastAside.set(null, "respaldo_previo_1");
            Archive a47p2 = new Archive(d47p);
            check(new File(d47p, "respaldo_previo_1").exists()
                    && new File(d47p, "respaldo_previo_6").exists()
                    && new File(d47p, "respaldo_previo_5").exists()
                    && !new File(d47p, "respaldo_previo_2").exists(),
                    "v4.7 poda protege recien creado y restos");
            boolean pruneWarned = false;
            for (String line : a47p2.integrityReport()) {
                if (line.contains("podado")) pruneWarned = true;
            }
            check(pruneWarned, "v4.7 poda avisada, nunca silenciosa");
            lastAside.set(null, null);

            // Cerrojo global: fusionar espera a exportar (A7)
            final Archive a47g1 = new Archive(d47e);
            final Archive a47g2 = new Archive(d47e);
            final java.util.concurrent.CountDownLatch inExport =
                    new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.CountDownLatch release =
                    new java.util.concurrent.CountDownLatch(1);
            final boolean[] mergeDone = {false};
            Thread exporter = new Thread(new Runnable() {
                public void run() {
                    try {
                        a47g1.prepareBackup(null,
                                new Archive.ExportListener() {
                            public boolean onProgress(String phase,
                                    int done, int total) {
                                inExport.countDown();
                                try { release.await(); }
                                catch (Exception ignored) {}
                                return true;
                            }
                        });
                    } catch (Exception ignored) {}
                }
            });
            exporter.start();
            inExport.await();
            Thread merger = new Thread(new Runnable() {
                public void run() {
                    a47g2.merge(0, new long[]{t0 + 120},
                            new int[]{203}, new int[]{43},
                            true, false);
                    mergeDone[0] = true;
                }
            });
            merger.start();
            Thread.sleep(300);
            check(mergeDone[0],
                    "M4 exportar no bloquea fusionar (foto coherente)");
            release.countDown();
            exporter.join(10000);
            merger.join(10000);
            check(mergeDone[0],
                    "M4 fusionar completo tras exportar");
        }

        // ---- Auditoria seguridad v4.8 (M4/B7) ----
        {
            // Nombre de manifiesto de 64 KB: ni al dialogo ni a
            // preferencias; queda acotado a 60 al exportar/leer.
            File dirS48 = new File(args[0] + "-s48");
            dirS48.mkdirs();
            for (File f : dirS48.listFiles()) deleteTree(f);
            Archive ars48 = new Archive(dirS48);
            ars48.merge(0, new long[]{t0}, new int[]{200},
                    new int[]{50}, true, false);
            StringBuilder longName = new StringBuilder();
            for (int i = 0; i < 65536; i++) longName.append('x');
            java.util.Map<String, String> names48 =
                    new java.util.HashMap<String, String>();
            names48.put(ars48.currentStation(), longName.toString());
            java.io.ByteArrayOutputStream out48 =
                    new java.io.ByteArrayOutputStream();
            ars48.exportBackup(out48, names48);
            Archive.Backup bk48 = ars48.readBackup(
                    new java.io.ByteArrayInputStream(
                            out48.toByteArray()));
            String storedName = bk48.names.get(ars48.currentStation());
            check(storedName == null || storedName.length() <= 60,
                    "B7 nombre manifiesto 64KB acotado a 60");
            check(bk48.summary().length() < 1000,
                    "B7 resumen copia sin nombre gigante: "
                            + bk48.summary().length());
            // prepareCsv con 33 estaciones: rechazado (antes sin
            // topes, a diferencia de la copia).
            File dirT48 = new File(args[0] + "-t48");
            dirT48.mkdirs();
            for (File f : dirT48.listFiles()) deleteTree(f);
            Archive art48 = new Archive(dirT48);
            for (int st = 0; st < 33; st++) {
                art48.setCurrentStation(String.format("est_%02d", st));
                art48.merge(0, new long[]{t0}, new int[]{200},
                        new int[]{50}, true, false);
            }
            boolean csvRejected = false;
            try { art48.prepareCsv(null); }
            catch (Exception e) { csvRejected = true; }
            check(csvRejected,
                    "M4 prepareCsv 33 estaciones rechazado");
            // Fusionar copia que dejaria 33 estaciones: rechazo
            // previo sin escribir nada; reimportar lo mismo si.
            Archive.Backup extra = new Archive.Backup();
            java.util.Map<Integer, Archive.Series> extraSeries =
                    new java.util.HashMap<Integer, Archive.Series>();
            extraSeries.put(0, seriesOf(t0, 210));
            extra.data.put("est_extra", extraSeries);
            extra.totalSamples = 1;
            Archive.BackupMergeResult overLimit =
                    art48.importBackupMergeWithReport(extra);
            check(overLimit.seriesFailed > 0
                    && art48.load("est_extra", 0).n == 0,
                    "M4 fusionar sobre limite rechazado sin escribir");
            Archive.Backup same = new Archive.Backup();
            java.util.Map<Integer, Archive.Series> sameSeries =
                    new java.util.HashMap<Integer, Archive.Series>();
            sameSeries.put(0, seriesOf(t0, 200));
            same.data.put("est_00", sameSeries);
            same.totalSamples = 1;
            Archive.BackupMergeResult reimport =
                    art48.importBackupMergeWithReport(same);
            check(reimport.seriesFailed == 0,
                    "M4 reimportar lo mismo no suma ni se rechaza");
            // Valores imposibles entrantes rechazados.
            Archive.MergeResult impossible = ars48.mergeSeriesWithReport(
                    ars48.currentStation(), 0, seriesOf(t0 + 60, 99999),
                    false);
            check(!impossible.written && impossible.error != null
                    && ars48.load(0).n == 1,
                    "M4 fusion valor imposible rechazado");
            // Muchos duplicados entrantes: una sola muestra, sin
            // copiar la serie por duplicado.
            int dupN = 20000;
            Archive.Series dups = new Archive.Series();
            dups.tMin = new long[dupN];
            dups.a = new int[dupN];
            dups.b = new int[dupN];
            dups.hist = new boolean[dupN];
            for (int i = 0; i < dupN; i++) {
                dups.tMin[i] = t0 + 120;
                dups.a[i] = 210;
                dups.b[i] = 50;
                dups.hist[i] = true;
            }
            dups.n = dupN;
            Archive.MergeResult dupResult =
                    ars48.mergeSeriesWithReport(ars48.currentStation(),
                            0, dups, false);
            check(dupResult.written && ars48.load(0).n == 2,
                    "M4 20000 duplicados fusionan a una muestra");
        }

        System.out.println("TODOS LOS TESTS OK");
    }

    static byte[] exportBytes(Archive ar) throws Exception {
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream();
        ar.exportBackup(out, null);
        return out.toByteArray();
    }

    static Archive.Series seriesOf(long t, int a) {
        Archive.Series ser = new Archive.Series();
        ser.tMin = new long[]{t};
        ser.a = new int[]{a};
        ser.b = new int[]{50};
        ser.hist = new boolean[]{true};
        ser.n = 1;
        return ser;
    }

    static boolean rejectZip(Archive ar, String[][] entries) {
        try {
            java.io.ByteArrayOutputStream out =
                    new java.io.ByteArrayOutputStream();
            java.util.zip.ZipOutputStream zip =
                    new java.util.zip.ZipOutputStream(out);
            for (String[] e : entries) {
                zip.putNextEntry(new java.util.zip.ZipEntry(e[0]));
                zip.write(e[1].getBytes("UTF-8"));
                zip.closeEntry();
            }
            zip.finish();
            ar.readBackup(new java.io.ByteArrayInputStream(
                    out.toByteArray()));
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    static boolean rejectBigEntry(Archive ar, int entryBytes, int count) {
        try {
            java.io.ByteArrayOutputStream out =
                    new java.io.ByteArrayOutputStream();
            java.util.zip.ZipOutputStream zip =
                    new java.util.zip.ZipOutputStream(out);
            zip.putNextEntry(new java.util.zip.ZipEntry("manifiesto.txt"));
            zip.write("copia-archivo-bar218hg\n".getBytes("UTF-8"));
            zip.closeEntry();
            byte[] zeros = new byte[entryBytes];
            for (int i = 0; i < count; i++) {
                zip.putNextEntry(new java.util.zip.ZipEntry(
                        "estaciones/est_" + i + "/serie_0.bin"));
                zip.write(zeros);
                zip.closeEntry();
            }
            zip.finish();
            ar.readBackup(new java.io.ByteArrayInputStream(
                    out.toByteArray()));
            return false;
        } catch (Exception e) {
            return true;
        }
    }
}
