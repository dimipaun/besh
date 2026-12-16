package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ConfirmTokenTest {
    private final Harness.TestClock clock = new Harness.TestClock();
    private final ConfirmToken t = new ConfirmToken(Harness.KEY, clock);
    private final Map<String, Object> vars = Map.of("n", 1, "l", List.of(1, "a"));
    private final Map<String, String> files = Map.of("./a", "h1");
    private final Set<String> flags = Set.of("errexit");

    private String mint() {
        return t.mint("alice", "purge", vars, files, flags);
    }

    @Test
    void identicalRequestVerifiesAndReplayInsideTheWindowToo() {
        String tok = mint();
        assertThat(t.verify(tok, "alice", "purge", vars, files, flags)).isTrue();
        clock.millis.addAndGet(59_000);
        assertThat(t.verify(tok, "alice", "purge", vars, files, flags)).isTrue();
    }

    @Test
    void expiresAfterSixtySeconds() {
        String tok = mint();
        clock.millis.addAndGet(60_000);
        assertThat(t.verify(tok, "alice", "purge", vars, files, flags)).isFalse();
    }

    @Test
    void anyChangedInputInvalidatesIt() {
        String tok = mint();
        assertThat(t.verify(tok, "bob", "purge", vars, files, flags)).isFalse();
        assertThat(t.verify(tok, "alice", "purge ", vars, files, flags)).isFalse();
        assertThat(t.verify(tok, "alice", "purge", Map.of("n", 2, "l", List.of(1, "a")), files, flags)).isFalse();
        assertThat(t.verify(tok, "alice", "purge", Map.of("n", 1), files, flags)).isFalse();
        assertThat(t.verify(tok, "alice", "purge", vars, Map.of("./a", "h2"), flags)).isFalse();
        assertThat(t.verify(tok, "alice", "purge", vars, Map.of(), flags)).isFalse();
        assertThat(t.verify(tok, "alice", "purge", vars, files, Set.of("nounset"))).isFalse();
    }

    @Test
    void identicalMeansSameParsedValues() {
        String tok = t.mint("alice", "s", Map.of("x", new BigDecimal("1.0"), "r", Map.of("a", 1, "b", 2)), files, flags);
        assertThat(t.verify(tok, "alice", "s", Map.of("r", Map.of("b", 2, "a", 1), "x", 1), files, flags)).isTrue();
        assertThat(t.verify(t.mint("alice", "s", Map.of("x", 9007199254740993L), files, flags), "alice", "s",
                Map.of("x", 9007199254740992L), files, flags)).isFalse();
    }

    @Test
    void fieldsAreLengthPrefixedSoTheyCannotShift() {
        String tok = t.mint("ab", "c", Map.of(), Map.of(), Set.of());
        assertThat(t.verify(tok, "a", "bc", Map.of(), Map.of(), Set.of())).isFalse();
    }

    @Test
    void garbageTamperedAndForeignKeyTokensAreRejected() {
        String tok = mint();
        for (String bad : new String[] {null, "", "x", "!!!", tok.substring(1), tok + "A", "A".repeat(500),
                (tok.charAt(0) == 'A' ? "B" : "A") + tok.substring(1)}) {
            assertThat(t.verify(bad, "alice", "purge", vars, files, flags)).as(String.valueOf(bad)).isFalse();
        }
        ConfirmToken other = new ConfirmToken("another-key-not-secret-0123456789ab".getBytes(), clock);
        assertThat(other.verify(tok, "alice", "purge", vars, files, flags)).isFalse();
    }

    @Test
    void handlerFlowConfirmedOnlyWithAValidToken() {
        Harness h = new Harness();
        h.service.prepare = c -> c.confirmed() ? new Prepared.Ready()
                : new Prepared.Missing(List.of(new Item(Item.Kind.CONFIRM, "purge", "Delete?")));
        Harness.Result first = h.post("Var: n=1\n\npurge");
        assertThat(first.status()).isEqualTo(428);
        String token = first.json().get("missing").get(0).get("token").asText();
        assertThat(h.service.lastPrepare.confirmed()).isFalse();

        assertThat(h.post("Confirm: " + token + "\nVar: n=1.0\n\npurge").status()).isEqualTo(200);
        assertThat(h.service.lastRun.confirmed()).isTrue();
        assertThat(h.post("Var: n=1\nConfirm: " + token + "\n\npurge").status()).isEqualTo(200); // replay and header order

        // changed script or var: the token is ignored, a fresh 428 follows
        Harness.Result changed = h.post("Confirm: " + token + "\nVar: n=2\n\npurge");
        assertThat(changed.status()).isEqualTo(428);
        assertThat(changed.json().get("missing").get(0).get("token").asText()).isNotEqualTo(token);
        // a token is not usable by another user
        assertThat(h.post(Harness.with("Authorization", "Bearer bob-token-not-secret"), "Confirm: " + token + "\nVar: n=1\n\npurge")
                .status()).isEqualTo(428);
        // expired
        h.clock.millis.addAndGet(61_000);
        assertThat(h.post("Confirm: " + token + "\nVar: n=1\n\npurge").status()).isEqualTo(428);
        // never asked for: ignored, as if absent
        h.service.prepare = c -> new Prepared.Ready();
        h.post("Confirm: " + token + "\n\nusers");
        assertThat(h.service.lastRun.confirmed()).isFalse();
    }
}
