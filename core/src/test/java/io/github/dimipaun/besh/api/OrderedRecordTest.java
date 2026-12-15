package io.github.dimipaun.besh.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OrderedRecordTest {
    @Test
    void keepsInsertionOrder() {
        Record r = Record.of("z", 1, "a", 2, "m", 3);
        assertThat(List.copyOf(r.fields().keySet())).containsExactly("z", "a", "m");
    }

    @Test
    void isImmutableAndCopiesItsSource() {
        Map<String, Object> src = new LinkedHashMap<>(Map.of("k", 1));
        Record r = new OrderedRecord(src, false);
        src.put("late", 2);
        assertThat(r.fields()).containsOnlyKeys("k");
        assertThatThrownBy(() -> r.fields().put("x", 1)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void equalityCoversOrderValuesAndTextFlag() {
        assertThat(Record.of("a", 1, "b", 2)).isEqualTo(Record.of("a", 1, "b", 2))
                .hasSameHashCodeAs(Record.of("a", 1, "b", 2));
        assertThat(Record.of("a", 1, "b", 2)).isNotEqualTo(Record.of("b", 2, "a", 1));
        assertThat(Record.text("x")).isNotEqualTo(Record.of("line", "x"));
    }

    @Test
    void textRecordHasLineAndFlag() {
        Record t = Record.text("hello");
        assertThat(t.isText()).isTrue();
        assertThat(t.line()).isEqualTo("hello");
        assertThat(t.fields()).containsEntry("line", "hello");
        assertThat(Record.of("a", 1).isText()).isFalse();
    }

    @Test
    void ofRejectsOddOrNonStringKeys() {
        assertThatThrownBy(() -> Record.of("a")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Record.of(1, 2)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void textRejectsNull() {
        assertThatThrownBy(() -> Record.text(null)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("line");
    }

    @Test
    void ofRejectsDuplicateKeys() {
        assertThatThrownBy(() -> Record.of("a", 1, "a", 2)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duplicate").hasMessageContaining("a");
    }

    @Test
    void textFlagNeedsLineField() {
        assertThatThrownBy(() -> new OrderedRecord(Map.of("x", 1), true)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line");
    }
}
