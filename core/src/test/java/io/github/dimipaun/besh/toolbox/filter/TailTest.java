package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TailTest {
    @Test
    void keepsLastN() {
        assertThat(lines(run(new Tail(), text("a", "b", "c"), "-n", "2"))).containsExactly("b", "c");
    }

    @Test
    void failsPastBufferCap() {
        Harness h = run(new Tail(), text("a"), 2, Integer.MAX_VALUE, "-n", "3");
        assertThat(h.status).isEqualTo(1);
        assertThat(h.errors).hasSize(1);
    }
}
