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
        assertThat(status).isEqualTo(124);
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

    @Test
    void outsideTheRe2DialectIsACleanSyntaxError() {
        for (String p : new String[] {"(a)\\1", "(?=a)", "(?<=a)b", "a*+", "a{2000}", "(secret", "a".repeat(5000)}) {
            Out out = new Out();
            int status = parse(new Grep(), p).run(input(alice), out, ctx(Map.of()));
            assertThat(status).as(p.length() > 50 ? "long" : p).isEqualTo(2);
            assertThat(out.errors).singleElement().asString().startsWith("grep: invalid regular expression")
                    .doesNotContain(p);
        }
    }

    @Test
    void compilesOncePerRunNotPerLine() {
        // A bad pattern fails before any record is read.
        var in = new Counting(5, i -> alice);
        parse(new Grep(), "(a)\\1").run(in, new Out(), ctx(Map.of()));
        assertThat(in.reads).hasValue(0);
    }

    @Test
    void largeInputWithShortDeadlineStopsWith124() {
        Record big = Record.text("a".repeat(8_000_000));
        var c = ctx(Map.of(), Instant.now().plusMillis(20), 10_000_000, List.of(), (b, o) -> 0);
        Out out = new Out();
        long t0 = System.nanoTime();
        int status = parse(new Grep(), "(a|aa)+b").run(input(big), out, c);
        assertThat(status).isEqualTo(124);
        assertThat(out.errors).singleElement().asString().contains("deadline");
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(5_000);
    }

    @Test
    void cancelledDuringTheMatchStopsWith124() {
        int[] calls = {0};
        // 1st call: the loop check; 2nd: the guard's up-front check.
        var c = ctx(Map.of(), Instant.now().plusSeconds(60), 10_000, List.of(), (b, o) -> 0, () -> ++calls[0] > 1);
        Out out = new Out();
        assertThat(parse(new Grep(), "alice").run(input(alice), out, c)).isEqualTo(124);
        assertThat(out.errors).singleElement().asString().contains("cancel");
    }

    @Test
    void cancelStopsReadingTheRestOfALongStream() {
        var in = new Counting(1_000_000, i -> Record.text("line " + i));
        int[] seen = {0};
        var c = ctx(Map.of(), Instant.now().plusSeconds(60), 10_000, List.of(), (b, o) -> 0, () -> ++seen[0] > 5);
        int status = parse(new Grep(), "zzz").run(in, new Out(), c);
        assertThat(status).isEqualTo(124);
        assertThat(in.reads.get()).isLessThan(20);
    }

    @Test
    void quietStopsReadingAtTheFirstMatch() {
        var in = new Counting(1_000_000, i -> Record.text("line " + i));
        int status = parse(new Grep(), "-q", "line 3").run(in, new Out(), ctx(Map.of()));
        assertThat(status).isZero();
        assertThat(in.reads.get()).isEqualTo(4);
    }

    @Test
    void quietWhereStopsAtTheFirstMatchToo() {
        var in = new Counting(1_000_000, i -> Record.of("n", i));
        assertThat(parse(new Where(), "-q", "n == 2").run(in, new Out(), ctx(Map.of()))).isZero();
        assertThat(in.reads.get()).isEqualTo(3);
    }
}
