package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EchoTest {
    private static Fakes.Result echo(Object... args) {
        return Fakes.run(new Echo(), List.of(), List.of(args), Map.of(), List.of());
    }

    @Test
    void stringBecomesText() {
        assertThat(echo("hi").records).containsExactly(Record.text("hi"));
    }

    @Test
    void recordLiteralBecomesRecord() {
        assertThat(echo(Map.of("a", 1)).records).containsExactly(Record.of("a", 1));
    }

    @Test
    void listBecomesOneRecordPerElement() {
        assertThat(echo(List.of(Map.of("n", 1), Map.of("n", 2))).records)
                .containsExactly(Record.of("n", 1), Record.of("n", 2));
    }

    @Test
    void bareScalarIsRefused() {
        assertThat(echo(5).status).isEqualTo(2);
        assertThat(echo(List.of(1)).status).isEqualTo(2);
    }

    @Test
    void recordValueBecomesRecordAndListOfRecordsOneEach() {
        assertThat(echo(Record.of("a", 1)).records).containsExactly(Record.of("a", 1));
        assertThat(echo(List.of(Record.of("n", 1), Map.of("n", 2))).records)
                .containsExactly(Record.of("n", 1), Record.of("n", 2));
    }
}
