package io.github.dimipaun.besh.toolbox.logic;

import static io.github.dimipaun.besh.toolbox.logic.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GrepTest {
    private final Record alice = Record.of("name", "alice", "role", "admin");
    private final Record bob = Record.of("name", "bob", "role", "user");

    @Test
    void noMatchExitsOne() {
        Out out = new Out();
        int status = parse(new Grep(), "zzz").run(input(alice, bob), out, ctx(Map.of()));
        assertThat(status).isEqualTo(1);
        assertThat(out.records).isEmpty();
    }

    @Test
    void matchesCompactJsonAndEmitsTheRecord() {
        Out out = new Out();
        int status = parse(new Grep(), "\"name\":\"bob\"").run(input(alice, bob), out, ctx(Map.of()));
        assertThat(status).isZero();
        assertThat(out.records).containsExactly(bob);
    }

    @Test
    void quietSuppressesOutput() {
        Out out = new Out();
        int status = parse(new Grep(), "-q", "alice").run(input(alice, bob), out, ctx(Map.of()));
        assertThat(status).isZero();
        assertThat(out.records).isEmpty();
    }

    @Test
    void whereEvaluatesThroughTheEngineWithVariables() {
        Out out = new Out();
        int status = parse(new Grep(), "--where", "role == $r").run(input(alice, bob), out, ctx(Map.of("r", "user")));
        assertThat(status).isZero();
        assertThat(out.records).containsExactly(bob);
    }

    @Test
    void whereAliasBehavesTheSame() {
        Out out = new Out();
        int status = parse(new Where(), "role == admin").run(input(alice, bob), out, ctx(Map.of()));
        assertThat(status).isZero();
        assertThat(out.records).containsExactly(alice);
    }

    @Test
    void badExpressionFailsWithMessage() {
        Out out = new Out();
        int status = parse(new Where(), "nonsense").run(input(alice), out, ctx(Map.of()));
        assertThat(status).isEqualTo(2);
        assertThat(out.errors).singleElement().asString().contains("column 1");
    }

    @Test
    void pastDeadlineFailsClosed() {
        Out out = new Out();
        var c = ctx(Map.of(), Instant.now().minusSeconds(1), 10_000, List.of(), (b, o) -> 0);
        int status = parse(new Grep(), "(a+)+$").run(input(alice), out, c);
        assertThat(status).isEqualTo(2);
        assertThat(out.errors).singleElement().asString().contains("deadline");
    }

    @Test
    void overlongInputFailsClosed() {
        Out out = new Out();
        var c = ctx(Map.of(), Instant.now().plusSeconds(60), 5, List.of(), (b, o) -> 0);
        int status = parse(new Grep(), "alice").run(input(alice), out, c);
        assertThat(status).isEqualTo(2);
        assertThat(out.errors).singleElement().asString().contains("too long");
    }

    @Test
    void stopsWhenDownstreamIsDone() {
        Out out = new Out();
        out.acceptMax = 1;
        parse(new Grep(), "name").run(input(alice, bob, alice), out, ctx(Map.of()));
        assertThat(out.records).hasSize(1);
    }
}
