package io.github.dimipaun.besh.http.staging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import com.sun.net.httpserver.HttpServer;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 20, threadMode = SEPARATE_THREAD)
class InMemoryStagingEndpointTest {
    private static final byte[] KEY = "test-key-not-secret-0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final long CAP = 100;

    private static final class MutableClock extends Clock {
        volatile Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId z) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final MutableClock clock = new MutableClock();
    private final HttpClient http = HttpClient.newHttpClient();
    private HttpServer server;
    private InMemoryFileStager stager;
    private String base;
    private Limits limits;

    @BeforeEach
    void start() throws IOException {
        limits = (Limits) Proxy.newProxyInstance(Limits.class.getClassLoader(), new Class<?>[] {Limits.class},
            (p, m, a) -> switch (m.getName()) {
                case "maxStagedObjectBytes" -> CAP;
                case "maxStagedObjectsPerUser" -> 100;
                case "maxStagedBytesPerUser" -> 100_000L;
                default -> throw new UnsupportedOperationException(m.getName());
            });
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/staging";
        stager = new InMemoryFileStager(KEY, limits, base, Duration.ofMinutes(10), clock);
        server.createContext("/staging", new InMemoryStagingEndpoint(stager, limits));
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpResponse<String> send(String method, String url, byte[] body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create(url));
        b.method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(body));
        return http.send(b.build(), BodyHandlers.ofString());
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private void stageObject(String user, String name, String content) throws IOException {
        try (var o = stager.createForWriting(user, name)) { o.write(bytes(content)); }
    }

    private void assertNoOracle(HttpResponse<String> r) {
        assertThat(r.statusCode()).isEqualTo(404);
        assertThat(r.body()).isEqualTo("not found");
    }

    @Test
    void putThenResolve() throws Exception {
        var t = stager.mintUpload("alice");
        var r = send("PUT", t.url(), bytes("hello"));
        assertThat(r.statusCode()).isEqualTo(204);
        assertThat(new String(stager.openForReading("alice", t.handle()).readAllBytes(), StandardCharsets.UTF_8))
            .isEqualTo("hello");
    }

