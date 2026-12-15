import es.bar218hg.estacion.AutoDisconnectPolicy;

/** Tests v3.19: las tres reglas de desconexión y la línea de estado. */
public class TestAutoDisconnectPolicy {
    static int checks = 0;

    static void check(boolean c, String msg) {
        checks++;
        if (!c) throw new AssertionError(msg);
        System.out.println("OK " + msg);
    }

    public static void main(String[] args) {
        // Regla 1: sin descarga, 30 s desde conectar.
        check(AutoDisconnectPolicy.delayOnConnect(false, false) == 30000L,
                "sin descarga: desconecta a los 30 s");
        // Regla 2: con descarga no hay temporizador al conectar
        // (ni automática primera del día ni manual que reconecta);
        // al terminar, 30 s.
        check(AutoDisconnectPolicy.delayOnConnect(false, true) == -1L,
                "descarga automática pendiente: sin temporizador");
        check(AutoDisconnectPolicy.delayOnConnect(true, true) == -1L,
                "descarga manual que reconecta: sin temporizador");
        check(AutoDisconnectPolicy.delayAfterDownload() == 30000L,
                "tras descargar: desconecta a los 30 s");
        // Regla 3: Reconectar sin descarga, 60 s de inactividad.
        check(AutoDisconnectPolicy.delayOnConnect(true, false) == 60000L,
                "reconectar sin descarga: desconecta al minuto");
        // Plazo restante desde la conexión.
        check(AutoDisconnectPolicy.remainingMs(1000L, 11000L, false)
                        == 20000L,
                "restante sin descarga a los 10 s: 20 s");
        check(AutoDisconnectPolicy.remainingMs(1000L, 11000L, true)
                        == 50000L,
                "restante reconectar a los 10 s: 50 s");
        check(AutoDisconnectPolicy.remainingMs(1000L, 99000L, false)
                        == 1000L,
                "restante vencido: mínimo 1 s, no negativo");

        // Guardas: nunca en mitad de descarga ni de ajuste de hora,
        // ni con excepción explícita ni en otros modos.
        check(AutoDisconnectPolicy.mayDisconnect(
                        0, false, true, false, false, false, false),
                "modo solo al abrir, libre: puede desconectar");
        check(!AutoDisconnectPolicy.mayDisconnect(
                        0, false, true, true, false, false, false),
                "descargando: no desconecta");
        check(!AutoDisconnectPolicy.mayDisconnect(
                        0, false, true, false, true, false, false),
                "ajustando la hora: no desconecta");
        check(!AutoDisconnectPolicy.mayDisconnect(
                        0, true, true, false, false, false, false),
                "mantener conectado esta vez: no desconecta");
        check(!AutoDisconnectPolicy.mayDisconnect(
                        1, false, true, false, false, false, false)
                        && !AutoDisconnectPolicy.mayDisconnect(
                        2, false, true, false, false, false, false),
                "modos mientras abierta/mantener: no desconecta");
        check(!AutoDisconnectPolicy.mayDisconnect(
                        0, false, false, false, false, false, false)
                        && !AutoDisconnectPolicy.mayDisconnect(
                        0, false, true, false, false, true, false)
                        && !AutoDisconnectPolicy.mayDisconnect(
                        0, false, true, false, false, false, true),
                "desconectado/manual pendiente/cambio de pilas: no");

        // Línea de estado explícita siempre.
        check("Conectado · Hist. hoy 19:51 · 40 datos".equals(
                        AutoDisconnectPolicy.statusLine(true,
                                "Hist. hoy 19:51 · 40 datos")),
                "línea conectado explícita");
        check("Desconectado · Hist. hoy 19:51 · 40 datos".equals(
                        AutoDisconnectPolicy.statusLine(false,
                                "Hist. hoy 19:51 · 40 datos")),
                "línea desconectado explícita");
        check(AutoDisconnectPolicy.statusLine(false, null)
                        .startsWith("Desconectado"),
                "sin descarga registrada también dice desconectado");

        System.out.println("TestAutoDisconnectPolicy: " + checks
                + " comprobaciones OK");
    }
}
