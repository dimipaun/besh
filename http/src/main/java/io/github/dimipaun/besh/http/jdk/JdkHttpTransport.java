package io.github.dimipaun.besh.http.jdk;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Binds a {@link ProtocolHandler} to a JDK {@link HttpServer}. Each request runs on its own virtual thread;
 * responses are chunked ({@code sendResponseHeaders(status, 0)}), so a handler can stream.
 *
 * <p>Cancellation: a failed write to the response means the client went away; the write throws
 * {@link IOException} into the handler, which cancels the request ({@link ProtocolHandler}). {@link #stop}
 * interrupts every in-flight handler thread, the other cancellation signal the handler honours. A client that
 * disconnects while the handler is silent is only noticed at its next write, so a handler that can stay silent
 * must emit pings (the protocol's {@code ping} event).
 *
 * <p>Bodies are read through a bounded stream: more than {@code maxBodyBytes} is refused with 413 (at once when
 * {@code Content-Length} says so, otherwise when the handler reads past the cap) and never buffered. The 413 is
 * {@code application/json} {@code {"error":"request body too large"}}, as in the protocol. The early
 * {@code Content-Length} 413 is a transport backstop: it comes before the handler's 400/403/401/429, against the
 * protocol's precedence list. The integration must therefore keep this cap <em>above</em> the handler's own cap,
 * so that in the normal case the handler (which reads up to its cap plus one byte) answers the 413 itself, in
 * its place in the precedence.
 *
 * <p>Only the exact {@link Config#path()} is served (a query string is allowed); anything else, including
 * sub-paths and prefixes such as {@code /besh/x} or {@code /beshfoo}, is 404. A path of {@code /} means exactly
 * {@code /}. Every connection is closed only after its permit is released: the JDK drains up to 64 KiB of an
 * unread request body on close, which can block until {@code maxReqTime}, and that must never hold a permit.
 *
 * <p>What this server does and does not bound, honestly. The transport bounds the number of concurrent requests
 * ({@code maxConcurrent}, excess gets 503) and the request body size. The JDK server itself bounds header
 * count ({@code sun.net.httpserver.maxReqHeaders}, default 200), idle keep-alive connections
 * ({@code idleInterval}, default 30 s; {@code maxIdleConnections}, default 200) and, when
 * {@code sun.net.httpserver.maxReqTime} is set, the time to receive a request. This class sets {@code maxReqTime}
 * to 30 s and {@code idleInterval} to 10 s at class load unless the application already set them; they are read
 * once when the JDK's server classes first load, so set them on the command line to be certain. The JDK server
 * accepts connections on a single dispatcher thread and does <em>not</em> cap open connections, does not bound
 * a slow body read once the handler is running (a handler that never reads is not timed out), and applies no
 * response-time limit ({@code maxRspTime} is left off because it would cut legitimate long streams). A
 * slow-loris client therefore costs one virtual thread per connection (blocked reading the headers, or draining a
 * rejected request's body) for up to {@code maxReqTime}; the only bound on those threads is the connection cap
 * {@code jdk.httpserver.maxConnections}, which this class sets to 1024 unless already set (JVM-wide, and read
 * once when the JDK's server classes load, so it may come too late). Permits bound concurrent <em>handlers</em>,
 * not connections. A reverse proxy in front must enforce connection limits, header and body timeouts and
 * per-client connection caps.
 */
public final class JdkHttpTransport implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(JdkHttpTransport.class.getName());
    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    private static final byte[] ERROR_500 = "internal error\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ERROR_413 = "{\"error\":\"request body too large\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ERROR_400 = "{\"error\":\"bad request\",\"where\":\"header\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ERROR_404 = "not found\n".getBytes(StandardCharsets.UTF_8);
    private static final String TEXT = "text/plain; charset=utf-8";
    private static final Set<String> FRAMING = Set.of("content-length", "transfer-encoding", "connection",
            "content-type");
    private static final byte[] ERROR_503 = "server busy\n".getBytes(StandardCharsets.UTF_8);

    static {
        System.getProperties().putIfAbsent("sun.net.httpserver.maxReqTime", "30");
        System.getProperties().putIfAbsent("sun.net.httpserver.idleInterval", "10");
        System.getProperties().putIfAbsent("jdk.httpserver.maxConnections", "1024");
    }

    /**
     * Transport settings.
     *
     * @param bindAddress the address to bind; the default is loopback
     * @param port the port; 0 picks a free one
     * @param path the context path
     * @param maxBodyBytes the request body cap
     * @param maxConcurrent the most requests in flight at once
     * @param graceSeconds how long {@link #stop} waits for handlers to finish after interrupting them
     */
    public record Config(InetAddress bindAddress, int port, String path, long maxBodyBytes, int maxConcurrent,
            int graceSeconds) {

        /** Rejects what would bind the wrong thing or serve nothing; null is never "any address". */
        public Config {
            Objects.requireNonNull(bindAddress, "bindAddress");
            Objects.requireNonNull(path, "path");
            if (!path.startsWith("/")) {
                throw new IllegalArgumentException("path must start with /");
            }
            if (port < 0 || port > 65535) {
                throw new IllegalArgumentException("bad port");
            }
            if (maxBodyBytes < 0) {
                throw new IllegalArgumentException("maxBodyBytes must not be negative");
            }
            if (maxConcurrent < 1) {
                throw new IllegalArgumentException("maxConcurrent must be at least 1");
            }
            if (graceSeconds < 0) {
                throw new IllegalArgumentException("graceSeconds must not be negative");
            }
        }

        /** {@return loopback, an ephemeral port, path {@code /}, 1 MiB bodies, 256 requests, 2 s grace} */
        public static Config defaults() {
            return new Config(InetAddress.getLoopbackAddress(), 0, "/", 1 << 20, 256, 2);
        }

        /**
         * {@return a copy with another port}
         *
         * @param p the port
         */
        public Config withPort(int p) {
            return new Config(bindAddress, p, path, maxBodyBytes, maxConcurrent, graceSeconds);
        }

        /**
         * {@return a copy with another body cap}
         *
         * @param n the body cap
         */
        public Config withMaxBodyBytes(long n) {
            return new Config(bindAddress, port, path, n, maxConcurrent, graceSeconds);
        }

        /**
         * {@return a copy with another concurrency cap}
         *
         * @param n the concurrency cap
         */
        public Config withMaxConcurrent(int n) {
            return new Config(bindAddress, port, path, maxBodyBytes, n, graceSeconds);
        }
    }

    private final ProtocolHandler handler;
    private final Config config;
    private final Semaphore permits;
    private final Set<Thread> inFlight = ConcurrentHashMap.newKeySet();
    private ExecutorService executor;
    private final Map<String, HttpHandler> mounts = new LinkedHashMap<>();
    private HttpServer server;
    private boolean stopped;

    /**
     * Creates a transport; call {@link #start}.
     *
     * @param handler the protocol handler
     * @param config the settings
     */
    public JdkHttpTransport(ProtocolHandler handler, Config config) {
        this.handler = Objects.requireNonNull(handler, "handler");
        this.config = Objects.requireNonNull(config, "config");
        this.permits = new Semaphore(config.maxConcurrent());
    }

    /**
     * Mounts another handler (such as the staging endpoint) on the same server, outside the protocol's request
     * permits and body cap; call before {@link #start}.
     *
     * @param path the context path
     * @param h the handler
     * @return this transport
     */
    public synchronized JdkHttpTransport mount(String path, HttpHandler h) {
        if (server != null) {
            throw new IllegalStateException("already started");
        }
        if (!Objects.requireNonNull(path, "path").startsWith("/")) {
            throw new IllegalArgumentException("path must start with /");
        }
        mounts.put(path, Objects.requireNonNull(h, "handler"));
        return this;
    }

    /**
     * Binds and starts serving.
     *
     * @return the bound port
     * @throws IOException when the address cannot be bound
     */
    public synchronized int start() throws IOException {
        if (stopped) {
            throw new IllegalStateException("stopped; create a new transport");
        }
        if (server != null) {
            throw new IllegalStateException("already started");
        }
        server = HttpServer.create(new InetSocketAddress(config.bindAddress(), config.port()), 128);
        try {
            executor = Executors.newVirtualThreadPerTaskExecutor(); // per start: a failed start shuts it down and may be retried
            server.setExecutor(executor);
            server.createContext(config.path(), this::serve);
            mounts.forEach(server::createContext);
        } catch (RuntimeException e) { // e.g. a duplicate path: do not leak the bound port
            server.start(); // an unstarted JDK server keeps its socket bound after stop()
            server.stop(0);
            server = null;
            if (executor != null) {
                executor.shutdownNow();
            }
            throw e;
        }
        server.start();
        return server.getAddress().getPort();
    }

    /** {@return the bound port} */
    public synchronized int port() {
        if (server == null) {
            throw new IllegalStateException("not running");
        }
        return server.getAddress().getPort();
    }

    /** Cancels in-flight requests, waits up to the grace period for them, then releases everything. */
    public synchronized void stop() {
        stopped = true;
        if (server == null) {
            return;
        }
        inFlight.forEach(Thread::interrupt);
        server.stop(config.graceSeconds());
        executor.shutdownNow();
        try {
            executor.awaitTermination(config.graceSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        server = null;
    }

    @Override
    public void close() {
        stop();
    }

    private void serve(HttpExchange ex) throws IOException {
        if (!permits.tryAcquire()) {
            fail(ex, 503, TEXT, ERROR_503);
            ex.close(); // no permit held here, so the body drain on close costs nobody else
            return;
        }
        Thread self = Thread.currentThread();
        inFlight.add(self);
        try {
            run(ex);
        } finally {
            inFlight.remove(self);
            permits.release();
            Thread.interrupted(); // a stop interrupt must not leak into the pooled thread
            ex.close();
        }
    }

    private void run(HttpExchange ex) throws IOException {
        if (!ex.getRequestURI().getRawPath().equals(config.path())) {
            fail(ex, 404, TEXT, ERROR_404);
            return;
        }
        var lengths = ex.getRequestHeaders().get("Content-Length");
        if (lengths != null && (lengths.size() > 1 || !lengths.getFirst().matches("[0-9]+")
                || ex.getRequestHeaders().containsKey("Transfer-Encoding"))) { // ambiguous framing, or "+5": refuse, never guess
            ex.getResponseHeaders().set("Connection", "close"); // RFC 9112 6.3: the framing is untrustworthy
            fail(ex, 400, JSON, ERROR_400);
            return;
        }
        String cl = lengths == null ? null : lengths.getFirst();
        if (cl != null && tooBig(cl)) {
            fail(ex, 413, JSON, ERROR_413);
            return;
        }
        var response = new JdkResponse(ex);
        boolean returned = false;
        try {
            handler.handle(ex.getRequestMethod(), ProtocolHandler.headers(ex.getRequestHeaders()),
                    new Bounded(ex.getRequestBody(), config.maxBodyBytes()), response);
            returned = true;
            if (!response.started) { // a handler that returns without a response would leave the client hanging
                fail(ex, 500, TEXT, ERROR_500);
            }
        } catch (BodyTooLarge e) {
            if (!response.started) {
                fail(ex, 413, JSON, ERROR_413);
            }
        } catch (IOException e) {
            if (!response.started && !returned) { // returned: the 500 above failed to write; headers are sent, never retry
                fail(ex, 500, TEXT, ERROR_500); // header validation or a failed header write; no detail to the client
            } // else the client went away: the cancellation has been delivered through the write
        } catch (Exception | Error e) { // Exception: a sneaky checked throwable too
            LOG.log(System.Logger.Level.ERROR, "handler failed: {0}", e.getClass().getName()); // no message, no request data
            if (!response.started) {
                fail(ex, 500, TEXT, ERROR_500);
            }
        } finally {
            if (response.out != null) {
                try {
                    response.out.flush(); // closing waits for the unread body; serve() closes after the release
                } catch (IOException ignored) {
                    // the client is gone; nothing left to finish
                }
            }
        }
    }

    private boolean tooBig(String contentLength) {
        try {
            return Long.parseLong(contentLength.trim()) > config.maxBodyBytes();
        } catch (NumberFormatException e) {
            return false; // the JDK rejects a malformed length itself
        }
    }

    private static final String JSON = "application/json";

    /** Writes a fixed answer but does not close: closing may drain the request body, so serve() does it. */
    private static void fail(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, body.length);
        OutputStream o = ex.getResponseBody();
        o.write(body);
        o.flush();
    }

    private static final class BodyTooLarge extends IOException {
        private static final long serialVersionUID = 1L;

        BodyTooLarge() {
            super("request body too large");
        }
    }

    private static final class Bounded extends FilterInputStream {
        private long left;

        Bounded(InputStream in, long max) {
            super(in);
            left = max;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0 && --left < 0) {
                throw new BodyTooLarge();
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0 && (left -= n) < 0) {
                throw new BodyTooLarge();
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            if (n <= 0) {
                return 0;
            }
            return Math.max(0, read(new byte[(int) Math.min(n, 8192)])); // count what is skipped; skipping is not a way round the cap
        }
    }

    private static final class JdkResponse implements ProtocolHandler.Response {
        private final HttpExchange ex;
        volatile boolean started;
        OutputStream out;

        JdkResponse(HttpExchange ex) {
            this.ex = ex;
        }

        @Override
        public OutputStream start(int status, String contentType, Map<String, String> headers) throws IOException {
            if (started) {
                throw new IllegalStateException("start called twice");
            }
            if (status < 200 || status > 599) {
                throw new IOException("bad status");
            }
            // Validate everything first: the JDK's Headers accepts CR LF followed by a space (obs-fold).
            check("Content-Type", contentType);
            headers.forEach((n, v) -> {
                check(n, v);
                if (FRAMING.contains(n.toLowerCase(java.util.Locale.ROOT))) {
                    throw new IllegalArgumentException("header is set by the transport");
                }
            });
            var h = ex.getResponseHeaders();
            h.set("Content-Type", contentType);
            headers.forEach(h::add);
            if (status == 204 || status == 304 || "HEAD".equals(ex.getRequestMethod())) {
                ex.sendResponseHeaders(status, -1); // no body, no chunked framing
                started = true;
                return out = OutputStream.nullOutputStream();
            }
            ex.sendResponseHeaders(status, 0);
            started = true;
            out = new FilterOutputStream(ex.getResponseBody()) {
                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    out.write(b, off, len); // no byte-at-a-time fallback of FilterOutputStream
                }
            };
            return out;
        }

        private static void check(String name, String value) {
            if (name == null || !TOKEN.matcher(name).matches()) {
                throw new IllegalArgumentException("bad header name");
            }
            if (value == null || value.chars().anyMatch(c -> c > 0xFF || c == 0x7F || c < 0x20 && c != '\t')) {
                throw new IllegalArgumentException("bad header value");
            }
        }
    }
}
