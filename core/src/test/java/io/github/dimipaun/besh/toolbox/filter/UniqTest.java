package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class UniqTest {
    @Test
    void byFieldAndText() {
        assertThat(values(run(new Uniq(), List.of(r("a", 1, "b", 1), r("a", 1, "b", 2), r("a", 2, "b", 3)), "a"), "b"))
                .containsExactly(1, 3);
        assertThat(lines(run(new Uniq(), text("x", "y", "x")))).containsExactly("x", "y");
    }

    @Test
    void failsPastBufferCap() {
        Harness h = run(new Uniq(), List.of(r("a", 1), r("a", 2), r("a", 3)), 2, Integer.MAX_VALUE, "a");
        assertThat(h.status).isEqualTo(1);
        assertThat(h.errors).hasSize(1);
    }

    @Test
    void dedupesGloballyNotJustAdjacent() {
        assertThat(lines(run(new Uniq(), text("a", "b", "a", "b")))).containsExactly("a", "b");
    }

    @Test
    void wholeRecords() {
        var in = List.of(r("a", 1, "b", 2), r("a", 1, "b", 2), r("a", 1, "b", 3));
        assertThat(run(new Uniq(), in).out).containsExactly(r("a", 1, "b", 2), r("a", 1, "b", 3));
    }

    @Test
    void integerAndLongKeysAreTheSame() {
        assertThat(run(new Uniq(), List.of(r("a", 1), r("a", 1L)), "a").out).hasSize(1);
    }

    @Test
    void missingKeyDoesNotCollideWithTheOldStringSentinel() {
        var in = List.of(r("x", 1), r("a", "\0missing"), r("a", null));
        assertThat(run(new Uniq(), in, "a").out).hasSize(2);
    }

    @Test
    void exactlyAtCapPasses() {
        Harness h = run(new Uniq(), List.of(r("a", 1), r("a", 2), r("a", 1)), 2, Integer.MAX_VALUE, "a");
        assertThat(h.status).isZero();
        assertThat(h.out).hasSize(2);
    }

    @Test
    void stopsWhenCancelled() {
        Harness h = run(new Uniq(), text("a", "b", "c"), 1000, Integer.MAX_VALUE, 1);
        assertThat(h.status).isEqualTo(124);
    }
}
