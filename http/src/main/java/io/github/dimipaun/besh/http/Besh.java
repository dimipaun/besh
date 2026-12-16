package io.github.dimipaun.besh.http;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.http.jdk.JdkHttpTransport;
import io.github.dimipaun.besh.http.protocol.request.DefaultProtocolHandler;
import io.github.dimipaun.besh.http.protocol.request.EventSinkFactory;
import io.github.dimipaun.besh.http.protocol.request.RequestOptions;
import io.github.dimipaun.besh.http.protocol.response.NdjsonEventWriter;
import io.github.dimipaun.besh.http.staging.InMemoryStagingEndpoint;
import io.github.dimipaun.besh.spi.Authenticator;
import io.github.dimipaun.besh.spi.Limits;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Serves a {@link Shell} over HTTP: the request handler, the NDJSON writer (with pings and cancel-on-write-failure),
 * the JDK transport and the test-grade staging endpoint, all sharing the shell's one {@link Limits} and stager.
 * Configure, then {@link #start}; the authenticator is required (no default: an unauthenticated server fails closed).
 *
 * <p>The staging endpoint serves the shell's in-memory stager, so build that stager with the public URL
 * {@code http://host:port} + {@link #stagingPath} (default {@code /staging}). A host with a cloud stager calls
 * {@code stagingPath(null)} and mounts nothing.
 */
public final class Besh implements AutoCloseable {
    private final Shell shell;
    private Authenticator authenticator;
    private RequestOptions options = RequestOptions.defaults();
    private JdkHttpTransport.Config transport = new JdkHttpTransport.Config(
            java.net.InetAddress.getLoopbackAddress(), 0, "/besh", 1 << 20, 256, 2);
    private String stagingPath = "/staging";
    private Duration pingAfter = NdjsonEventWriter.PING_AFTER;
    private JdkHttpTransport running;
    private ScheduledExecutorService scheduler;

    private Besh(Shell shell) {
        this.shell = shell;
    }

    /**
     * Starts configuring an HTTP server for a shell.
     *
     * @param shell the shell to serve
     * @return the unstarted server
     */
    public static Besh http(Shell shell) {
        return new Besh(shell);
    }

    /** Sets how callers are identified (required). */
    public Besh authenticator(Authenticator a) {
        this.authenticator = a;
        return this;
    }

    /** Sets the CORS, confirm-key and clock settings. */
    public Besh options(RequestOptions o) {
        this.options = o;
        return this;
    }

    /** Sets the bind address, port and path; its body cap is raised to the shell's body limit plus one if lower. */
    public Besh transport(JdkHttpTransport.Config c) {
        this.transport = c;
        return this;
    }

    /** Sets where the staging endpoint is mounted; null mounts none. */
    public Besh stagingPath(String path) {
        this.stagingPath = path;
        return this;
    }

    /** Sets the silence after which a ping is sent (default 5 s). */
    public Besh pingAfter(Duration d) {
        this.pingAfter = d;
        return this;
    }

    /**
     * Binds and starts serving.
     *
     * @return the bound port
     * @throws IOException when the address cannot be bound
     */
    public synchronized int start() throws IOException {
        if (authenticator == null) {
            throw new IllegalStateException("an authenticator is required");
        }
        Limits limits = shell.limits();
        // the handler must read one byte past its own cap to answer the 413 itself, so the transport cap stays above it
        long cap = limits.maxBodyBytes() == Long.MAX_VALUE ? Long.MAX_VALUE : limits.maxBodyBytes() + 1;
        JdkHttpTransport.Config c = transport.maxBodyBytes() >= cap ? transport : transport.withMaxBodyBytes(cap);
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "besh-ping");
            t.setDaemon(true);
            return t;
        });
        Duration ping = pingAfter;
        EventSinkFactory sinks = (body, text) -> {
            var w = new NdjsonEventWriter(body, limits, text, System::nanoTime, ping);
            w.schedule(scheduler);
            Thread handler = Thread.currentThread(); // a failed write interrupts it: the engine's cancel signal
            w.onCancel(handler::interrupt);
            return w;
        };
        JdkHttpTransport t = new JdkHttpTransport(
                new DefaultProtocolHandler(shell, authenticator, shell.stager(), limits, sinks, options), c);
        if (stagingPath != null) {
            t.mount(stagingPath, new InMemoryStagingEndpoint(shell.stager(), limits));
        }
        try {
            int port = t.start();
            running = t;
            return port;
        } catch (IOException | RuntimeException e) {
            scheduler.shutdownNow();
            throw e;
        }
    }

    @Override
    public synchronized void close() {
        if (running != null) {
            running.stop();
            running = null;
            scheduler.shutdownNow();
        }
    }
}
