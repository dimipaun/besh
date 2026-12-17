package io.github.dimipaun.besh.http.jdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dimipaun.besh.http.jdk.JdkHttpTransport.Config;
import io.github.dimipaun.besh.http.stub.FakeProtocolHandler;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JdkHttpTransportHardeningTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String JSON_413 = "{\"error\":\"request body too large\"}";

    private static String raw(int port, String request) throws IOException {
        try (var s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            s.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static String get(int port, String target) throws IOException {
        return raw(port, "GET " + target + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
    }

    private static int status(HttpRequest r) throws Exception {
        return CLIENT.send(r, BodyHandlers.ofString()).statusCode();
    }

    private static HttpRequest postTo(int port, String body) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"))
                .timeout(Duration.ofSeconds(5)).POST(BodyPublishers.ofString(body)).build();
    }

    private void drainDoesNotHoldPermits(String contentLength, boolean handlerRuns) throws Exception {
        var ran = new AtomicInteger();
        ProtocolHandler h = (m, hd, in, r) -> {
            ran.incrementAndGet();
            r.start(401, "text/plain", Map.of()); // answers at once, never reads the body
        };
        try (var t = new JdkHttpTransport(h, Config.defaults().withMaxConcurrent(2))) {
            int port = t.start();
            var sockets = new ArrayList<Socket>();
            try {
                for (int i = 0; i < 2; i++) {
                    var s = new Socket("127.0.0.1", port);
                    sockets.add(s);
                    s.getOutputStream().write(("POST / HTTP/1.1\r\nHost: x\r\nContent-Length: " + contentLength
                            + "\r\n\r\nabc").getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                }
                if (handlerRuns) {
                    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (ran.get() < 2 && System.nanoTime() < end) {
                        Thread.sleep(10);
                    }
                    assertEquals(2, ran.get());
                }
                Thread.sleep(300);
                long t0 = System.nanoTime();
                int st = status(postTo(port, "x"));
                assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(3), "legitimate request was delayed");
                assertEquals(401, st, "permits were still held by the unread-body drain");
            } finally {
                for (var s : sockets) {
                    s.close();
                }
            }
        }
    }

    @Test
    void unreadBodyDrainDoesNotHoldPermits() throws Exception {
        drainDoesNotHoldPermits("100000", true);
    }

    @Test
    void earlyOversize413DrainDoesNotHoldPermits() throws Exception {
        drainDoesNotHoldPermits("99999999", false);
    }

    @Test
    void tooLargeIsJson413ForContentLengthAndChunked() throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> in.readAllBytes();
        try (var t = new JdkHttpTransport(h, Config.defaults().withMaxBodyBytes(10))) {
            int port = t.start();
            var cl = CLIENT.send(postTo(port, "x".repeat(11)), BodyHandlers.ofString());
            var chunked = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"))
                    .POST(BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(new byte[100]))).build(),
                    BodyHandlers.ofString());
            for (var resp : List.of(cl, chunked)) {
                assertEquals(413, resp.statusCode());
                assertEquals("application/json", resp.headers().firstValue("content-type").orElseThrow());
                assertEquals(JSON_413, resp.body());
            }
        }
    }

    @Test
    void configIsValidated() {
        var d = Config.defaults();
        ProtocolHandler h = (m, hd, in, r) -> { };
        assertThrows(NullPointerException.class, () -> new Config(null, 0, "/", 1, 1, 1));
        assertThrows(NullPointerException.class, () -> new Config(d.bindAddress(), 0, null, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Config(d.bindAddress(), 0, "besh", 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Config(d.bindAddress(), 0, "/", -1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Config(d.bindAddress(), 0, "/", 1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Config(d.bindAddress(), 0, "/", 1, 1, -1));
        assertThrows(IllegalArgumentException.class, () -> new Config(d.bindAddress(), 70000, "/", 1, 1, 1));
        assertThrows(NullPointerException.class, () -> new JdkHttpTransport(null, d));
        assertThrows(NullPointerException.class, () -> new JdkHttpTransport(h, null));
    }

    @Test
    void stopInterruptsAHandlerBlockedOnALatch() throws Exception {
        var started = new CountDownLatch(1);
        var sawInterrupt = new CountDownLatch(1);
        ProtocolHandler h = (m, hd, in, r) -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                sawInterrupt.countDown();
            }
        };
        var cfg = new Config(InetAddress.getLoopbackAddress(), 0, "/", 1024, 4, 5);
        var t = new JdkHttpTransport(h, cfg);
        int port = t.start();
        try (var s = new Socket("127.0.0.1", port)) {
            s.getOutputStream().write("POST / HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\n\r\n"
                    .getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var stopper = Thread.ofVirtual().start(t::stop);
            assertTrue(sawInterrupt.await(2, TimeUnit.SECONDS), "handler not interrupted before the grace period");
            stopper.join(10_000);
        }
    }

    @Test
    void lifecycleMisuseFailsClearly() throws Exception {
        var t = new JdkHttpTransport(new FakeProtocolHandler(200, "text/plain", "ok", false), Config.defaults());
        assertThrows(IllegalStateException.class, t::port);
        t.start();
        t.stop();
        assertThrows(IllegalStateException.class, t::start);
        assertThrows(IllegalStateException.class, t::port);
    }

    @Test
    void negativeSkipReturnsZero() throws Exception {
        var skipped = new AtomicLong(-1);
        ProtocolHandler h = (m, hd, in, r) -> {
            skipped.set(in.skip(-5));
            r.start(200, "text/plain", Map.of());
        };
        try (var t = new JdkHttpTransport(h, Config.defaults())) {
            assertEquals(200, status(postTo(t.start(), "abc")));
            assertEquals(0, skipped.get());
        }
    }

    private int startWith(String name, String value) throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> r.start(200, "text/plain", Map.of(name, value));
        try (var t = new JdkHttpTransport(h, Config.defaults())) {
            return status(postTo(t.start(), "x"));
        }
    }

    @Test
    void framingAndContentTypeHeadersFromTheMapAreRefused() throws Exception {
        for (String n : List.of("Content-Length", "content-type", "Transfer-Encoding", "Connection")) {
            assertEquals(500, startWith(n, "x"), n);
        }
    }

    @Test
    void controlAndWideCharsInHeaderValuesAreRefusedButTabIsAllowed() throws Exception {
        for (String v : List.of("č", "a\u0001b", "a\u007fb", "a\u0008b", "a\u001fb")) {
            assertEquals(500, startWith("X-A", v), v);
        }
        assertEquals(200, startWith("X-A", "a\tb"));
        ProtocolHandler h = (m, hd, in, r) -> r.start(200, "text/plainč", Map.of());
        try (var t = new JdkHttpTransport(h, Config.defaults())) {
            assertEquals(500, status(postTo(t.start(), "x")));
        }
    }

    @Test
    void noContentStatusAndHeadSendNoBody() throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> {
            var out = r.start("HEAD".equals(m) ? 200 : 204, "text/plain", Map.of());
            out.write("body".getBytes(StandardCharsets.UTF_8));
        };
        try (var t = new JdkHttpTransport(h, Config.defaults())) {
            int port = t.start();
            var base = "http://127.0.0.1:" + port + "/";
            var r204 = CLIENT.send(HttpRequest.newBuilder(URI.create(base)).method("OPTIONS", BodyPublishers.noBody())
                    .timeout(Duration.ofSeconds(5)).build(), BodyHandlers.ofString());
            assertEquals(204, r204.statusCode());
            assertEquals("", r204.body());
            var head = CLIENT.send(HttpRequest.newBuilder(URI.create(base)).method("HEAD", BodyPublishers.noBody())
                    .timeout(Duration.ofSeconds(5)).build(), BodyHandlers.ofString());
            assertEquals(200, head.statusCode());
            assertEquals("", head.body());
            assertTrue(head.headers().firstValue("transfer-encoding").isEmpty());
            String rawHead = raw(port, "HEAD / HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
            assertTrue(!rawHead.toLowerCase().contains("transfer-encoding: chunked"), rawHead);
        }
    }

    @Test
    void aHandlerThatNeverStartsAResponseGets500() throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> { };
        try (var t = new JdkHttpTransport(h, Config.defaults())) {
            assertEquals(500, status(postTo(t.start(), "x")));
        }
    }

    @Test
    void ambiguousOrSignedContentLengthIsRefused() throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> r.start(200, "text/plain", Map.of()).write(in.readAllBytes());
        try (var t = new JdkHttpTransport(h, Config.defaults())) {
            int port = t.start();
            // On modern JDKs the JDK answers duplicate Content-Length and CL+TE itself before the handler runs,
            // so only "Content-Length: +5" exercises the transport check; the status assertion holds for all three.
            for (String framing : List.of("Content-Length: +5\r\n", "Content-Length: 5\r\nContent-Length: 5\r\n",
                    "Content-Length: 5\r\nTransfer-Encoding: chunked\r\n")) {
                String resp = raw(port, "POST / HTTP/1.1\r\nHost: x\r\n" + framing + "Connection: close\r\n\r\nabcde");
                assertTrue(resp.startsWith("HTTP/1.1 400"), framing + " -> " + resp);
            }
            String plus = raw(port, "POST / HTTP/1.1\r\nHost: x\r\nContent-Length: +5\r\n\r\nabcde");
            assertTrue(plus.contains("Content-type: application/json"), plus);
            assertTrue(plus.endsWith("{\"error\":\"bad request\",\"where\":\"header\"}"), plus);
            assertTrue(!plus.toLowerCase().contains("access-control"), plus);
            assertTrue(plus.toLowerCase().contains("connection: close"), plus); // raw() read to EOF: the server closed
            assertEquals(200, status(postTo(port, "abcde")));
        }
    }

    @Test
    void aHandlerThatSneakyThrowsACheckedExceptionGets500() throws Exception {
        ProtocolHandler h = (m, hd, in, r) -> JdkHttpTransportHardeningTest.<RuntimeException>sneaky(new Exception("boom"));
        try (var t = new JdkHttpTransport(h, Config.defaults())) {
            assertEquals(500, status(postTo(t.start(), "x")));
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneaky(Throwable t) throws T {
        throw (T) t;
    }

    @Test
    void servesOnlyTheExactPath() throws Exception {
        var fake = new FakeProtocolHandler(200, "text/plain", "ok", false);
        var cfg = new Config(InetAddress.getLoopbackAddress(), 0, "/besh", 1024, 4, 1);
        try (var t = new JdkHttpTransport(fake, cfg)) {
            int port = t.start();
            assertTrue(get(port, "/besh").startsWith("HTTP/1.1 200"));
            assertTrue(get(port, "/besh?a=b").startsWith("HTTP/1.1 200"));
            for (String p : List.of("/besh/x", "/besh/../x", "/beshfoo", "/besh/")) {
                String resp = get(port, p);
                assertTrue(resp.startsWith("HTTP/1.1 404"), p + " -> " + resp);
            }
            assertEquals(2, fake.seen().size());
        }
        try (var t = new JdkHttpTransport(fake, Config.defaults())) {
            int port = t.start();
            assertTrue(get(port, "/").startsWith("HTTP/1.1 200"));
            assertTrue(get(port, "/x").startsWith("HTTP/1.1 404"));
        }
    }
}
