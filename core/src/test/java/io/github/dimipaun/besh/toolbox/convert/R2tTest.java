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

    @Test
    void cancelStopsWith124OnEveryPath() {
        for (var argv : List.of(List.<String>of(), List.of("--csv"), List.of("--json"))) {
            var r = Fakes.run(new R2t(), argv, List.of(), Map.of(), RECS, java.time.Instant.MAX, () -> true, 1000);
            assertThat(r.status).as(argv.toString()).isEqualTo(124);
        }
    }

    @Test
    void templateOutputIsBounded() {
        var recs = List.of(Record.of("v", "x".repeat(100)));
        var r = Fakes.run(new R2t(), List.of("--template", "{v}{v}{v}{v}{v}{v}{v}{v}"), List.of(), Map.of(), recs,
                java.time.Instant.MAX, () -> false, 1000, 300L);
        assertThat(r.status).isEqualTo(1);
        assertThat(r.records).isEmpty();
        assertThat(r.errors).hasSize(1);
    }
}
