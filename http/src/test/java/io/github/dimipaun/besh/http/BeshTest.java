package io.github.dimipaun.besh.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.engine.exec.SyncExecutor;
import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.http.jdk.JdkHttpTransport;
import io.github.dimipaun.besh.http.protocol.request.RequestOptions;
import io.github.dimipaun.besh.http.protocol.response.NdjsonEventWriter;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.Authenticator;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import picocli.CommandLine.Command;

class BeshTest {

    @Test
    void startWithoutAnAuthenticatorFailsClosed() {
        Limits limits = DefaultLimits.defaults();
        var stager = new InMemoryFileStager(Demo.KEY, limits, "http://127.0.0.1:1/staging", Duration.ofMinutes(1), Demo.CLOCK);
        assertThatThrownBy(() -> Besh.http(Demo.shell(limits, stager, new SyncExecutor())).start())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("an authenticator is required");
    }

    @Test
    void transportBodyCapIsTheLimitPlusOne() throws Exception {
        int max = 64;
        try (Demo demo = Demo.start(DefaultLimits.builder().maxBodyBytes(max).build(), Duration.ofMillis(100))) {
            String script = "\nusers";
            assertThat(post(demo, script + " ".repeat(max - script.length())).statusCode()).as("exactly the limit").isEqualTo(200);
            assertThat(post(demo, script + " ".repeat(max + 1 - script.length())).statusCode()).as("one over").isEqualTo(413);
        }
    }

    @Test
    void beshRaisesALowTransportCapToTheLimitPlusOne() throws Exception {
        Limits limits = DefaultLimits.builder().maxBodyBytes(64).build();
        var stager = new InMemoryFileStager(Demo.KEY, limits, "http://127.0.0.1:1/staging", Duration.ofMinutes(1), Demo.CLOCK);
        try (Besh besh = Besh.http(Demo.shell(limits, stager, new SyncExecutor())).authenticator(Demo.AUTHENTICATOR)
                .transport(new JdkHttpTransport.Config(java.net.InetAddress.getLoopbackAddress(), 0, "/besh", 10, 256, 2))) {
            int port = besh.start();
            String script = "\nusers";
            assertThat(send(port, script + " ".repeat(64 - script.length()), Demo.TOKEN)).as("not capped at 10").isEqualTo(200);
            // the limit + 1 bytes pass the transport, so the handler's own precedence (401 before 413) applies
            assertThat(send(port, script + " ".repeat(65 - script.length()), "Bearer wrong")).isEqualTo(401);
            assertThat(send(port, script + " ".repeat(66 - script.length()), "Bearer wrong")).as("transport backstop").isEqualTo(413);
        }
    }

