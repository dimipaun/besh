package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GetTest {
    @Test
    void reachesNestedValueAndSkipsMissing() {
        var in = List.of(r("u", Map.of("name", "ann")), r("v", 1));
        assertThat(run(new Get(), in, "u.name").out).containsExactly(r("name", "ann"));
    }
}
