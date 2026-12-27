package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.security.DefaultLimits;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CsrfTest {
    private static final String OK = "https://app.example";
    private final Harness h = new Harness(DefaultLimits.defaults(),
            RequestOptions.defaults().withOrigins(Set.of(OK, "null"), true));

    private Harness.Result post(Map<String, List<String>> headers) {
        return h.post(headers, "\nusers");
    }

    @Test
    void noOriginIsAccepted() {
        assertThat(post(Harness.good()).status()).isEqualTo(200);
        assertThat(post(Harness.good()).headers()).doesNotContainKey("Access-Control-Allow-Origin");
    }

    @Test
    void foreignOriginIs403WithNoCorsHeaders() {
        Harness.Result r = post(Harness.with("Origin", "https://evil.example"));
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.json().toString()).isEqualTo("{\"error\":\"origin not allowed\"}");
        assertThat(r.headers()).doesNotContainKey("Access-Control-Allow-Origin");
        assertThat(h.service.prepareCalls).isZero();
    }

    @Test
    void originIsAnExactStringMatch() {
        for (String o : List.of(OK + "/", OK.toUpperCase(), "http://app.example", OK + ":443", " " + OK, OK + " ", "", "*",
                "https://app.example.evil.example")) {
            assertThat(post(Harness.with("Origin", o)).status()).as(o).isEqualTo(403);
        }
    }

    @Test
    void nullOriginNeverMatchesEvenWhenListed() {
        assertThat(post(Harness.with("Origin", "null")).status()).isEqualTo(403);
    }

    @Test
    void allowedOriginGetsCorsHeadersOnEveryResponse() {
        Harness.Result ok = post(Harness.with("Origin", OK));
        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.headers()).containsEntry("Access-Control-Allow-Origin", OK).containsEntry("Vary", "Origin")
                .containsEntry("Access-Control-Allow-Credentials", "true");
        Map<String, List<String>> bad = Harness.with("Origin", OK);
        bad.put("Content-Type", List.of("text/plain"));
        assertThat(post(bad).headers()).containsEntry("Access-Control-Allow-Origin", OK);
    }

    @Test
    void duplicateOriginIs403AnyCase() {
        assertThat(post(Harness.with("Origin", OK, OK)).status()).isEqualTo(403);
        Map<String, List<String>> mixed = Harness.with("Origin", OK);
        mixed.put("origin", List.of(OK));
        assertThat(post(mixed).status()).isEqualTo(403);
    }

    @Test
    void headerNameCaseDoesNotSkipTheGuard() {
        Map<String, List<String>> lower = new LinkedHashMap<>(Harness.good());
        lower.put("ORIGIN", List.of("https://evil.example"));
        assertThat(post(lower).status()).isEqualTo(403);
        Map<String, List<String>> ct = new LinkedHashMap<>();
        ct.put("content-type", List.of("application/x-besh"));
        ct.put("AUTHORIZATION", List.of(Harness.TOKEN));
        assertThat(post(ct).status()).isEqualTo(200);
    }

    @Test
    void contentTypeMustBeExactlyApplicationXBesh() {
        for (String ct : List.of("text/plain", "application/x-besh; charset=utf-8", "APPLICATION/X-BESH", "application/json", "")) {
            Map<String, List<String>> hs = Harness.good();
            hs.put("Content-Type", List.of(ct));
            Harness.Result r = post(hs);
            assertThat(r.status()).as(ct).isEqualTo(400);
            assertThat(r.json().toString()).isEqualTo("{\"error\":\"Content-Type must be application/x-besh\",\"where\":\"header\"}");
        }
        Map<String, List<String>> none = Harness.good();
        none.remove("Content-Type");
        assertThat(post(none).status()).isEqualTo(400);
    }

    @Test
    void duplicateContentTypeIs400() {
        Map<String, List<String>> hs = Harness.good();
        hs.put("Content-Type", List.of("application/x-besh", "application/x-besh"));
        assertThat(post(hs).status()).isEqualTo(400);
        assertThat(post(hs).json().get("error").asText()).isEqualTo("duplicate Content-Type");
    }

    @Test
    void originAndContentTypeOutrankAuthentication() {
        Map<String, List<String>> hs = new LinkedHashMap<>();
        hs.put("Content-Type", List.of("text/plain"));
        assertThat(post(hs).status()).isEqualTo(400);
        hs.put("Origin", List.of("https://evil.example"));
        assertThat(post(hs).status()).isEqualTo(403);
    }

    @Test
    void preflightForAllowedOriginIs204() {
        Map<String, List<String>> hs = Map.of("Origin", List.of(OK), "Access-Control-Request-Method", List.of("POST"));
        Harness.Result r = h.send("OPTIONS", hs, new byte[0]);
        assertThat(r.status()).isEqualTo(204);
        assertThat(r.headers()).containsEntry("Access-Control-Allow-Origin", OK)
                .containsEntry("Access-Control-Allow-Methods", "POST")
                .containsEntry("Access-Control-Allow-Headers", "Content-Type, Besh-Request-Id, Authorization")
                .containsKey("Access-Control-Max-Age").containsEntry("Vary", "Origin")
                .containsEntry("Access-Control-Allow-Credentials", "true");
    }

    @Test
    void preflightFromAnyOtherOriginIs403WithNoCorsHeaders() {
        for (Map<String, List<String>> hs : List.of(Map.of("Origin", List.of("https://evil.example")),
                Map.of("Origin", List.of("null")), Map.<String, List<String>>of())) {
            Harness.Result r = h.send("OPTIONS", hs, new byte[0]);
            assertThat(r.status()).isEqualTo(403);
            assertThat(r.headers()).doesNotContainKey("Access-Control-Allow-Origin");
        }
    }

    @Test
    void otherMethodsAre405() {
        assertThat(h.send("GET", Harness.good(), "\nusers".getBytes(StandardCharsets.UTF_8)).status()).isEqualTo(405);
    }

    @Test
    void exposeHeadersIsAbsentWithoutAnOriginAndOnA403() {
        assertThat(post(Harness.good()).headers()).doesNotContainKey("Access-Control-Expose-Headers");
        Map<String, List<String>> noAuth = Map.of("Content-Type", List.of("application/x-besh"));
        assertThat(post(noAuth).headers()).doesNotContainKey("Access-Control-Expose-Headers");
        Harness.Result foreign = post(Harness.with("Origin", "https://evil.example"));
        assertThat(foreign.status()).isEqualTo(403);
        assertThat(foreign.headers()).doesNotContainKey("Access-Control-Expose-Headers");
    }

    @Test
    void exposeHeadersIsPresentForAnAllowedOrigin() {
        assertThat(post(Harness.with("Origin", OK)).headers())
                .containsEntry("Access-Control-Expose-Headers", "Retry-After, WWW-Authenticate");
    }
}
