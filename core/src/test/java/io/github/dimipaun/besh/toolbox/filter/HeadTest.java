package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HeadTest {
    @Test
    void takesFirstN() {
        assertThat(lines(run(new Head(), text("a", "b", "c"), "-n", "2"))).containsExactly("a", "b");
    }

    @Test
    void stopsUpstreamWhenEmitReturnsFalse() {
        Harness h = run(new Head(), text("a", "b", "c", "d"), 1000, 1, "-n", "3");
        assertThat(h.out).hasSize(1);
        assertThat(h.pulled).isEqualTo(1);
    }
}
