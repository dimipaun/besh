package io.github.dimipaun.besh.render;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import io.github.dimipaun.besh.api.Record;
import org.junit.jupiter.api.Test;

class TableRendererTest {
    private final TableRenderer r = new TableRenderer();

    @Test
    void alignsColumnsToWidestValue() {
        String out = r.render(List.of(Record.of("name", "a", "size", 10), Record.of("name", "longer", "size", 2)));
        assertThat(out).isEqualTo("name    size\na       10\nlonger  2\n");
    }

    @Test
    void printsTextRecordsPlainly() {
        assertThat(r.render(List.of(Record.text("hello"), Record.text("world")))).isEqualTo("hello\nworld\n");
    }

    @Test
    void showsNestedValuesAsCompactJson() {
        String out = r.render(List.of(Record.of("k", Map.of("a", List.of(1, 2)), "n", null)));
        assertThat(out).isEqualTo("k            n\n{\"a\":[1,2]}  null\n");
    }

    @Test
    void missingFieldsAreBlankAndColumnsAreTheUnion() {
        String out = r.render(List.of(Record.of("a", 1), Record.of("b", 2)));
        assertThat(out).isEqualTo("a  b\n1\n   2\n");
    }

    @Test
    void emptyInputRendersNothing() {
        assertThat(r.render(List.of())).isEmpty();
    }
}
