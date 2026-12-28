package io.github.dimipaun.besh.http;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.http.jdk.JdkHttpTransport;
import io.github.dimipaun.besh.http.protocol.request.DefaultProtocolHandler;
import io.github.dimipaun.besh.http.protocol.request.EventSinkFactory;
import io.github.dimipaun.besh.http.protocol.request.RequestOptions;
import io.github.dimipaun.besh.http.protocol.response.NdjsonEventWriter;
import io.github.dimipaun.besh.http.staging.InMemoryStagingEndpoint;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import io.github.dimipaun.besh.spi.Authenticator;
import io.github.dimipaun.besh.spi.Detacher;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Serves a {@link Shell} over HTTP: the request handler, the NDJSON writer (with pings and cancel-on-write-failure),
 * the JDK transport and the test-grade staging endpoint, all sharing the shell's one {@link Limits} and stager.
 * Configure, then {@link #start}, or mount {@link #handler} in a server you already have; the authenticator is
 * required (no default: an unauthenticated server fails closed).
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
    private Detacher detacher; // null: Detach and a trailing & are refused
    private JdkHttpTransport.Config transport = new JdkHttpTransport.Config(
            java.net.InetAddress.getLoopbackAddress(), 0, "/besh", 1 << 20, 256, 2);
    private String stagingPath = "/staging";
    private Duration pingAfter = NdjsonEventWriter.PING_AFTER;
    private JdkHttpTransport running;
    private ScheduledExecutorService scheduler; // not null: started, or a handler was taken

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
     * Sets who takes over the scripts that clients send with {@code Detach: true} or that end in {@code &}, to run
     * them in the background. Without one, the default, both are a 400. Read what {@link Detacher} asks of the host
     * before setting it.
     *
     * @param d the detacher, or null for none
     * @return this
     */
    public Besh detacher(Detacher d) {
        this.detacher = d;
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
     * Binds and starts serving. A start that fails leaves this unused: correct the cause, then call this or
     * {@link #handler} again. After {@link #close} a started server can be started again.
     *
     * @return the bound port
     * @throws IOException when the address cannot be bound
     * @throws IllegalStateException when this is started or {@link #handler} was called, or without an authenticator
     */
    public synchronized int start() throws IOException {
        requireUnused();
        if (stagingPath != null && stagingPath.equals(transport.path())) {
            throw new IllegalStateException("stagingPath must differ from the transport path");
        }
        ProtocolHandler handler = wire();
        try { // everything after the wiring is inside the try, so a bad stagingPath still releases the scheduler
            Limits limits = shell.limits();
            boolean staging = stagingPath != null && shell.stager() instanceof InMemoryFileStager; // a cloud stager has no endpoint here
            if (stagingPath != null && !staging) {
                LOG.log(System.Logger.Level.WARNING, "stagingPath is set but the shell's stager is not the in-memory one: no staging endpoint is mounted");
            }
            // the handler must read one byte past its own cap to answer the 413 itself, so the transport cap stays above it
            long cap = limits.maxBodyBytes() == Long.MAX_VALUE ? Long.MAX_VALUE : limits.maxBodyBytes() + 1;
            JdkHttpTransport t = new JdkHttpTransport(handler,
                    transport.maxBodyBytes() >= cap ? transport : transport.withMaxBodyBytes(cap));
            if (staging) {
                t.mount(stagingPath, new InMemoryStagingEndpoint(shell.stager(), limits));
            }
            int port = t.start();
            running = t;
            return port;
        } finally {
            if (running == null) {
                scheduler.shutdownNow();
                scheduler = null;
            }
        }
    }

    /**
     * Returns the handler {@link #start} would serve, to mount in a server the host already has; no port is opened
     * (docs/embedding.md, "Mounting in an existing server"). The transport settings and {@link #stagingPath} are not
     * used: the host sets its own path, body cap and connection limits, and serves the staged files itself. Set
     * everything else before this call; later changes have no effect on the handler.
     *
     * <p>A handler can be taken once: afterwards this method and {@link #start} throw, also after {@link #close},
     * because a second handler would count concurrent requests on its own. A call that throws leaves this unused.
     *
     * <p>{@code handle} holds the calling thread until the run ends. Besh never interrupts that thread; when the host
     * does, the run is cancelled and the interrupt is still set when {@code handle} returns.
     *
     * @return the handler; safe for concurrent requests
     * @throws IllegalStateException when this is started or a handler was taken, or without an authenticator
     */
    public synchronized ProtocolHandler handler() {
        requireUnused();
        return wire();
    }

    private void requireUnused() {
        if (scheduler != null) {
            throw new IllegalStateException("already started, or handler() was already called");
        }
    }

    /** Builds the handler and its ping scheduler; the scheduler is kept only when nothing threw. */
    private ProtocolHandler wire() {
        if (authenticator == null) {
            throw new IllegalStateException("an authenticator is required");
        }
        Limits limits = shell.limits();
        Duration ping = pingAfter;
        ScheduledExecutorService pings = Executors.newSingleThreadScheduledExecutor(r -> { // no thread before the first request
            Thread t = new Thread(r, PING_THREAD);
            t.setDaemon(true);
            return t;
        });
        EventSinkFactory sinks = (body, text) -> {
            var w = new NdjsonEventWriter(body, limits, text, System::nanoTime, ping);
            w.schedule(pings); // throws after close(): the request gets its 500 before any command runs
            return w;
        };
        ProtocolHandler handler = new DefaultProtocolHandler(shell, authenticator, shell.stager(), limits, sinks, options,
                detacher);
        scheduler = pings;
        return handler;
    }

    /**
     * Stops serving. A server from {@link #start} is stopped and its requests are cancelled.
     *
     * <p>A handler from {@link #handler} is closed for good: a request that would run, detach or complete a script gets
     * a 500 and no command runs, also for one that arrives while this method runs; one refused before that point (such
     * as a 401 or a 428) still gets its refusal. The authorizer, the stager and the completers may still be called, so
     * close this before the resources they use. A run already going is not cancelled: it goes on,
     * but without pings, so a silent one no longer notices that its client left. The time limit may not end it either:
     * the default executor never interrupts a command at the limit, so one that neither emits nor checks
     * {@code isCancelled()} runs past it. To stop a run, interrupt the thread that called {@code handle}; the
     * interrupt is passed on to the command, which must heed it. Stop routing requests to the handler before closing.
     *
     * <p>Scripts already handed to the {@link Detacher} are the host's: this does not stop them.
     */
    @Override
    public synchronized void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        if (running != null) {
            running.stop();
            running = null;
            scheduler = null; // may start again; a handed-out handler may not, so it keeps the closed one
        }
    }
}
