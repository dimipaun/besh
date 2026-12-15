package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GroupTest {
    @Test
    void countsAndSums() {
        var in = List.of(r("k", "a", "n", 2), r("k", "b", "n", 5), r("k", "a", "n", 3));
        Harness h = run(new Group(), in, "k", "--sum", "n");
        assertThat(h.out).containsExactly(r("k", "a", "count", 2L, "sum", 5.0), r("k", "b", "count", 1L, "sum", 5.0));
    }

    @Test
    void failsPastBufferCap() {
        Harness h = run(new Group(), List.of(r("k", 1), r("k", 2), r("k", 3)), 2, Integer.MAX_VALUE, "k");
        assertThat(h.status).isEqualTo(1);
    }

    @Test
    void integerAndLongKeysShareAGroup() {
        Harness h = run(new Group(), List.of(r("k", 1), r("k", 1L)), "k");
        assertThat(values(h, "count")).containsExactly(2L);
    }

    @Test
    void missingKeyIsItsOwnGroup() {
        Harness h = run(new Group(), List.of(r("k", "\0missing"), r("z", 1), r("z", 2)), "k");
        assertThat(values(h, "count")).containsExactly(1L, 2L);
    }

    @Test
    void nonNumericSumValueIsIgnored() {
        Harness h = run(new Group(), List.of(r("k", "a", "n", "x"), r("k", "a", "n", 4)), "k", "--sum", "n");
        assertThat(h.out).containsExactly(r("k", "a", "count", 2L, "sum", 4.0));
    }

    @Test
    void exactlyAtCapPasses() {
        Harness h = run(new Group(), List.of(r("k", 1), r("k", 2)), 2, Integer.MAX_VALUE, "k");
        assertThat(h.status).isZero();
        assertThat(h.out).hasSize(2);
    }

    @Test
    void stopsWhenCancelled() {
        Harness h = run(new Group(), List.of(r("k", 1), r("k", 2)), 1000, Integer.MAX_VALUE, 1, "k");
        assertThat(h.status).isEqualTo(124);
    }
}
