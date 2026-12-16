package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DescribeTest {
    @Test
    void groupsByFieldSetWithTypes() {
        var r = Fakes.run(new Describe(), List.of(), List.of(), Map.of(),
                List.of(Record.of("a", 1, "b", "x"), Record.of("a", "s", "b", "y"), Record.of("c", true), Record.of("a", 2, "b", "z")));
        assertThat(r.records).containsExactly(
                Record.of("fields", Map.of("a", "number|string", "b", "string"), "count", 3),
                Record.of("fields", Map.of("c", "boolean"), "count", 1));
    }

    @Test
    void fieldOrderDoesNotSplitGroups() {
        var r = Fakes.run(new Describe(), List.of(), List.of(), Map.of(),
                List.of(Record.of("a", 1, "b", 2), Record.of("b", 3, "a", 4)));
        assertThat(r.records).hasSize(1);
        assertThat(r.records.get(0).fields()).containsEntry("count", 2);
    }
}
