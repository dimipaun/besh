package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

/** A request that arrives twice with the same {@code Besh-Request-Id} runs once (F120). */
class RequestIdTest {
    private int runs;

    private Harness harness() {
        return counting(new Harness());
    }

    private Harness counting(Harness h) {
        h.service.onRun = () -> runs++;
        return h;
    }

    private static Map<String, List<String>> id(String... values) {
        return Harness.with("Besh-Request-Id", values);
    }

    @Test
    void aRepeatIsA409AndDoesNotRun() {
        Harness h = harness();
        assertThat(h.post(id("a"), "\nusers").status()).isEqualTo(200);
        Harness.Result again = h.post(id("a"), "\nusers");
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.json().get("error").asText()).isEqualTo("this request was already received");
        assertThat(h.post(id("a"), "\nother").status()).as("the id decides, not the script").isEqualTo(409);
        assertThat(runs).isEqualTo(1);
        assertThat(h.post(id("b"), "\nusers").status()).isEqualTo(200);
    }

    @Test
    void withoutAnIdARequestMayRepeat() {
        Harness h = harness();
        h.post("\nusers");
        assertThat(h.post("\nusers").status()).isEqualTo(200);
        assertThat(runs).isEqualTo(2);
    }

    @Test
    void anotherUserMayUseTheSameId() {
        Harness h = harness();
        h.post(id("a"), "\nusers");
        Map<String, List<String>> bob = id("a");
        bob.put("Authorization", List.of("Bearer bob-token-not-secret"));
        assertThat(h.post(bob, "\nusers").status()).isEqualTo(200);
    }

    @Test
    void aRepeatDuringTheRunIsA409EvenWhenNoFurtherRequestIsAllowed() {
        Harness h = new Harness(DefaultLimits.builder().maxConcurrentRequestsPerUser(1).build(), RequestOptions.defaults());
        List<Integer> during = new ArrayList<>();
        h.service.onRun = () -> {
            during.add(h.post(id("a"), "\nusers").status());
            during.add(h.post(id("b"), "\nusers").status());
        };
        assertThat(h.post(id("a"), "\nusers").status()).isEqualTo(200);
        // A 429 says that nothing ran, which would be wrong for the first.
        assertThat(during).containsExactly(409, 429);
        h.service.onRun = () -> { };
        assertThat(h.post(id("b"), "\nusers").status()).as("the refused one never ran").isEqualTo(200);
        assertThat(h.post(id("a"), "\nusers").status()).as("the refused repeat did not free the id").isEqualTo(409);
    }

    @Test
    void anIdIsFreeAgainWhenNothingRan() {
        Harness h = harness();
        for (Prepared refused : List.of(new Prepared.Invalid("bad", 1, 1), new Prepared.Denied(List.of("x")), new Prepared.Missing(List.of()))) {
            h.service.prepare = c -> refused;
            assertThat(h.post(id("a"), "\nusers").status()).isIn(400, 403, 428);
        }
        assertThat(h.post(id("a"), "junk").status()).isEqualTo(400);
        assertThat(h.post(id("a"), "Complete: 0\n\nusers").status()).isEqualTo(200);
        h.service.prepare = c -> new Prepared.Ready();
        assertThat(h.post(id("a"), "\nusers").status()).isEqualTo(200);
        assertThat(runs).isEqualTo(1);
    }

    @Test
    void aFailedRunKeepsItsId() {
        Harness h = harness();
        h.service.runFailure = new IllegalStateException();
        h.post(id("a"), "\nusers");
        assertThat(h.post(id("a"), "\nusers").status()).isEqualTo(409);
        h.service.sneakyRun = new AssertionError("escapes");
        assertThatThrownBy(() -> h.post(id("b"), "\nusers")).isInstanceOf(AssertionError.class);
        h.service.sneakyRun = null;
        assertThat(h.post(id("b"), "\nusers").status()).isEqualTo(409);
    }

    @Test
    void manyAtTheSameMomentAreCountedRight() throws Exception {
        RequestIds ids = new RequestIds(new Harness.TestClock(), RequestIds.MAX);
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int round = 0; round < 2000; round++) {
                String id = "r" + round;
                CyclicBarrier together = new CyclicBarrier(4);
                Callable<Boolean> claim = () -> {
                    together.await();
                    try (RequestIds.Claim own = ids.claim("alice", id + "-" + Thread.currentThread().threadId())) {
                        own.ran();
                    }
                    RequestIds.Claim c = ids.claim("alice", id);
                    if (c != null) {
                        c.ran();
                    }
                    return c != null && ids.claim("alice", id + "-" + Thread.currentThread().threadId()) == null;
                };
                int won = 0;
                for (var f : pool.invokeAll(Collections.nCopies(4, claim))) {
                    won += f.get() ? 1 : 0;
                }
                assertThat(won).isEqualTo(1);
            }
        }
    }

    @Test
    void aDetachedScriptIsHandedOverOnceEvenWhenTheHostFails() {
        int[] calls = {0};
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s, null, (user, script, vars, flags) -> {
            calls[0]++;
            throw new IllegalStateException("after the job was queued");
        }, m -> { });
        assertThat(h.post(id("a"), "Detach: true\n\nusers").status()).isEqualTo(500);
        assertThat(h.post(id("a"), "Detach: true\n\nusers").status()).isEqualTo(409);
        assertThat(calls[0]).isEqualTo(1);
    }

    @Test
    void aMalformedOrDoubleIdIs400AndA401ComesFirst() {
        Harness h = harness();
        for (Map<String, List<String>> bad : List.of(id(""), id("a b"), id("é"), id("a".repeat(65)), id("a", "a"))) {
            Harness.Result r = h.post(bad, "\nusers");
            assertThat(r.status()).isEqualTo(400);
            assertThat(r.json().get("where").asText()).isEqualTo("header");
            bad.remove("Authorization");
            assertThat(h.post(bad, "\nusers").status()).isEqualTo(401);
        }
        assertThat(h.post(id("a".repeat(64)), "\nusers").status()).isEqualTo(200);
        assertThat(runs).isEqualTo(1);
    }

    @Test
    void anIdIsForgottenTenMinutesAfterTheRun() {
        Harness h = harness();
        h.post(id("a"), "\nusers");
        h.clock.millis.addAndGet(Duration.ofMinutes(10).toMillis() - 1);
        assertThat(h.post(id("a"), "\nusers").status()).isEqualTo(409);
        h.clock.millis.addAndGet(1);
        assertThat(h.post(id("a"), "\nusers").status()).isEqualTo(200);
    }

    @Test
    void theOldestIdsAreDroppedWhenThereAreTooMany() {
        RequestIds ids = new RequestIds(new Harness.TestClock(), 2);
        for (String id : List.of("a", "b", "c")) {
            try (RequestIds.Claim c = ids.claim("alice", id)) {
                c.ran();
            }
        }
        assertThat(ids.claim("alice", "b")).isNull();
        assertThat(ids.claim("alice", "c")).isNull();
        assertThat(ids.claim("alice", "a")).isNotNull();
    }
}
