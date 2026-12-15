package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CountTest {
    @Test
    void countsRecordsFieldAndText() {
        assertThat(values(run(new Count(), text("a", "b")), "count")).containsExactly(2L);
        assertThat(values(run(new Count(), List.of(r("x", 1), r("y", 2)), "x"), "count")).containsExactly(1L);
    }

    @Test
    void fieldOnTextCountsZero() {
        assertThat(values(run(new Count(), text("a", "b"), "x"), "count")).containsExactly(0L);
    }
}
