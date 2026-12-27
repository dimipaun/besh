package io.github.dimipaun.besh.http.demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Confirm;
import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.engine.exec.SyncExecutor;
import io.github.dimipaun.besh.http.Besh;
import io.github.dimipaun.besh.http.jdk.JdkHttpTransport;
import io.github.dimipaun.besh.http.protocol.request.RequestOptions;
import io.github.dimipaun.besh.http.staging.InMemoryStagingEndpoint;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.spi.Authenticator;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * The demo host of the protocol fixtures: the commands they use, a fixed clock and confirm key (so placeholders and
 * tokens resolve the same on every run) and a real {@link Besh} server on loopback. Its command signals are static
 * because the registry instantiates command classes itself; each {@link #start} resets them, so tests must not overlap.
 */
public final class Demo implements AutoCloseable {
    public static final byte[] KEY = "demo-key-not-secret-0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    public static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
    public static final String TOKEN = "Bearer test-token-not-secret";
    /** What a client uploads for any {@code @file}: what the fixtures' scripts (with {@code --header}) turn into alice and bob. */
    public static final String CSV = "name,role\nalice,admin\nbob,viewer\n";

    /** Set by {@code slow-count} when it learns it was cancelled (a failed write or an interrupt). */
    public static volatile CountDownLatch stopped = new CountDownLatch(1);
    /** Set when {@code slow-count} ran to its natural end. */
    public static final AtomicBoolean completed = new AtomicBoolean();
    private static volatile Duration gap = Duration.ofMillis(1500);

    private final Besh besh;
    private final int port;
    private final Runnable stopHost;

    private Demo(Besh besh, int port, Runnable stopHost) {
        this.besh = besh;
        this.port = port;
        this.stopHost = stopHost;
    }

    /** Accepts the fixtures' bearer token as user {@code alice}. */
    public static final Authenticator AUTHENTICATOR =
            h -> h.getOrDefault("Authorization", List.of()).contains(TOKEN) ? Optional.of("alice") : Optional.empty();

    /** Builds the demo shell with the fixtures' commands over the given limits and stager. */
    public static Shell shell(Limits limits, FileStager stager, Executor executor) {
        return Shell.builder().command(Users.class).command(SlowCount.class).command(Purge.class).command(Company.class)
                .authorizer(AllowListAuthorizer.of("users", "slow-count", "purge", "company", "cat", "t2r", "head", "select"))
                .limits(limits).stager(stager).executor(executor).build();
    }

    /** {@code users}: two users, and a warning when the script's {@code limit} variable is 2 (fixture 01 shows it, 06 and 09 do not). */
    @Command(name = "users")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.RECORDS)
    public static class Users implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            if (!out.emit(Record.of("name", "alice", "role", "admin")) || !out.emit(Record.of("name", "bob", "role", "viewer"))) {
                return 0;
            }
            if (ctx.variables().get("limit") instanceof Number n && n.intValue() == 2) {
                out.err("warning: carol has no role");
            }
            return 0;
        }
    }

    /** {@code slow-count}: n=1, silence for the gap, then n=2. Cancellation is reported through {@link #stopped}. */
    @Command(name = "slow-count")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.RECORDS)
    public static class SlowCount implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            CountDownLatch stop = stopped;
            if (!out.emit(Record.of("n", 1))) {
                stop.countDown();
                return 0;
            }
            long end = System.nanoTime() + gap.toNanos();
            try {
                while (System.nanoTime() < end) {
                    if (ctx.isCancelled()) {
                        stop.countDown();
                        return 0;
                    }
                    Thread.sleep(20); // the command's own pacing, not a synchronisation
                }
            } catch (InterruptedException e) {
                stop.countDown();
                return 0;
            }
            if (!out.emit(Record.of("n", 2))) {
                stop.countDown();
                return 0;
            }
            completed.set(true);
            return 0;
        }
    }

    /** {@code purge}: counts its records; needs the user's confirmation (fixture 04). */
    @Command(name = "purge")
    @Accepts(InputKind.RECORDS)
    @Emits(OutputKind.RECORDS)
    @Confirm("Delete every listed user?")
    public static class Purge implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            int n = 0;
            while (in.read() != null) {
                n++;
            }
            out.emit(Record.of("purged", n));
            return 0;
        }
    }

    /** {@code company}: {@code --info} is a read, {@code --remove} needs the user's confirmation (fixture 18). */
    @Command(name = "company")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.RECORDS)
    public static class Company implements ShellCommand, ConfirmWhen {
        @Option(names = "--info") Integer info;
        @Option(names = "--remove") Integer remove;

        @Override
        public Optional<String> confirmPrompt() {
            return Optional.ofNullable(remove).map(id -> "Remove company " + id + "?");
        }

        @Override
        public int run(Input in, Output out, Context ctx) {
            out.emit(remove != null ? Record.of("removed", remove) : Record.of("company", info));
            return 0;
        }
    }

    /** Runs the stages one after another and reports upstream errors after the records (fixture 01's order). */
    private static final class ErrorsLast implements Executor {
        @Override
        public int execute(List<Stage> stages, Output out, boolean pipefail) {
            List<String> errs = Collections.synchronizedList(new ArrayList<>());
            int status = new SyncExecutor().execute(stages, new Output() {
                @Override public boolean emit(Record r) {
                    return out.emit(r);
                }

                @Override public boolean print(String line) {
                    return out.print(line);
                }

                @Override public void err(String m) {
                    errs.add(m);
                }
            }, pipefail);
            errs.forEach(out::err);
            return status;
        }
    }

    /** Returns the executor that reports upstream errors after the records. */
    public static Executor errorsLast() {
        return new ErrorsLast();
    }

    /** Starts a server whose pipelines report upstream errors after the records. */
    public static Demo start(Limits limits, Duration slowGap) throws IOException {
        return start(limits, new ErrorsLast(), slowGap);
    }

    /**
     * Starts a server.
     *
     * @param limits the one limits object of the shell, the stager and the endpoint
     * @param executor how pipelines run
     * @param slowGap the silence of {@code slow-count} between n=1 and n=2
     * @return the running demo
     * @throws IOException when the port cannot be bound
     */
    public static Demo start(Limits limits, Executor executor, Duration slowGap) throws IOException {
        return start(limits, executor, slowGap, Set.of());
    }

    /** Starts a server that pages of the given origins may call; the other parameters are those of the overload above. */
    public static Demo start(Limits limits, Executor executor, Duration slowGap, Set<String> origins) throws IOException {
        int port = reset(slowGap);
        Besh besh = besh(limits, stager(limits, port), executor, port, origins);
        besh.start();
        return new Demo(besh, port, () -> { });
    }

    /**
     * Mounts {@link Besh#handler} in a server the host owns: a second JDK server with a fixed pool of platform threads
     * and no body cap of its own. The steps are those of the servlet example in docs/embedding.md.
     *
     * @param limits the one limits object of the shell, the stager and the endpoint
     * @param slowGap the silence of {@code slow-count} between n=1 and n=2
     * @return the running demo
     * @throws IOException when the port cannot be bound
     */
    public static Demo mounted(Limits limits, Duration slowGap) throws IOException {
        int port = reset(slowGap);
        var stager = stager(limits, port);
        Besh besh = besh(limits, stager, new ErrorsLast(), port, Set.of());
        ProtocolHandler handler = besh.handler();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        server.setExecutor(pool);
        server.createContext("/besh", ex -> serve(handler, ex));
        server.createContext("/staging", new InMemoryStagingEndpoint(stager, limits)); // handler() mounts no staging
        server.start();
        return new Demo(besh, port, () -> {
            server.stop(0);
            pool.shutdownNow();
        });
    }

    private static void serve(ProtocolHandler handler, HttpExchange ex) throws IOException {
        try (ex) {
            handler.handle(ex.getRequestMethod(), ProtocolHandler.headers(ex.getRequestHeaders()), ex.getRequestBody(),
                    (status, type, headers) -> {
                        ex.getResponseHeaders().set("Content-Type", type);
                        headers.forEach(ex.getResponseHeaders()::add);
                        ex.sendResponseHeaders(status, status == 204 ? -1 : 0);
                        return ex.getResponseBody();
                    });
        }
    }

    /** Resets the command signals and returns a free port: the stager's URLs need it before the server is bound. */
    private static int reset(Duration slowGap) throws IOException {
        stopped = new CountDownLatch(1);
        completed.set(false);
        gap = slowGap;
        try (ServerSocket s = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    private static FileStager stager(Limits limits, int port) {
        return new InMemoryFileStager(KEY, limits, "http://127.0.0.1:" + port + "/staging", Duration.ofMinutes(10), CLOCK);
    }

    private static Besh besh(Limits limits, FileStager stager, Executor executor, int port, Set<String> origins) {
        return Besh.http(shell(limits, stager, executor))
                .authenticator(AUTHENTICATOR)
                .detacher((user, script, vars, flags) -> "job-1") // fixture 19 shows this id; nothing runs the job
                .options(RequestOptions.defaults().withConfirmKey(KEY).withClock(CLOCK).withOrigins(origins, false))
                .transport(new JdkHttpTransport.Config(InetAddress.getLoopbackAddress(), port, "/besh", 1 << 20, 256, 2))
                .pingAfter(Duration.ofMillis(500));
    }

    /** Returns the server's base URL, without a path. */
    public String base() {
        return "http://127.0.0.1:" + port;
    }

    public int port() {
        return port;
    }

    @Override
    public void close() {
        besh.close();
        stopHost.run();
    }

    /** A raw streaming POST, to read some events and then drop the connection. */
    public static final class Stream implements AutoCloseable {
        private final Socket socket;
        private final BufferedReader in;

        public Stream(Demo d, String script) throws IOException {
            socket = new Socket("127.0.0.1", d.port);
            byte[] body = ("\n" + script).getBytes(StandardCharsets.UTF_8);
            socket.getOutputStream().write(("POST /besh HTTP/1.1\r\nHost: x\r\nContent-Type: application/x-besh\r\nAuthorization: "
                    + TOKEN + "\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().write(body);
            socket.getOutputStream().flush();
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        }

        /** Returns the next NDJSON event line, skipping the status line, headers and chunk framing. */
        public String nextEvent() throws IOException {
            for (String l; (l = in.readLine()) != null;) {
                if (l.startsWith("{")) {
                    return l;
                }
            }
            throw new IOException("stream ended before an event");
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
