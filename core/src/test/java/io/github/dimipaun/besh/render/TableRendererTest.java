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

    @Test
    void newlineInCellKeepsOneRow() {
        assertThat(r.render(List.of(Record.of("a", "x\ny\r\tz")))).isEqualTo("a\nx\\ny\\r\\tz\n");
    }

    @Test
    void escapesAnsiAndOscInCells() {
        String out = r.render(List.of(Record.of("a", "\u001b[31mred\u001b]0;t\u0007")));
        assertThat(out).doesNotContain("\u001b").doesNotContain("\u0007").contains("\\u001b[31mred\\u001b]0;t\\u0007");
    }

    @Test
    void escapesC1AndDelInCells() {
        assertThat(r.render(List.of(Record.of("a", "\u009b1m\u007f")))).isEqualTo("a\n\\u009b1m\\u007f\n");
    }

    @Test
    void textLinesEscapeControlsButKeepTab() {
        String out = r.render(List.of(Record.text("a\tb\u001b[2J\u009b\r")));
        assertThat(out).isEqualTo("a\tb\\u001b[2J\\u009b\\r\n");
    }

    @Test
    void widthCountsCodePoints() {
        String out = r.render(List.of(Record.of("a", "\uD83D\uDE00", "b", 1), Record.of("a", "é", "b", 2)));
        assertThat(out).isEqualTo("a  b\n\uD83D\uDE00  1\né  2\n");
    }

    @Test
    void arraysRenderAsJson() {
        assertThat(r.render(List.of(Record.of("a", new int[] {1, 2})))).isEqualTo("a\n[1,2]\n");
    }

    @Test
    void emptyFieldsRecordRendersNothing() {
        assertThat(r.render(List.of(Record.of()))).isEmpty();
    }

    @Test
    void textRecordBetweenTablesSplitsThem() {
        String out = r.render(List.of(Record.of("a", 1), Record.text("--"), Record.of("bb", 2)));
        assertThat(out).isEqualTo("a\n1\n--\nbb\n2\n");
    }

    @Test
    void onlyPaddingIsStrippedFromRowEnds() {
        String out = r.render(List.of(Record.of("a", 1, "b", "x\u3000"), Record.of("a", 2, "b", "y\u2028")));
        assertThat(out).isEqualTo("a  b\n1  x\u3000\n2  y\u2028\n");
    }
}
