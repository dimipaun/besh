package io.github.dimipaun.besh.http.jdk;

import com.sun.net.httpserver.HttpExchange;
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
import java.util.Map;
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
 * {@code Content-Length} says so, otherwise when the handler reads past the cap) and never buffered.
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
 * slow-loris client can therefore hold sockets, but not unbounded handler threads: a connection costs a virtual
 * thread only once its request line and headers have arrived and a permit is free. Put a reverse proxy in front
 * for connection-level limits.
 */
public final class JdkHttpTransport implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(JdkHttpTransport.class.getName());
    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    private static final byte[] ERROR_500 = "internal error\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ERROR_413 = "request body too large\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ERROR_503 = "server busy\n".getBytes(StandardCharsets.UTF_8);

    static {
        System.getProperties().putIfAbsent("sun.net.httpserver.maxReqTime", "30");
        System.getProperties().putIfAbsent("sun.net.httpserver.idleInterval", "10");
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

        /** Returns loopback, an ephemeral port, path {@code /}, 1 MiB bodies, 256 requests, 2 s grace. */
        public static Config defaults() {
            return new Config(InetAddress.getLoopbackAddress(), 0, "/", 1 << 20, 256, 2);
        }

        /** Returns a copy with another port. */
        public Config withPort(int p) {
            return new Config(bindAddress, p, path, maxBodyBytes, maxConcurrent, graceSeconds);
        }

        /** Returns a copy with another body cap. */
        public Config withMaxBodyBytes(long n) {
            return new Config(bindAddress, port, path, n, maxConcurrent, graceSeconds);
        }

        /** Returns a copy with another concurrency cap. */
        public Config withMaxConcurrent(int n) {
            return new Config(bindAddress, port, path, maxBodyBytes, n, graceSeconds);
        }
    }

    private final ProtocolHandler handler;
    private final Config config;
    private final Semaphore permits;
    private final Set<Thread> inFlight = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private HttpServer server;

    /**
     * Creates a transport; call {@link #start}.
     *
     * @param handler the protocol handler
     * @param config the settings
     */
    public JdkHttpTransport(ProtocolHandler handler, Config config) {
        this.handler = handler;
        this.config = config;
        this.permits = new Semaphore(config.maxConcurrent());
    }

    /**
     * Binds and starts serving.
     *
     * @return the bound port
     * @throws IOException when the address cannot be bound
     */
    public synchronized int start() throws IOException {
        if (server != null) {
            throw new IllegalStateException("already started");
        }
        server = HttpServer.create(new InetSocketAddress(config.bindAddress(), config.port()), 128);
        server.setExecutor(executor);
        server.createContext(config.path(), this::serve);
        server.start();
        return server.getAddress().getPort();
    }

    /** Returns the bound port. */
    public synchronized int port() {
        return server.getAddress().getPort();
    }

    /** Cancels in-flight requests, waits up to the grace period for them, then releases everything. */
    public synchronized void stop() {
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
            fail(ex, 503, ERROR_503);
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
        String cl = ex.getRequestHeaders().getFirst("Content-Length");
        if (cl != null && tooBig(cl)) {
            fail(ex, 413, ERROR_413);
            return;
        }
        var response = new JdkResponse(ex);
        try {
            handler.handle(ex.getRequestMethod(), ProtocolHandler.headers(ex.getRequestHeaders()),
                    new Bounded(ex.getRequestBody(), config.maxBodyBytes()), response);
        } catch (BodyTooLarge e) {
            if (!response.started) {
                fail(ex, 413, ERROR_413);
            }
        } catch (IOException e) {
            if (!response.started) {
                fail(ex, 500, ERROR_500); // header validation or a failed header write; no detail to the client
            } // else the client went away: the cancellation has been delivered through the write
        } catch (RuntimeException | Error e) {
            LOG.log(System.Logger.Level.ERROR, "handler failed: {0}", e.getClass().getName()); // no message, no request data
            if (!response.started) {
                fail(ex, 500, ERROR_500);
            }
        } finally {
            if (response.out != null) {
                try {
                    response.out.close();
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

    private static void fail(HttpExchange ex, int status, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(body);
        }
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
            return read(new byte[(int) Math.min(n, 8192)]); // count what is skipped; skipping is not a way round the cap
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
            headers.forEach(JdkResponse::check);
            var h = ex.getResponseHeaders();
            h.set("Content-Type", contentType);
            headers.forEach(h::add);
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
            if (value == null || value.chars().anyMatch(c -> c == '\r' || c == '\n' || c == 0)) {
                throw new IllegalArgumentException("bad header value");
            }
        }
    }
}
