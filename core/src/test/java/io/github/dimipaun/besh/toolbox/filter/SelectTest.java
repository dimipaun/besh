package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SelectTest {
    @Test
    void picksAndRenames() {
        Harness h = run(new Select(), List.of(r("a", 1, "b", 2, "c", 3)), "b", "z=a", "missing");
        assertThat(h.out).containsExactly(r("b", 2, "z", 1));
    }
}
