package io.github.dimipaun.besh.http.staging;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Serves the targets of an in-memory {@link FileStager} over HTTP: {@code PUT} stores an upload,
 * {@code GET} serves a download. <b>Test-grade:</b> a production stager hands out cloud URLs instead.
 *
 * <p>The signed handle is the capability (F47), so no credentials are read or sent. Mount it on a
 * context path such as {@code /staging}; the handle is the one path segment after that prefix. The
 * query, fragment and userinfo are never read. Any path that is not exactly {@code <context>/<handle>}
 * with a handle of {@code [A-Za-z0-9._-]} (extra segments, percent escapes, {@code ..}, an empty or
 * overlong handle) gets the same 404 as an unknown, expired, foreign or wrong-direction handle, so the
 * endpoint is no oracle. Error bodies are fixed text and never echo input. Handles are never logged:
 * this class does no logging at all, but the JDK server's own debug logging records request lines, which
 * contain the handle. A legitimate handle can exceed the 2048-character path bound when the user id is over
 * about 1356 UTF-8 bytes (a 128-character name with a 255-byte user mints 579 characters, so the bound is
 * reached only by such long user ids); those handles get 404.
 *
 * <p>Mounting: the host must set an executor and timeouts on the server, and pass the same
 * {@link Limits} object to the stager and to this endpoint. Download responses also carry
 * {@code Content-Disposition: attachment} and {@code Content-Security-Policy: sandbox}.
 *
 * <p>An upload is write-once: the stager burns the handle on the first attempt, even a failed or
 * oversized one (F44), so a second {@code PUT} is a 409. The endpoint refuses a {@code Content-Length}
 * above {@link Limits#maxStagedObjectBytes()} with 413 (that refusal leaves the handle unspent), and never reads more than cap+1 bytes. The cap
 * is clamped to {@code Integer.MAX_VALUE - 9}, as the in-memory stager does. The JDK server sends
 * {@code 100 Continue} before this handler runs and holds the 413 until it has drained the body, so a client
 * that sends only headers waits; the 413 is not "before any read" on the wire. Every response carries {@code Cache-Control: no-store}, {@code Referrer-Policy: no-referrer} and
 * {@code X-Content-Type-Options: nosniff}. No CORS headers are sent: docs/protocol.md defines CORS for
 * the script endpoint only, so a browser cannot upload cross-origin through this endpoint.
 */
public final class InMemoryStagingEndpoint implements HttpHandler {
    private static final Pattern HANDLE = Pattern.compile("[A-Za-z0-9._-]{1,2048}");
    private static final byte[] NOT_FOUND = "not found".getBytes(StandardCharsets.US_ASCII);

    private final FileStager stager;
    private final Limits limits;

    /**
     * Creates the endpoint.
     *
     * @param stager the in-memory stager whose handles this endpoint serves
     * @param limits the staged-object bounds
     */
    public InMemoryStagingEndpoint(FileStager stager, Limits limits) {
        this.stager = Objects.requireNonNull(stager, "stager");
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try {
            String method = ex.getRequestMethod();
            if (!method.equals("PUT") && !method.equals("GET")) {
                ex.getResponseHeaders().set("Allow", "GET, PUT");
                send(ex, 405, "method not allowed");
                return;
            }
            String handle = handleOf(ex);
            if (handle == null) {
                send(ex, 404, NOT_FOUND);
            } else if (method.equals("PUT")) {
                put(ex, handle);
            } else {
                get(ex, handle);
            }
        } catch (RuntimeException e) {
            send(ex, 500, "internal error"); // never echo the cause: it may hold a handle
        } finally {
            ex.close();
        }
    }

    /** The one segment after the context path, or null if the path is anything else. */
    private static String handleOf(HttpExchange ex) {
        String prefix = ex.getHttpContext().getPath();
        if (!prefix.endsWith("/")) {
            prefix += "/";
        }
        String path = ex.getRequestURI().getRawPath();
        if (path == null || !path.startsWith(prefix)) {
            return null;
        }
        String rest = path.substring(prefix.length());
        return HANDLE.matcher(rest).matches() && !rest.equals(".") && !rest.equals("..") ? rest : null;
    }

    private void put(HttpExchange ex, String handle) throws IOException {
        // the in-memory stager clamps its cap to this much (it buffers in one array); decide 413 the same way
        long cap = Math.min(limits.maxStagedObjectBytes(), Integer.MAX_VALUE - 9);
        String cl = ex.getRequestHeaders().getFirst("Content-Length");
        try {
            if (cl != null && Long.parseLong(cl.trim()) > cap) {
                ex.getResponseHeaders().set("Connection", "close");
                send(ex, 413, "payload too large");
                return;
            }
        } catch (NumberFormatException e) {
            send(ex, 400, "bad request");
            return;
        }
        Bounded body = new Bounded(ex.getRequestBody(), cap);
        try {
            stager.storeUpload(handle, body);
        } catch (SecurityException e) {
            send(ex, 404, NOT_FOUND);
            return;
        } catch (IOException e) {
            ex.getResponseHeaders().set("Connection", "close");
            if (body.total > cap) {
                send(ex, 413, "payload too large");
            } else if (!body.touched) {
                send(ex, 409, "already used"); // the stager refused before reading: the handle is burned
            } else {
                send(ex, 403, "refused");
            }
            return;
        }
        send(ex, 204, (byte[]) null);
    }

    private void get(HttpExchange ex, String handle) throws IOException {
        byte[] data;
        try (InputStream in = stager.openDownload(handle)) {
            data = in.readAllBytes();
        } catch (SecurityException | IOException e) {
            send(ex, 404, NOT_FOUND);
            return;
        }
        ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
        ex.getResponseHeaders().set("Content-Disposition", "attachment");
        ex.getResponseHeaders().set("Content-Security-Policy", "sandbox");
        send(ex, 200, data);
    }

    private static void send(HttpExchange ex, int status, String text) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        send(ex, status, text.getBytes(StandardCharsets.US_ASCII));
    }

    private static void send(HttpExchange ex, int status, byte[] body) throws IOException {
        var h = ex.getResponseHeaders();
        h.set("Cache-Control", "no-store");
        h.set("Referrer-Policy", "no-referrer");
        h.set("X-Content-Type-Options", "nosniff");
        if (body == null || body.length == 0 && status == 204) {
            ex.sendResponseHeaders(status, -1);
            return;
        }
        if (!h.containsKey("Content-Type")) {
            h.set("Content-Type", "text/plain; charset=utf-8");
        }
        ex.sendResponseHeaders(status, body.length);
        ex.getResponseBody().write(body);
    }

    /** Hands out at most cap+1 bytes, so an oversize body is detectable but never fully read. */
    private static final class Bounded extends InputStream {
        private final InputStream in;
        private final long limit;
        long total;
        boolean touched;

        Bounded(InputStream in, long cap) {
            this.in = in;
            this.limit = cap < 0 ? 0 : cap + 1; // cap is at most Integer.MAX_VALUE - 9, so no overflow
            if (cap < 0) {
                total = 1; // a negative limit refuses every body
            }
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            touched = true;
            long room = limit - total;
            if (len == 0 || room <= 0) {
                return room <= 0 ? -1 : 0;
            }
            int n = in.read(b, off, (int) Math.min(len, room));
            if (n > 0) {
                total += n;
            }
            return n;
        }
    }
}
