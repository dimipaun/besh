package io.github.dimipaun.besh.security;

import io.github.dimipaun.besh.spi.Auditor;
import java.time.Duration;

/**
 * Writes one entry per request and one per executed command through {@link System.Logger} (D10). Untrusted
 * text (script, user, command name, each argument) is double-quoted, with backslash, quote, control, Unicode
 * line/paragraph separator and format characters escaped, so it cannot forge a field or a log line. Each value
 * is capped at {@value #MAX_FIELD_CHARS} characters followed by a {@code ...[truncated N chars sha256=H]} marker
 * (N is the original length, H the first 32 hex digits (128 bits) of the SHA-256 of the full value's raw UTF-16 units, so the
 * hash covers the dropped tail and tells unpaired surrogates apart), and at most
 * {@value #MAX_ARGS} arguments are logged, then a {@code ...[N more]} marker. A line is therefore bounded by
 * roughly {@code (MAX_ARGS + 3) * (6 * MAX_FIELD_CHARS + 80)} characters. Numeric and Unicode escapes are
 * exactly <code>&#92;uXXXX</code> (one per UTF-16 unit); <code>&#92;&#92;</code>, <code>&#92;"</code>,
 * <code>&#92;n</code> and <code>&#92;r</code> are the short escapes. Numbers are formatted with {@link java.util.Locale#ROOT}.
 *
 * <p>Caveats for hosts:
 * <ul>
 * <li>An exception thrown by the logger reaches the caller after the command already ran; hosts that need
 * guaranteed audit should supply a fail-closed {@link Auditor} instead.
 * <li>Entries disappear if the {@code besh.audit} logger is configured above INFO.
 * <li>Resolved arguments are logged verbatim (D10); hosts that pass secrets as arguments should supply their
 * own {@link Auditor}.
 * </ul>
 */
public final class LoggingAuditor implements Auditor {
    /** Longest logged value, in characters. */
    static final int MAX_FIELD_CHARS = 4096;

    /** Most arguments logged per command. */
    static final int MAX_ARGS = 64;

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
        if (!logger.isLoggable(System.Logger.Level.INFO)) {
            return;
        }
        write("request time=%s user=%s script=%s status=%d duration=%s", e.time(), quote(e.user()),
                quote(e.script()), e.status(), millis(e.duration()));
    }

    @Override
    public void command(CommandEntry e) {
        if (!logger.isLoggable(System.Logger.Level.INFO)) {
            return;
        }
        write("command time=%s user=%s name=%s args=%s status=%d duration=%s", e.time(), quote(e.user()),
                quote(e.command()), args(e.args()), e.status(), millis(e.duration()));
    }

    // Each element is quoted on its own so argument boundaries cannot be forged.
    private static String args(java.util.List<?> args) {
        if (args == null) {
            return "null";
        }
        String out = args.stream().limit(MAX_ARGS).map(a -> a == null ? "null" : quote(String.valueOf(a)))
                .collect(java.util.stream.Collectors.joining(", ", "[", ""));
        return out + (args.size() > MAX_ARGS ? ", ...[" + (args.size() - MAX_ARGS) + " more]" : "") + "]";
    }

    // Preformatted, so braces in untrusted text are never read as a message format.
    private void write(String format, Object... values) {
        logger.log(System.Logger.Level.INFO, (java.util.ResourceBundle) null, String.format(java.util.Locale.ROOT, format, values),
                (Throwable) null);
    }

    private static String millis(Duration d) {
        if (d == null) {
            return "?";
        }
        try {
            return d.toMillis() + "ms";
        } catch (ArithmeticException ex) { // auditing must never throw
            return Long.MAX_VALUE + "ms";
        }
    }

    private static String quote(String s) {
        return s == null ? "null" : '"' + clean(s) + '"';
    }

    private static String clean(String s) {
        int cut = Math.min(s.length(), MAX_FIELD_CHARS);
        if (cut < s.length() && Character.isHighSurrogate(s.charAt(cut - 1))) {
            cut--;
        }
        StringBuilder b = new StringBuilder(cut + 32);
        s.substring(0, cut).codePoints().forEach(c -> {
            if (c == '\\') {
                b.append("\\\\");
            } else if (c == '"') {
                b.append("\\\"");
            } else if (c == '\n') {
                b.append("\\n");
            } else if (c == '\r') {
                b.append("\\r");
            } else if (escaped(c)) {
                for (char ch : Character.toChars(c)) {
                    b.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
                }
            } else {
                b.appendCodePoint(c);
            }
        });
        if (cut < s.length()) {
            b.append("...[truncated ").append(s.length()).append(" chars sha256=").append(sha(s)).append(']');
        }
        return b.toString();
    }

    private static String sha(String s) {
        try {
            // Raw chars, not getBytes(UTF_16BE), which maps unpaired surrogates to U+FFFD.
            var raw = java.nio.ByteBuffer.allocate(s.length() * 2);
            raw.asCharBuffer().put(s);
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(raw.array());
            return java.util.HexFormat.of().formatHex(d, 0, 16);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex); // SHA-256 is mandatory on every JRE
        }
    }

    // Control, line/paragraph separators (U+2028/9) and format characters (bidi overrides, BOM, zero-width).
    private static boolean escaped(int c) {
        int t = Character.getType(c);
        return Character.isISOControl(c) || t == Character.LINE_SEPARATOR || t == Character.PARAGRAPH_SEPARATOR
                || t == Character.FORMAT
                || t == Character.SURROGATE; // only unpaired ones reach here (codePoints() joins pairs)
    }
}
