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
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.engine.exec.SyncExecutor;
import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.http.jdk.JdkHttpTransport;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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

    private static HttpResponse<String> post(Demo demo, String body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(demo.base() + "/besh"))
                .header("Authorization", Demo.TOKEN).header("Content-Type", "application/x-besh")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
