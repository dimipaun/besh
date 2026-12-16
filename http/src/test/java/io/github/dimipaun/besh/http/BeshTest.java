package io.github.dimipaun.besh.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.engine.exec.SyncExecutor;
import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.http.jdk.JdkHttpTransport;
import io.github.dimipaun.besh.http.protocol.response.NdjsonEventWriter;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;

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
    void aBadStagingPathMakesStartThrowAndLeavesNoPingThread() {
        Limits limits = DefaultLimits.defaults();
        var stager = new InMemoryFileStager(Demo.KEY, limits, "http://127.0.0.1:1/staging", Duration.ofMinutes(1), Demo.CLOCK);
        assertThatThrownBy(() -> Besh.http(Demo.shell(limits, stager, new SyncExecutor()))
                .authenticator(Demo.AUTHENTICATOR).stagingPath("no-slash").start())
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Thread.getAllStackTraces().keySet()).noneMatch(t -> t.getName().equals(NdjsonEventWriter.PING_THREAD));
    }

    private static HttpResponse<String> post(Demo demo, String body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(demo.base() + "/besh"))
                .header("Authorization", Demo.TOKEN).header("Content-Type", "application/x-besh")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
