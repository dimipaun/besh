package io.github.dimipaun.besh.security;

import io.github.dimipaun.besh.spi.Auditor;
import java.time.Duration;

/**
 * Writes one entry per request and one per executed command through {@link System.Logger} (D10). Untrusted
 * text (script, user, arguments) has control characters escaped so it cannot forge a log line.
 */
public final class LoggingAuditor implements Auditor {
    private final System.Logger logger;

    /** Logs to the logger named {@code besh.audit}. */
    public LoggingAuditor() {
        this(System.getLogger("besh.audit"));
    }

    /**
     * Logs to the given logger.
     *
     * @param logger the destination
     */
    public LoggingAuditor(System.Logger logger) {
        this.logger = logger;
    }

    @Override
    public void request(RequestEntry e) {
        write("request time=%s user=%s script=\"%s\" status=%d duration=%s", e.time(), clean(e.user()),
                clean(e.script()), e.status(), millis(e.duration()));
    }

    @Override
    public void command(CommandEntry e) {
        write("command time=%s user=%s name=%s args=%s status=%d duration=%s", e.time(), clean(e.user()),
                clean(e.command()), clean(String.valueOf(e.args())), e.status(), millis(e.duration()));
    }

    // Preformatted, so braces in untrusted text are never read as a message format.
    private void write(String format, Object... values) {
        logger.log(System.Logger.Level.INFO, (java.util.ResourceBundle) null, String.format(format, values),
                (Throwable) null);
    }

    private static String millis(Duration d) {
        return d == null ? "?" : d.toMillis() + "ms";
    }

    private static String clean(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder b = new StringBuilder(s.length());
        s.codePoints().forEach(c -> {
            if (c == '\\') {
                b.append("\\\\");
            } else if (c == '\n') {
                b.append("\\n");
            } else if (c == '\r') {
                b.append("\\r");
            } else if (Character.isISOControl(c)) {
                b.append(String.format("\\u%04x", c));
            } else {
                b.appendCodePoint(c);
            }
        });
        return b.toString();
    }
}
