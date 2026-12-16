package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.FileStager;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HardeningTest {
    private static void standardHeaders(Harness.Result r) {
        assertThat(r.headers()).containsEntry("Cache-Control", "no-store").containsEntry("Referrer-Policy", "no-referrer");
    }

    @Test
    void nonFiniteVarNumbersAreACleanBadRequestEvenWithAConfirmHeader() {
        Harness h = new Harness();
        String confirm = "Confirm: " + "A".repeat(43) + "\n"; // the length of a real token
        for (String v : List.of("1e999", "-1e999", "[1e999]", "{\"a\":1e999}", "[1,[-1e999]]")) {
            for (String c : List.of("", confirm)) {
                Harness.Result r = h.post(c + "Var: n=" + v + "\n\nusers");
                assertThat(r.status()).as(v).isEqualTo(400);
                assertThat(r.json().toString()).isEqualTo(
                        "{\"error\":\"invalid Var value: n\",\"where\":\"header\",\"line\":" + (c.isEmpty() ? 1 : 2)
                                + ",\"column\":1}");
                standardHeaders(r);
            }
        }
        assertThat(h.post("Var: n=1e300\n\nusers").status()).isEqualTo(200);
    }

    @Test
    void confirmTokenCanonicalFormIsLosslessForLoneSurrogates() {
        ConfirmToken t = new ConfirmToken(Harness.KEY, new Harness.TestClock());
        List<String> variants = List.of("\ud800", "\udbff", "?", "\udc00");
        for (String a : variants) {
            String tok = t.mint("alice", "s", Map.of("n", a), Map.of(), Set.of());
            for (String b : variants) {
                assertThat(t.verify(tok, "alice", "s", Map.of("n", b), Map.of(), Set.of())).as(a + "/" + b).isEqualTo(a.equals(b));
            }
            tok = t.mint("alice", "s", Map.of(), Map.of(a, "h"), Set.of());
            for (String b : variants) {
                assertThat(t.verify(tok, "alice", "s", Map.of(), Map.of(b, "h"), Set.of())).as("file " + a + "/" + b)
                        .isEqualTo(a.equals(b));
            }
        }
    }

    @Test
    void everyFailurePathReleasesTheConcurrencySlot() {
        Harness h = new Harness(DefaultLimits.builder().maxConcurrentRequestsPerUser(1).maxBodyBytes(64).build(),
                RequestOptions.defaults());
        List<java.util.function.Supplier<Harness.Result>> failing = List.of(
                () -> h.post("Bogus: 1\n\nusers"), // 400
                () -> {
                    h.service.prepare = c -> new Prepared.Denied(List.of("x"));
                    return h.post("\nusers"); // 403
                },
                () -> h.post("\n" + "x".repeat(100)), // 413
                () -> {
                    h.service.prepare = c -> {
                        throw new IllegalStateException("boom");
                    };
                    return h.post("\nusers"); // 500 from a thrown service
                });
        int[] expected = {400, 403, 413, 500};
        for (int round = 0; round < 5; round++) {
            for (int i = 0; i < failing.size(); i++) {
                assertThat(failing.get(i).get().status()).isEqualTo(expected[i]);
                h.service.prepare = c -> new Prepared.Ready();
                assertThat(h.post("\nusers").status()).as("slot free after " + expected[i]).isEqualTo(200);
            }
        }
    }

    @Test
    void unlimitedBodyLimitDoesNotOverflow() {
        Harness h = new Harness(DefaultLimits.builder().maxBodyBytes(Long.MAX_VALUE).build(), RequestOptions.defaults());
        assertThat(h.post("\nusers").status()).isEqualTo(200);
    }

    private static FileStager throwing(FileStager real) {
        return (FileStager) Proxy.newProxyInstance(FileStager.class.getClassLoader(), new Class<?>[] {FileStager.class},
                (p, m, a) -> {
                    if (m.getName().equals("mintUpload")) {
                        throw new IllegalStateException("stager down");
                    }
                    try {
                        return m.invoke(real, a);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    @Test
    void aThrowingStagerIsAJsonInternalError() {
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), HardeningTest::throwing, null, m -> { });
        h.service.prepare = c -> new Prepared.Missing(List.of(new Item(Item.Kind.UPLOAD, "./a", null)));
        Harness.Result r = h.post("\nusers");
        assertThat(r.status()).isEqualTo(500);
        assertThat(r.body()).isEqualTo("{\"error\":\"internal error\"}");
        standardHeaders(r);
    }

    @Test
    void aThrowingSinkFactoryIsAJsonInternalErrorAndReleasesTheSlot() {
        boolean[] fail = {true};
        Harness h = new Harness(DefaultLimits.builder().maxConcurrentRequestsPerUser(1).build(), RequestOptions.defaults(),
                s -> s, (out, text) -> {
                    if (fail[0]) {
                        throw new IllegalStateException("sink down");
                    }
                    return new io.github.dimipaun.besh.http.stub.RecordingEventSink();
                }, m -> { });
        Harness.Result r = h.post("\nusers");
        assertThat(r.status()).isEqualTo(500);
        assertThat(r.body()).isEqualTo("{\"error\":\"internal error\"}");
        standardHeaders(r);
        fail[0] = false;
        assertThat(h.post("\nusers").status()).isEqualTo(200);
    }

    @Test
    void aSwallowedRunExceptionIsLoggedByClassNameOnly() {
        List<String> log = new ArrayList<>();
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s, null, log::add);
        h.service.runFailure = new IllegalStateException("secret-input-echo");
        assertThat(h.post("\nusers").status()).isEqualTo(200);
        assertThat(log).hasSize(1);
        assertThat(log.getFirst()).contains("java.lang.IllegalStateException").doesNotContain("secret-input-echo");
    }

    @Test
    void confirmKeyAccessorDoesNotExposeTheInternalArray() {
        RequestOptions o = RequestOptions.defaults();
        byte[] a = o.confirmKey();
        byte[] copy = a.clone();
        a[0] ^= 1;
        assertThat(o.confirmKey()).isEqualTo(copy);
    }

    @Test
    void aWildcardOriginEntryIsRefused() {
        assertThatThrownBy(() -> RequestOptions.defaults().withOrigins(Set.of("*"), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void corsExposesTheHeadersABrowserClientNeeds() {
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults().withOrigins(Set.of("https://app"), false));
        Harness.Result r = h.post(Harness.with("Origin", "https://app"), "\nusers");
        assertThat(r.headers()).containsEntry("Access-Control-Expose-Headers", "Retry-After, WWW-Authenticate");
    }
}
