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
import io.github.dimipaun.besh.staging.InMemoryFileStager;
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
 * {@code http://host:port} + {@link #stagingPath} (default {@code /staging}). With any other stager nothing is
 * mounted: a host that wraps the in-memory stager gets no {@code /staging} (404), so call {@code stagingPath(null)} and
 * hand out your own URLs.
 */
public final class Besh implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(Besh.class.getName());
    private static final String PING_THREAD = NdjsonEventWriter.PING_THREAD;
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

    /**
     * Sets how callers are identified (required).
     *
     * @param a the authenticator
     * @return this
     */
    public Besh authenticator(Authenticator a) {
        this.authenticator = a;
        return this;
    }

    /**
     * Sets the CORS, confirm-key and clock settings.
     *
     * @param o the options
     * @return this
     */
    public Besh options(RequestOptions o) {
        this.options = o;
        return this;
    }

    /**
     * Sets the bind address, port and path; its body cap is raised to the shell's body limit plus one if lower.
     *
     * @param c the transport settings
     * @return this
     */
    public Besh transport(JdkHttpTransport.Config c) {
        this.transport = c;
        return this;
    }

    /**
     * Sets where the staging endpoint is mounted; null mounts none.
     *
     * @param path the mount path, or null
     * @return this
     */
    public Besh stagingPath(String path) {
        this.stagingPath = path;
        return this;
    }

    /**
     * Sets the silence after which a ping is sent (default 5 s).
     *
     * @param d the silence
     * @return this
     */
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
        if (running != null) {
            throw new IllegalStateException("already started");
        }
        if (stagingPath != null && stagingPath.equals(transport.path())) {
            throw new IllegalStateException("stagingPath must differ from the transport path");
        }
        if (authenticator == null) {
            throw new IllegalStateException("an authenticator is required");
        }
        Limits limits = shell.limits();
        if (stagingPath != null && !(shell.stager() instanceof InMemoryFileStager)) {
            LOG.log(System.Logger.Level.WARNING, "stagingPath is set but the shell's stager is not the in-memory one: no staging endpoint is mounted");
        }
        // the handler must read one byte past its own cap to answer the 413 itself, so the transport cap stays above it
        long cap = limits.maxBodyBytes() == Long.MAX_VALUE ? Long.MAX_VALUE : limits.maxBodyBytes() + 1;
        JdkHttpTransport.Config c = transport.maxBodyBytes() >= cap ? transport : transport.withMaxBodyBytes(cap);
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, PING_THREAD);
            t.setDaemon(true);
            return t;
        });
        Duration ping = pingAfter;
        EventSinkFactory sinks = (body, text) -> {
            var w = new NdjsonEventWriter(body, limits, text, System::nanoTime, ping);
            w.schedule(scheduler);
            Thread handler = Thread.currentThread();
            // only a ping's failed write (a silent pipeline) needs the interrupt; a cancel from a stage or handler thread
            // (output limit, failed write) already stops that thread, and interrupting would break the chunked stream
            w.onCancel(() -> {
                if (Thread.currentThread().getName().equals(PING_THREAD)) {
                    handler.interrupt();
                }
            });
            return w;
        };
        JdkHttpTransport t = new JdkHttpTransport(
                new DefaultProtocolHandler(shell, authenticator, shell.stager(), limits, sinks, options), c);
        try { // mount inside the try so a bad stagingPath still releases the scheduler
            if (stagingPath != null && shell.stager() instanceof InMemoryFileStager) { // a cloud stager has no endpoint here
                t.mount(stagingPath, new InMemoryStagingEndpoint(shell.stager(), limits));
            }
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
