package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class T2rTest {
    private static Fakes.Result t2r(List<String> argv, String... lines) {
        return Fakes.run(new T2r(), argv, List.of(), Map.of(), Fakes.text(lines));
    }

    @Test
    void csvHeaderNamesFields() {
        var r = t2r(List.of("--csv", "--header"), "name,age", "alice,31", "\"bob, jr\",40");
        assertThat(r.records).containsExactly(Record.of("name", "alice", "age", "31"),
                Record.of("name", "bob, jr", "age", "40"));
    }

    @Test
    void defaultSplitsOnWhitespace() {
        assertThat(t2r(List.of(), "a  b\tc").records).containsExactly(Record.of("f1", "a", "f2", "b", "f3", "c"));
    }

    @Test
    void delimiterAndFieldNames() {
        assertThat(t2r(List.of("-d", ":", "--fields", "user,uid"), "root:0:x").records)
                .containsExactly(Record.of("user", "root", "uid", "0", "f3", "x"));
    }

    @Test
    void jsonLinesBecomeRecords() {
        assertThat(t2r(List.of("--json"), "{\"a\":1}", "[{\"b\":2},{\"c\":3}]").records)
                .containsExactly(Record.of("a", 1), Record.of("b", 2), Record.of("c", 3));
    }

    @Test
    void patternUsesNamedGroups() {
        assertThat(t2r(List.of("--pattern", "(?<k>\\w+)=(?<v>\\d+)"), "x=1", "bad").records)
                .containsExactly(Record.of("k", "x", "v", "1"));
    }

    @Test
    void patternNoMatchFailsStatus() {
        var r = t2r(List.of("--pattern", "(\\d+)"), "zz");
        assertThat(r.status).isEqualTo(1);
        assertThat(r.errors).hasSize(1);
    }

    @Test
    void expiredDeadlineStopsRegex() {
        var r = Fakes.run(new T2r(), List.of("--pattern", "(a+)+b"), List.of(), Map.of(),
                Fakes.text("a".repeat(900)), Instant.now().minusSeconds(1));
        assertThat(r.status).isEqualTo(1);
        assertThat(r.errors.get(0)).contains("deadline");
    }

    @Test
    void conflictingFormatsRefused() {
        assertThat(t2r(List.of("--csv", "--json"), "x").status).isEqualTo(2);
    }
}
