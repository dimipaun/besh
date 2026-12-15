package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SortTest {
    @Test
    void sortsRecordsByField() {
        Harness h = run(new Sort(), List.of(r("n", 10), r("n", 2), r("n", 33)), "n");
        assertThat(values(h, "n")).containsExactly(2, 10, 33);
    }

    @Test
    void reverseAndText() {
        assertThat(lines(run(new Sort(), text("b", "c", "a"), "--reverse"))).containsExactly("c", "b", "a");
    }

    @Test
    void failsPastBufferCap() {
        Harness h = run(new Sort(), List.of(r("n", 1), r("n", 2), r("n", 3)), 2, Integer.MAX_VALUE, "n");
        assertThat(h.status).isEqualTo(1);
        assertThat(h.errors).singleElement().asString().contains("sort").contains("2");
        assertThat(h.out).isEmpty();
    }

    @Test
    void isStableForEqualKeys() {
        Harness h = run(new Sort(), List.of(r("k", 1, "i", "a"), r("k", 0, "i", "b"), r("k", 1, "i", "c")), "k");
        assertThat(values(h, "i")).containsExactly("b", "a", "c");
    }

    @Test
    void mixedColumnIsTotalNullsAndMissingFirstThenNumbersThenText() {
        var in = List.of(r("v", "b"), r("v", 10), r("x", 1), r("v", 9), r("v", "10"), r("v", "a"), r("v", 2L));
        Harness h = run(new Sort(), in, "v");
        assertThat(values(h, "v")).containsExactly(null, 2L, 9, 10, "10", "a", "b");
    }

    @Test
    void exactlyAtCapPasses() {
        Harness h = run(new Sort(), List.of(r("n", 2), r("n", 1)), 2, Integer.MAX_VALUE, "n");
        assertThat(h.status).isZero();
        assertThat(values(h, "n")).containsExactly(1, 2);
    }

    @Test
    void stopsWhenCancelled() {
        Harness h = run(new Sort(), List.of(r("n", 2), r("n", 1), r("n", 0)), 1000, Integer.MAX_VALUE, 2, "n");
        assertThat(h.status).isEqualTo(124);
        assertThat(h.out).isEmpty();
    }
}
