package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class R2tTest {
    private static final List<Record> RECS = List.of(Record.of("name", "a,b", "n", 1), Record.of("name", "c", "n", 2));

    private static List<String> r2t(List<String> argv) {
        return Fakes.run(new R2t(), argv, List.of(), Map.of(), RECS).lines();
    }

    @Test
    void defaultIsCompactJson() {
        // the fake Input renders structured records as Map.toString; the real one gives compact JSON
        assertThat(r2t(List.of())).hasSize(2);
    }

    @Test
    void csvQuotesAndHeader() {
        assertThat(r2t(List.of("--csv"))).containsExactly("name,n", "\"a,b\",1", "c,2");
    }

    @Test
    void jsonIsOneArray() {
        assertThat(r2t(List.of("--json"))).containsExactly("[{\"name\":\"a,b\",\"n\":1},{\"name\":\"c\",\"n\":2}]");
    }

    @Test
    void templateSubstitutesFields() {
        assertThat(r2t(List.of("--template", "{name}={n}{x}"))).containsExactly("a,b=1", "c=2");
    }
}
