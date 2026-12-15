package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SplitTest {
    private static List<String> split(String... a) {
        return Fakes.run(new Split(), List.of(a), List.of(), Map.of(), List.of()).lines();
    }

    @Test
    void whitespace() {
        assertThat(split(" a  b\tc ")).containsExactly("a", "b", "c");
    }

    @Test
    void delimiterIsLiteral() {
        assertThat(split(".", "a.b..c")).containsExactly("a", "b", "", "c");
    }

    @Test
    void emptyDelimiterRefused() {
        assertThat(Fakes.run(new Split(), List.of("", "x"), List.of(), Map.of(), List.of()).status).isEqualTo(2);
    }
}
