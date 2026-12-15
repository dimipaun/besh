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
}
