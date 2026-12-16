package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.http.wire.Event;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CompletionRoutingTest {
    private final Harness h = new Harness();

    @Test
    void routedToCompleteNotPrepareWithCursorAndVars() {
        h.service.completion = new Completion(List.of(new Candidate("cat", "Read a staged file")), false);
        Harness.Result r = h.post("Complete: 2\nVar: a=1\n\nca");
        assertThat(r.status()).isEqualTo(200);
        assertThat(h.service.completeCalls).isEqualTo(1);
        assertThat(h.service.prepareCalls).isZero();
        assertThat(h.service.lastCompleteUser).isEqualTo("alice");
        assertThat(h.service.lastCompleteLine).isEqualTo("ca");
        assertThat(h.service.lastCompleteCursor).isEqualTo(2);
        assertThat(h.sink.events()).containsExactly(new Event.Candidate("cat", "Read a staged file"),
                new Event.End(0, Map.of()));
        assertThat(h.service.lastRun).isNull();
    }

    @Test
    void localFileHasNoCandidates() {
        h.service.completion = new Completion(List.of(), true);
        h.post("Complete: 5\n\ncat @");
        assertThat(h.sink.events()).containsExactly(new Event.LocalFile(), new Event.End(0, Map.of()));
    }

    @Test
    void neverGets400For403Or428FromTheScript() {
        h.service.prepare = c -> new Prepared.Denied(List.of("x"));
        assertThat(h.post("Complete: 3\n\nx |").status()).isEqualTo(200);
        h.service.prepare = c -> new Prepared.Missing(List.of(new Item(Item.Kind.UPLOAD, "./a", null)));
        assertThat(h.post("Complete: 6\n\ncat @./a").status()).isEqualTo(200);
        assertThat(h.post("Complete: 12\n\nusers | grep '").status()).isEqualTo(200);
    }

    @Test
    void headerStillCheckedAndBadHandleOrConfirmAreIgnored() {
        assertThat(h.post("Complete: 99\n\nca").status()).isEqualTo(400);
        assertThat(h.post("Complete: 1\nBogus: 1\n\nca").status()).isEqualTo(400);
        assertThat(h.post("Complete: 2\nFile: ./a=https://evil.example/x\nConfirm: junk\n\nca").status()).isEqualTo(200);
    }

    @Test
    void guardsRunBeforeCompleteIsRouted() {
        assertThat(h.post(Harness.with("Origin", "https://evil.example"), "Complete: 0\n\n").status()).isEqualTo(403);
        assertThat(h.post(Map.of("Content-Type", List.of("application/x-besh")), "Complete: 0\n\n").status()).isEqualTo(401);
        assertThat(h.service.completeCalls).isZero();
    }
}
