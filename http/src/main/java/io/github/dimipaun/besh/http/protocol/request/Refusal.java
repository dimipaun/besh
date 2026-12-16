package io.github.dimipaun.besh.http.protocol.request;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A request the handler refuses with an error body. The message is a fixed text; only the contract's own
 * echoes (a header or {@code Var} name, a {@code File} path) are added, capped by {@link #clip}.
 */
final class Refusal extends RuntimeException {
    private static final long serialVersionUID = 1L;

    final int status;
    final transient Map<String, Object> body = new LinkedHashMap<>();
    final transient Map<String, String> headers = new LinkedHashMap<>();

    private Refusal(int status, String error) {
        super(error, null, false, false);
        this.status = status;
        body.put("error", error);
    }

    static Refusal of(int status, String error) {
        return new Refusal(status, error);
    }

    /** A 400 about the framing or a header; line and column are 1-based and relative to the body. */
    static Refusal header(String error) {
        Refusal r = new Refusal(400, error);
        r.body.put("where", "header");
        return r;
    }

    static Refusal headerAt(String error, int line) {
        Refusal r = header(error);
        r.body.put("line", line);
        r.body.put("column", 1);
        return r;
    }

    /** A 400 about the script text. */
    static Refusal script(String error, Integer line, Integer column) {
        Refusal r = new Refusal(400, error);
        r.body.put("where", "script");
        if (line != null) {
            r.body.put("line", line);
            r.body.put("column", column);
        }
        return r;
    }

    /** A 403 listing every denied or unknown command in script order (F40, F50). */
    static Refusal denied(java.util.List<String> commands) {
        Refusal r = new Refusal(403, "not available: " + String.join(", ", commands));
        r.body.put("denied", commands);
        return r;
    }

    static Refusal invalidHandle(String path) {
        Refusal r = header("invalid file handle for " + path);
        r.body.put("file", path);
        return r;
    }

    Refusal with(String name, String value) {
        headers.put(name, value);
        return this;
    }

    /** Caps an echoed value so an error body stays small. */
    static String clip(String s) {
        return s.length() <= 64 ? s : s.substring(0, 64) + "...";
    }
}
