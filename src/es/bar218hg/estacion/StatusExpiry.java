package es.bar218hg.estacion;

/**
 * Caducidad del mensaje verde de estado (v4.8): desaparece a
 * los 30 min o al reabrir la app, lo primero que ocurra. Un
 * mensaje nuevo lo sustituye y reinicia el plazo; repetir el
 * mismo mensaje no lo alarga. Los avisos ámbar/rojos no pasan
 * por aquí: esos se quedan hasta que algo los sustituya.
 */
public class StatusExpiry {

    public static final long TTL_MS = 30L * 60000L;

    private String text = null;
    private long shownAtMs = 0;
    private long session = Long.MIN_VALUE;

    /** Muestra (o repite) un mensaje verde en esta sesión. */
    public void show(String msg, long nowMs, long appSession) {
        if (msg != null && msg.equals(text)
                && visible(nowMs, appSession)) {
            return; // mismo mensaje: no se alarga el plazo
        }
        text = msg;
        shownAtMs = nowMs;
        session = appSession;
    }

    public boolean visible(long nowMs, long appSession) {
        return text != null && session == appSession
                && nowMs >= shownAtMs
                && nowMs - shownAtMs < TTL_MS;
    }

    public String text() { return text; }

    public long remainingMs(long nowMs, long appSession) {
        if (!visible(nowMs, appSession)) return 0;
        return TTL_MS - (nowMs - shownAtMs);
    }

    public void clear() {
        text = null;
        shownAtMs = 0;
        session = Long.MIN_VALUE;
    }
}