    @Test
    void downloadRoundTrip() throws Exception {
        stageObject("alice", "out.txt", "payload");
        var r = send("GET", stager.mintDownload("alice", "out.txt").url() + "?x=1#frag", null);
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).isEqualTo("payload");
        assertThat(r.headers().firstValue("Content-Type")).hasValue("application/octet-stream");
        assertThat(r.headers().firstValue("Content-Length")).hasValue("7");
        assertThat(r.headers().firstValue("Content-Disposition")).hasValue("attachment");
        assertThat(r.headers().firstValue("Content-Security-Policy")).hasValue("sandbox");
    }

    @Test
    void foreignHandleRefused() throws Exception {
        var other = new InMemoryFileStager("other-key-not-secret-0123456789abcdef".getBytes(StandardCharsets.UTF_8),
            limits, base, Duration.ofMinutes(10), clock);
        assertNoOracle(send("PUT", other.mintUpload("alice").url(), bytes("x")));
        assertNoOracle(send("GET", other.mintDownload("alice", "f").url(), null));
    }

    @Test
    void expiredHandleRefused() throws Exception {
        var t = stager.mintUpload("alice");
        clock.now = clock.now.plus(Duration.ofMinutes(11));
        assertNoOracle(send("PUT", t.url(), bytes("x")));
    }

    @Test
    void tamperedSignatureRefusedForEveryAlternateLastChar() throws Exception {
        var t = stager.mintUpload("alice");
        char last = t.handle().charAt(t.handle().length() - 1);
        String stem = t.handle().substring(0, t.handle().length() - 1);
        int tried = 0;
        for (char c : "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()) {
            if (c != last) {
                assertNoOracle(send("PUT", base + "/" + stem + c, bytes("x")));
                tried++;
            }
        }
        assertThat(tried).isEqualTo(63);
        assertThat(send("PUT", t.url(), bytes("x")).statusCode()).isEqualTo(204); // the real one was not burned
    }

    @Test
    void badPathsAreIndistinguishable() throws Exception {
        var t = stager.mintUpload("alice");
        for (String path : List.of("/" + t.handle() + "/extra", "/x/" + t.handle(), "/%2F" + t.handle(),
                "/..%2F" + t.handle(), "/" + t.handle().replace(".", "%2E"), "/..", "/.", "/", "//" + t.handle(),
                "/" + t.handle() + "%2Fx", "/a".repeat(1) + "x".repeat(3000))) {
            assertNoOracle(send("PUT", base + path, bytes("x")));
        }
        assertThat(send("PUT", "http://127.0.0.1:" + server.getAddress().getPort() + "/staging../"
            + t.handle(), bytes("x")).statusCode()).isEqualTo(404); // outside the context: the JDK answers
        assertThat(send("PUT", t.url(), bytes("x")).statusCode()).isEqualTo(204);
    }

    @Test
    void oversizeContentLengthIs413BeforeReadingAndKeepsTheHandle() throws Exception {
        var t = stager.mintUpload("alice");
        assertThat(send("PUT", t.url(), new byte[(int) CAP + 1]).statusCode()).isEqualTo(413);
        assertThat(send("PUT", t.url(), bytes("x")).statusCode()).isEqualTo(204);
    }

    @Test
    void exactCapBodyAccepted() throws Exception {
        assertThat(send("PUT", stager.mintUpload("alice").url(), new byte[(int) CAP]).statusCode()).isEqualTo(204);
    }

    @Test
    void chunkedOversizeBodyIs413AndSpendsTheHandle() throws Exception {
        var t = stager.mintUpload("alice");
        var req = HttpRequest.newBuilder(URI.create(t.url()))
            .PUT(BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(new byte[(int) CAP * 50]))).build();
        assertThat(http.send(req, BodyHandlers.ofString()).statusCode()).isEqualTo(413);
        assertThat(send("PUT", t.url(), bytes("x")).statusCode()).isEqualTo(409);
    }

    @Test
    void doublePutIs409() throws Exception {
        var t = stager.mintUpload("alice");
        assertThat(send("PUT", t.url(), bytes("a")).statusCode()).isEqualTo(204);
        var r = send("PUT", t.url(), bytes("b"));
        assertThat(r.statusCode()).isEqualTo(409);
        assertThat(r.body()).isEqualTo("already used");
        assertThat(new String(stager.openForReading("alice", t.handle()).readAllBytes(), StandardCharsets.UTF_8))
            .isEqualTo("a");
    }

    @Test
    void wrongDirectionRefused() throws Exception {
        stageObject("alice", "f", "data");
        assertNoOracle(send("GET", stager.mintUpload("alice").url(), null));
        assertNoOracle(send("PUT", stager.mintDownload("alice", "f").url(), bytes("x")));
    }

    @Test
    void getOfAnUploadlessDownloadHandleIs404() throws Exception {
        assertNoOracle(send("GET", stager.mintDownload("alice", "missing").url(), null));
    }

    @Test
    void otherMethodsAre405WithAllow() throws Exception {
        String url = stager.mintUpload("alice").url();
        for (String m : List.of("POST", "DELETE", "HEAD", "OPTIONS", "PATCH")) {
            var r = send(m, url, m.equals("POST") || m.equals("PATCH") ? bytes("x") : null);
            assertThat(r.statusCode()).as(m).isEqualTo(405);
            assertThat(r.headers().firstValue("Allow")).as(m).hasValue("GET, PUT");
        }
    }

    @Test
    void everyResponseCarriesSecurityHeadersAndNoCors() throws Exception {
        stageObject("alice", "f", "data");
        var t = stager.mintUpload("alice");
        List<HttpResponse<String>> all = List.of(
            send("PUT", t.url(), bytes("x")), send("PUT", t.url(), bytes("x")), // 204, 409
            send("GET", stager.mintDownload("alice", "f").url(), null), send("GET", base + "/bad", null),
            send("POST", t.url(), bytes("x")));
        for (var r : all) {
            assertThat(r.headers().firstValue("Cache-Control")).hasValue("no-store");
            assertThat(r.headers().firstValue("Referrer-Policy")).hasValue("no-referrer");
            assertThat(r.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
            assertThat(r.headers().map().keySet()).noneMatch(k -> k.toLowerCase().startsWith("access-control"));
        }
        assertThat(all).extracting(HttpResponse::statusCode).containsExactly(204, 409, 200, 404, 405);
    }

    /** A second server on its own context, with custom limits, sharing this test's clock and key. */
    private String serveWith(long cap, long perUserBytes) throws IOException {
        Limits l = (Limits) Proxy.newProxyInstance(Limits.class.getClassLoader(), new Class<?>[] {Limits.class},
            (p, m, a) -> switch (m.getName()) {
                case "maxStagedObjectBytes" -> cap;
                case "maxStagedObjectsPerUser" -> 100;
                case "maxStagedBytesPerUser" -> perUserBytes;
                default -> throw new UnsupportedOperationException(m.getName());
            });
        String b = base.replace("/staging", "/other");
        stager = new InMemoryFileStager(KEY, l, b, Duration.ofMinutes(10), clock);
        server.createContext("/other", new InMemoryStagingEndpoint(stager, l));
        return b;
    }

    @Test
    void unlimitedCapRoundTrips() throws Exception {
        serveWith(Long.MAX_VALUE, Long.MAX_VALUE);
        var t = stager.mintUpload("alice");
        assertThat(send("PUT", t.url(), bytes("hello")).statusCode()).isEqualTo(204);
        assertThat(new String(stager.openForReading("alice", t.handle()).readAllBytes(), StandardCharsets.UTF_8))
            .isEqualTo("hello");
        stageObject("alice", "f", "hello");
        assertThat(send("GET", stager.mintDownload("alice", "f").url(), null).body()).isEqualTo("hello");
    }

    @Test
    void perUserQuotaRefusalIs403() throws Exception {
        serveWith(CAP, 3);
        var r = send("PUT", stager.mintUpload("alice").url(), bytes("hello"));
        assertThat(r.statusCode()).isEqualTo(403);
        assertThat(r.body()).isEqualTo("refused");
    }

    @Test
    void errorsNeverEchoInput() throws Exception {
        var r = send("PUT", base + "/secret-looking-token-123", bytes("x"));
        assertThat(r.body()).doesNotContain("secret-looking-token-123");
    }

    @Test
    void sixteenConcurrentPutsExactlyOneWins() throws Exception {
        String url = stager.mintUpload("alice").url();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Callable<Integer>> jobs = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                byte[] body = bytes("body-" + i);
                jobs.add(() -> send("PUT", url, body).statusCode());
            }
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> f : pool.invokeAll(jobs)) {
                codes.add(f.get());
            }
            assertThat(codes.stream().filter(c -> c == 204)).hasSize(1);
            assertThat(codes.stream().filter(c -> c == 409)).hasSize(15);
        } finally {
            pool.shutdownNow();
        }
    }
}