    @Test
    void aStagerThatIsNotInMemoryGetsNoStagingEndpoint() throws Exception {
        Limits limits = DefaultLimits.defaults();
        FileStager other = (FileStager) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {FileStager.class}, (proxy, m, args) -> { throw new UnsupportedOperationException(); });
        try (Besh besh = Besh.http(Demo.shell(limits, other, new SyncExecutor())).authenticator(Demo.AUTHENTICATOR)) {
            int port = besh.start();
            var r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/staging/x")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(r.statusCode()).isEqualTo(404);
        }
    }

    @Test
    void aStagingPathWithANonInMemoryStagerLogsAWarning() throws Exception {
        Limits limits = DefaultLimits.defaults();
        FileStager other = (FileStager) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {FileStager.class}, (proxy, m, args) -> { throw new UnsupportedOperationException(); });
        var logger = java.util.logging.Logger.getLogger(Besh.class.getName()); // System.Logger routes here by default
        var messages = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var handler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord r) {
                if (r.getLevel() == java.util.logging.Level.WARNING) {
                    messages.add(r.getMessage());
                }
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        try (Besh besh = Besh.http(Demo.shell(limits, other, new SyncExecutor())).authenticator(Demo.AUTHENTICATOR)) {
            besh.start();
            assertThat(messages).anyMatch(m -> m.contains("stagingPath is set") && m.contains("not the in-memory one"));
        } finally {
            logger.removeHandler(handler);
        }
    }

    private static int send(int port, String body, String auth) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/besh"))
                .header("Authorization", auth).header("Content-Type", "application/x-besh")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    @Test
    void startingTwiceThrows() throws Exception {
        Limits limits = DefaultLimits.defaults();
        var stager = new InMemoryFileStager(Demo.KEY, limits, "http://127.0.0.1:1/staging", Duration.ofMinutes(1), Demo.CLOCK);
        try (Besh besh = Besh.http(Demo.shell(limits, stager, new SyncExecutor())).authenticator(Demo.AUTHENTICATOR)) {
            besh.start();
            assertThatThrownBy(besh::start).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void stagingPathEqualToTheTransportPathFailsBeforeBinding() {
        Limits limits = DefaultLimits.defaults();
        var stager = new InMemoryFileStager(Demo.KEY, limits, "http://127.0.0.1:1/staging", Duration.ofMinutes(1), Demo.CLOCK);
        assertThatThrownBy(() -> Besh.http(Demo.shell(limits, stager, new SyncExecutor()))
                .authenticator(Demo.AUTHENTICATOR).stagingPath("/besh").start())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aBadStagingPathMakesStartThrow() {
        Limits limits = DefaultLimits.defaults();
        var stager = new InMemoryFileStager(Demo.KEY, limits, "http://127.0.0.1:1/staging", Duration.ofMinutes(1), Demo.CLOCK);
        assertThatThrownBy(() -> Besh.http(Demo.shell(limits, stager, new SyncExecutor()))
                .authenticator(Demo.AUTHENTICATOR).stagingPath("no-slash").start())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @Timeout(90)
    void aFailedPingStopsASilentRunAndNeverInterruptsTheHandlerThread() throws Exception {
        var interrupted = new CompletableFuture<Boolean>();
        Shell shell = Shell.builder().command(Silent.class).authorizer(AllowListAuthorizer.of("silent"))
                .auditor(new Auditor() { // the request entry is written on the thread that called run, after the run
                    @Override public void request(RequestEntry e) {
                        interrupted.complete(Thread.currentThread().isInterrupted());
                    }
                    @Override public void command(CommandEntry e) { }
                }).build();
        try (Besh besh = Besh.http(shell).authenticator(Demo.AUTHENTICATOR).stagingPath(null).pingAfter(Duration.ofMillis(100))) {
            int port = besh.start();
            try (var socket = new java.net.Socket("127.0.0.1", port)) {
                socket.getOutputStream().write(("POST /besh HTTP/1.1\r\nHost: x\r\nContent-Type: application/x-besh\r\nAuthorization: "
                        + Demo.TOKEN + "\r\nContent-Length: 7\r\n\r\n\nsilent").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                assertThat(Silent.STARTED.await(20, TimeUnit.SECONDS)).isTrue();
            }
            assertThat(interrupted.get(40, TimeUnit.SECONDS)).isFalse();
            assertThat(Silent.STOPPED.getCount()).as("the command was interrupted").isZero();
        }
    }

    /** Sends nothing for a minute unless it is interrupted. */
    @Command(name = "silent")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.NONE)
    public static class Silent implements ShellCommand {
        static final CountDownLatch STARTED = new CountDownLatch(1);
        static final CountDownLatch STOPPED = new CountDownLatch(1);

        @Override
        public int run(Input in, Output out, Context ctx) {
            STARTED.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                STOPPED.countDown();
            }
            return 0;
        }
    }

    @Test
    void handlerServesWithoutOpeningAPort() throws Exception {
        try (ServerSocket taken = new ServerSocket(0, 0, InetAddress.getLoopbackAddress());
                Besh besh = demo().transport(on(taken))) { // binding would fail
            Reply reply = new Reply();
            call(besh.handler(), "users", reply);
            assertThat(reply.status).isEqualTo(200);
            assertThat(reply.text()).contains("alice", "\"type\":\"end\"");
        }
    }

    @Test
    void theHostsOptionsReachTheMountedHandler() throws Exception {
        String origin = "https://app.example.com";
        try (Besh allowing = demo().options(RequestOptions.defaults().withOrigins(Set.of(origin), false)); Besh plain = demo()) {
            Reply yes = preflight(allowing.handler(), origin);
            assertThat(yes.status).isEqualTo(204);
            assertThat(yes.headers).containsEntry("Access-Control-Allow-Origin", origin);
            Reply no = preflight(plain.handler(), origin);
            assertThat(no.status).isEqualTo(403);
            assertThat(no.headers).doesNotContainKey("Access-Control-Allow-Origin");
        }
    }

    private record Job(String user, String script, Map<String, Object> vars, Set<String> flags) {
    }

    /** The spec's acceptance test 9, then the job itself on a second shell with other limits. */
    @Test
    void aDetachedScriptIsConfirmedHandedOverOnceAndRunByTheJob() throws Exception {
        var requests = new CopyOnWriteArrayList<Auditor.RequestEntry>();
        var commands = new CopyOnWriteArrayList<Auditor.CommandEntry>();
        Auditor auditor = new Auditor() {
            @Override public void request(RequestEntry e) {
                requests.add(e);
            }
            @Override public void command(CommandEntry e) {
                commands.add(e);
            }
        };
        var jobs = new CopyOnWriteArrayList<Job>();
        String script = "company --remove $id";
        String headers = "Var: id=101\nSet: errexit\n";
        try (Besh besh = Besh.http(companies(DefaultLimits.defaults(), auditor)).authenticator(Demo.AUTHENTICATOR)
                .detacher((user, text, vars, flags) -> {
                    jobs.add(new Job(user, text, vars, flags));
                    return "job-" + jobs.size();
                })) {
            int port = besh.start();
            String foreground = token(post(port, headers + "\n" + script));
            String detached = token(post(port, headers + "Detach: true\n\n" + script));
            token(post(port, headers + "Detach: true\nConfirm: " + foreground + "\n\n" + script)); // asked again
            token(post(port, headers + "Confirm: " + detached + "\n\n" + script));
            assertThat(jobs).isEmpty();
            requests.clear(); // the four refusals

            var r = post(port, headers + "Detach: true\nConfirm: " + detached + "\n\n" + script);
            assertThat(r.statusCode()).isEqualTo(200);
            assertThat(r.body()).isEqualTo("{\"type\":\"detached\",\"id\":\"job-1\"}\n"
                    + "{\"type\":\"end\",\"status\":0,\"vars\":{\"id\":101}}\n");
        }
        assertThat(jobs).containsExactly(new Job("alice", script, Map.of("id", 101), Set.of("errexit")));
        assertThat(requests).singleElement().satisfies(e -> assertThat(e.status()).isZero());
        assertThat(commands).as("nothing ran in the request").isEmpty();

        Shell jobShell = companies(DefaultLimits.builder().maxExecutionTime(Duration.ofHours(1)).build(), auditor);
        Job job = jobs.getFirst();
        var out = new ArrayList<Object>();
        jobShell.run(job.user(), job.script(), job.vars(), Map.of(), job.flags(), true, new ResultSink() {
            @Override public boolean record(Record r) {
                return out.add(r.fields());
            }
            @Override public void error(String message) {
                out.add(message);
            }
            @Override public void file(String name, String url) {
                out.add(name);
            }
            @Override public void end(int status, Map<String, Object> vars) {
                out.add(status);
            }
        });
        assertThat(out).containsExactly(Map.of("removed", 101), 0);
        assertThat(requests).as("the hand-over and the run").hasSize(2).allSatisfy(e -> {
            assertThat(e.script()).isEqualTo(script);
            assertThat(e.status()).isZero();
        });
        assertThat(commands).hasSize(1);
    }

    private static Shell companies(Limits limits, Auditor auditor) {
        return Shell.builder().command(Demo.Company.class).authorizer(AllowListAuthorizer.of("company")).limits(limits)
                .auditor(auditor).build();
    }

    private static String token(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(428);
        Matcher m = Pattern.compile("\"token\":\"([^\"]+)\"").matcher(r.body());
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    @Test
    void theDetacherReachesTheMountedHandlerAndWithoutOneDetachIs400() throws Exception {
        var scripts = new ArrayList<String>();
        try (Besh with = demo().detacher((user, script, vars, flags) -> {
            scripts.add(script);
            return "job-1";
        }); Besh none = demo().detacher(null); Besh plain = demo()) {
            ProtocolHandler handler = with.handler();
            Reply yes = new Reply();
            callBody(handler, "Detach: true\n\nusers", yes);
            assertThat(yes.status).isEqualTo(200);
            assertThat(yes.text()).contains("\"id\":\"job-1\"").doesNotContain("alice");
            for (Besh without : List.of(none, plain)) {
                Reply no = new Reply();
                callBody(without.handler(), "Detach: true\n\nusers", no);
                assertThat(no.status).isEqualTo(400);
                assertThat(no.text()).contains("\"where\":\"header\"");
            }
            with.close();
            Reply closed = new Reply();
            callBody(handler, "Detach: true\n\nusers", closed);
            assertThat(closed.status).as("after close").isEqualTo(500);
            assertThat(scripts).containsExactly("users");
        }
    }

    private static Reply preflight(ProtocolHandler handler, String origin) throws IOException {
        Reply reply = new Reply();
        handler.handle("OPTIONS", ProtocolHandler.headers(Map.of("Origin", List.of(origin))), InputStream.nullInputStream(), reply);
        return reply;
    }

    @Test
    void handlerWithoutAnAuthenticatorFailsClosedAndCanBeCalledAgain() {
        try (Besh besh = demo().authenticator(null)) {
            assertThatThrownBy(besh::handler).isInstanceOf(IllegalStateException.class).hasMessage("an authenticator is required");
            assertThat(besh.authenticator(Demo.AUTHENTICATOR).handler()).isNotNull();
        }
    }

    @Test
    void oneBeshServesOnlyOnce() throws Exception {
        try (Besh besh = demo()) {
            besh.handler();
            assertThatThrownBy(besh::handler).isInstanceOf(IllegalStateException.class).hasMessageContaining("already");
            assertThatThrownBy(besh::start).isInstanceOf(IllegalStateException.class).hasMessageContaining("already");
            besh.close(); // a handler that was handed out stays the only one
            assertThatThrownBy(besh::handler).isInstanceOf(IllegalStateException.class).hasMessageContaining("already");
            assertThatThrownBy(besh::start).isInstanceOf(IllegalStateException.class).hasMessageContaining("already");
        }
        try (Besh besh = demo()) {
            besh.start();
            assertThatThrownBy(besh::handler).isInstanceOf(IllegalStateException.class).hasMessageContaining("already");
        }
    }

    @Test
    void aStartedServerCanStartAgainAfterClose() throws Exception {
        try (Besh besh = demo()) {
            besh.start();
            besh.close();
            assertThat(send(besh.start(), "\nusers", Demo.TOKEN)).isEqualTo(200);
        }
    }

    @Test
    void aFailedStartLeavesBeshUnused() throws Exception {
        try (ServerSocket taken = new ServerSocket(0, 0, InetAddress.getLoopbackAddress()); Besh besh = demo().transport(on(taken))) {
            assertThatThrownBy(besh::start).isInstanceOf(BindException.class);
            assertThatThrownBy(besh::start).as("start again").isInstanceOf(BindException.class);
            Reply reply = new Reply();
            call(besh.handler(), "users", reply);
            assertThat(reply.status).isEqualTo(200);
            assertThatThrownBy(besh::start).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aRefusedConfigurationLeavesBeshUnused() {
        try (Besh besh = demo().options(null)) {
            assertThatThrownBy(besh::handler).isInstanceOf(NullPointerException.class);
            assertThatThrownBy(besh::start).isInstanceOf(NullPointerException.class);
            assertThat(besh.options(RequestOptions.defaults()).handler()).isNotNull();
        }
    }

    @Test
    void afterCloseAMountedHandlerAnswers500AndRunsNothing() throws Exception {
        Besh besh = held(Demo.AUTHENTICATOR);
        ProtocolHandler handler = besh.handler();
        besh.close();
        besh.close(); // idempotent
        Reply reply = new Reply();
        call(handler, "held", reply);
        assertThat(reply.status).isEqualTo(500);
        assertThat(Held.started.getCount()).as("the command did not run").isEqualTo(1);
    }

    @Test
    @Timeout(90)
    void aRequestOvertakenByCloseGetsA500AndRunsNothing() throws Exception {
        var arrived = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        Besh besh = held(headers -> {
            arrived.countDown();
            await(closed);
            return Demo.AUTHENTICATOR.authenticate(headers);
        });
        ProtocolHandler handler = besh.handler();
        Reply reply = new Reply();
        var request = onThread(() -> call(handler, "held", reply));
        await(arrived);
        besh.close();
        closed.countDown();
        request.get(40, TimeUnit.SECONDS);
        assertThat(reply.status).isEqualTo(500);
        assertThat(Held.started.getCount()).as("the command did not run").isEqualTo(1);
    }

    @Test
    @Timeout(90)
    void closeStopsThePingsButNotAMountedRunAlreadyGoing() throws Exception {
        Set<Thread> before = pingThreads();
        Besh besh = held(Demo.AUTHENTICATOR);
        ProtocolHandler handler = besh.handler();
        Reply reply = new Reply();
        var request = onThread(() -> call(handler, "held", reply));
        await(Held.started);
        Set<Thread> mine = pingThreads();
        mine.removeAll(before);
        assertThat(mine).as("the scheduler's thread").hasSize(1);
        besh.close();
        for (Thread t : mine) {
            assertThat(t.join(Duration.ofSeconds(20))).as("the scheduler ended").isTrue();
        }
        Held.release.countDown();
        request.get(40, TimeUnit.SECONDS);
        assertThat(Held.interrupted.getCount()).as("the run was left alone").isEqualTo(1);
        assertThat(reply.status).isEqualTo(200);
        assertThat(reply.text()).contains("\"type\":\"end\"");
    }

    @Test
    @Timeout(90)
    void aFailedPingLeavesTheHostsPoolThreadUninterrupted() throws Exception {
        try (Besh besh = held(Demo.AUTHENTICATOR)) {
            ProtocolHandler handler = besh.handler();
            Reply reply = new Reply();
            reply.broken = true;
            var interrupted = new CompletableFuture<Boolean>();
            var request = onThread(() -> { // read in the same task: a pool clears the flag between tasks
                call(handler, "held", reply);
                interrupted.complete(Thread.currentThread().isInterrupted());
            });
            await(Held.interrupted); // the failed ping stopped the command
            Held.release.countDown();
            request.get(40, TimeUnit.SECONDS);
            assertThat(reply.failures.getCount()).isZero();
            assertThat(interrupted.get()).isFalse();
        }
    }

    @Test
    @Timeout(90)
    void aThreadTheHostInterruptedStaysInterruptedAlsoWhenAPingFailsAfterwards() throws Exception {
        for (boolean broken : new boolean[] {false, true}) {
            try (Besh besh = held(Demo.AUTHENTICATOR)) {
                ProtocolHandler handler = besh.handler();
                Reply reply = new Reply();
                var interrupted = new CompletableFuture<Boolean>();
                var request = new FutureTask<Void>(() -> {
                    call(handler, "held", reply);
                    interrupted.complete(Thread.currentThread().isInterrupted());
                    return null;
                });
                Thread host = Thread.ofPlatform().daemon().start(request);
                await(Held.started);
                host.interrupt();
                await(Held.interrupted); // the run was cancelled, but the command goes on until it is released
                if (broken) {
                    reply.broken = true;
                    await(reply.failures);
                }
                Held.release.countDown();
                request.get(40, TimeUnit.SECONDS);
                assertThat(interrupted.get()).as("a ping failed: " + broken).isTrue();
            }
        }
    }

    /** Runs until it is released and ignores interruption, which it reports. */
    @Command(name = "held")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.NONE)
    public static class Held implements ShellCommand {
        static volatile CountDownLatch started;
        static volatile CountDownLatch interrupted;
        static volatile CountDownLatch release;

        @Override
        public int run(Input in, Output out, Context ctx) {
            started.countDown();
            while (true) {
                try {
                    release.await(60, TimeUnit.SECONDS);
                    return 0;
                } catch (InterruptedException e) {
                    interrupted.countDown();
                }
            }
        }
    }

    private static Besh held(Authenticator authenticator) {
        Held.started = new CountDownLatch(1);
        Held.interrupted = new CountDownLatch(1);
        Held.release = new CountDownLatch(1);
        return Besh.http(Shell.builder().command(Held.class).authorizer(AllowListAuthorizer.of("held")).build())
                .authenticator(authenticator).pingAfter(Duration.ofMillis(100));
    }

    private static Besh demo() {
        Limits limits = DefaultLimits.defaults();
        var stager = new InMemoryFileStager(Demo.KEY, limits, "http://127.0.0.1:1/staging", Duration.ofMinutes(1), Demo.CLOCK);
        return Besh.http(Demo.shell(limits, stager, new SyncExecutor())).authenticator(Demo.AUTHENTICATOR);
    }

    private static JdkHttpTransport.Config on(ServerSocket s) {
        return new JdkHttpTransport.Config(InetAddress.getLoopbackAddress(), s.getLocalPort(), "/besh", 1 << 20, 256, 2);
    }

    /** The response of a request handed straight to the handler; {@code broken} makes the client look gone. */
    private static final class Reply extends OutputStream implements ProtocolHandler.Response {
        final CountDownLatch failures = new CountDownLatch(1);
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        volatile int status;
        volatile Map<String, String> headers;
        volatile boolean broken;

        @Override
        public OutputStream start(int status, String contentType, Map<String, String> headers) {
            this.status = status;
            this.headers = headers;
            return this;
        }

        @Override
        public synchronized void write(int b) throws IOException {
            if (broken) {
                failures.countDown();
                throw new IOException("the client is gone");
            }
            bytes.write(b);
        }

        synchronized String text() {
            return bytes.toString(StandardCharsets.UTF_8);
        }
    }

    private static void call(ProtocolHandler handler, String script, Reply reply) throws IOException {
        callBody(handler, "\n" + script, reply);
    }

    private static void callBody(ProtocolHandler handler, String body, Reply reply) throws IOException {
        handler.handle("POST", ProtocolHandler.headers(Map.of("Authorization", List.of(Demo.TOKEN),
                "Content-Type", List.of("application/x-besh"))),
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), reply);
    }

    private interface Task {
        void run() throws Exception;
    }

    private static FutureTask<Void> onThread(Task task) {
        var f = new FutureTask<Void>(() -> {
            task.run();
            return null;
        });
        Thread.ofPlatform().daemon().start(f);
        return f;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(40, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static Set<Thread> pingThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().equals(NdjsonEventWriter.PING_THREAD))
                .collect(java.util.stream.Collectors.toSet());
    }

    private static HttpResponse<String> post(Demo demo, String body) throws Exception {
        return post(demo.port(), body);
    }

    private static HttpResponse<String> post(int port, String body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/besh"))
                .header("Authorization", Demo.TOKEN).header("Content-Type", "application/x-besh")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
