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
}
