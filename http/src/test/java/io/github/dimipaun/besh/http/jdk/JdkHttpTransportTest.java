package io.github.dimipaun.besh.http.jdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dimipaun.besh.http.stub.FakeProtocolHandler;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JdkHttpTransportTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static HttpResponse<String> post(int port, String body, String... headers) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"))
                .POST(BodyPublishers.ofString(body));
        if (headers.length > 0) {
            b.headers(headers);
        }
        return CLIENT.send(b.build(), BodyHandlers.ofString());
    }

    @Test
    void streamsChunkedResponseWithHandlerStatusAndHeaders() throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> {
            var out = r.start(201, "application/x-ndjson", Map.of("Cache-Control", "no-store"));
            out.write("a\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.write("b\n".getBytes(StandardCharsets.UTF_8));
        };
        try (var t = new JdkHttpTransport(h, JdkHttpTransport.Config.defaults())) {
            var resp = post(t.start(), "x");
            assertEquals(201, resp.statusCode());
            assertEquals("a\nb\n", resp.body());
            assertEquals("no-store", resp.headers().firstValue("cache-control").orElseThrow());
            assertEquals("chunked", resp.headers().firstValue("transfer-encoding").orElseThrow());
        }
    }

    @Test
    void handlerSeesMethodBodyAndDuplicateHeadersInOrder() throws Exception {
        var fake = new FakeProtocolHandler(200, "text/plain", "ok", false);
        try (var t = new JdkHttpTransport(fake, JdkHttpTransport.Config.defaults())) {
            post(t.start(), "script", "Origin", "http://a", "Origin", "http://b", "Content-Type", "x");
            var seen = fake.seen().get(0);
            assertEquals("POST", seen.method());
            assertEquals("script", seen.body());
            assertEquals(List.of("http://a", "http://b"), seen.headers().get("ORIGIN"));
        }
    }

    @Test
    void oversizeContentLengthIs413AndHandlerNeverRuns() throws Exception {
        var fake = new FakeProtocolHandler(200, "text/plain", "ok", false);
        try (var t = new JdkHttpTransport(fake, JdkHttpTransport.Config.defaults().withMaxBodyBytes(10))) {
            assertEquals(413, post(t.start(), "x".repeat(11)).statusCode());
            assertTrue(fake.seen().isEmpty());
        }
    }

    @Test
    void oversizeChunkedBodyIsCutOffWhileReading() throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> in.readAllBytes();
        try (var t = new JdkHttpTransport(h, JdkHttpTransport.Config.defaults().withMaxBodyBytes(10))) {
            var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + t.start() + "/"))
                    .POST(BodyPublishers.ofInputStream(() -> new java.io.ByteArrayInputStream(new byte[100]))).build();
            assertEquals(413, CLIENT.send(req, BodyHandlers.ofString()).statusCode());
        }
    }

    @Test
    void handlerExceptionIs500WithFixedBody() throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> {
            throw new IllegalStateException("secret-detail " + new String(in.readAllBytes()));
        };
        try (var t = new JdkHttpTransport(h, JdkHttpTransport.Config.defaults())) {
            var resp = post(t.start(), "password");
            assertEquals(500, resp.statusCode());
            assertEquals("internal error\n", resp.body());
        }
    }

    @Test
    void crlfInResponseHeaderValueIsRefusedAndNeverSent() throws Exception {
        for (String bad : List.of("a\r\nX-Evil: 1", "a\r\n b", "a\nb")) {
            ProtocolHandler h = (m, hd, in, r) -> r.start(200, "text/plain", Map.of("X-A", bad));
            try (var t = new JdkHttpTransport(h, JdkHttpTransport.Config.defaults())) {
                var resp = post(t.start(), "x");
                assertEquals(500, resp.statusCode());
                assertTrue(resp.headers().firstValue("x-evil").isEmpty());
                assertTrue(resp.headers().firstValue("x-a").isEmpty());
            }
        }
    }

    @Test
    void badHeaderNameIsRefused() throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> r.start(200, "text/plain", Map.of("X A", "v"));
        try (var t = new JdkHttpTransport(h, JdkHttpTransport.Config.defaults())) {
            assertEquals(500, post(t.start(), "x").statusCode());
        }
    }

    @Test
    void stopThenConnectFails() throws Exception {
        var t = new JdkHttpTransport(new FakeProtocolHandler(200, "text/plain", "ok", false),
                JdkHttpTransport.Config.defaults());
        int port = t.start();
        assertEquals(200, post(port, "x").statusCode());
        t.stop();
        assertThrows(IOException.class, () -> post(port, "x"));
        t.stop(); // idempotent
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void concurrencyCapAnswers503() throws Exception {
        var fake = new FakeProtocolHandler(200, "text/plain", "ok", true);
        try (var t = new JdkHttpTransport(fake, JdkHttpTransport.Config.defaults().withMaxConcurrent(1))) {
            int port = t.start();
            var first = CLIENT.sendAsync(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"))
                    .POST(BodyPublishers.noBody()).build(), BodyHandlers.ofInputStream());
            assertTrue(fake.started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(503, post(port, "x").statusCode());
            first.get().body().close();
        }
    }

    @Test
    void mountRejectsAPathWithoutALeadingSlashAndStartStillWorks() throws Exception {
        try (var t = new JdkHttpTransport((ProtocolHandler) (m, hd, in, r) -> { }, JdkHttpTransport.Config.defaults())) {
            assertThrows(IllegalArgumentException.class, () -> t.mount("staging", ex -> { }));
            assertTrue(t.start() > 0);
        }
    }

    @Test
    void aFailedStartReleasesThePortAndAllowsARetry() throws Exception {
        int port;
        try (var s = new java.net.ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress())) {
            port = s.getLocalPort();
        }
        try (var t = new JdkHttpTransport((ProtocolHandler) (m, hd, in, r) -> { }, JdkHttpTransport.Config.defaults().withPort(port))) {
            t.mount("/", ex -> { }); // the same context as the protocol path: createContext throws
            assertThrows(IllegalArgumentException.class, t::start);
            try (var s = new java.net.ServerSocket(port, 0, java.net.InetAddress.getLoopbackAddress())) {
                assertEquals(port, s.getLocalPort()); // not leaked
            }
            var field = JdkHttpTransport.class.getDeclaredField("executor");
            field.setAccessible(true);
            var failed = (java.util.concurrent.ExecutorService) field.get(t);
            assertTrue(failed.isShutdown(), "the failed start's executor is released");
            assertThrows(IllegalArgumentException.class, t::start); // not "already started"
            assertNotSame(failed, field.get(t), "the retry makes a fresh executor");
        }
    }
}
