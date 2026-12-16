package io.github.dimipaun.besh.toolbox.logic;

import static io.github.dimipaun.besh.toolbox.logic.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.Record;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EachTest {
    private final Block block = new Block() { };

    @Test
    void runsBlockPerRecordBindingIt() {
        List<Object> seen = new ArrayList<>();
        var c = ctx(Map.of(), Instant.now().plusSeconds(60), 100, List.of(block), (b, o) -> {
            seen.add(b.get("it"));
            o.print("done");
            return 0;
        });
        Out out = new Out();
        int status = parse(new Each(), "{block}").run(input(Record.of("a", 1), Record.of("a", 2)), out, c);
        assertThat(status).isZero();
        assertThat(seen).containsExactly(Map.of("a", 1), Map.of("a", 2));
        assertThat(out.lines()).containsExactly("done", "done");
    }

    @Test
    void namedVariable() {
        List<Object> seen = new ArrayList<>();
        var c = ctx(Map.of(), Instant.now().plusSeconds(60), 100, List.of(block), (b, o) -> {
            seen.add(b.keySet());
            return 0;
        });
        parse(new Each(), "--var", "u", "{block}").run(input(Record.of("a", 1)), new Out(), c);
        assertThat(seen).containsExactly(java.util.Set.of("u"));
    }

    @Test
    void failingBlockStatusIsReturned() {
        var c = ctx(Map.of(), Instant.now().plusSeconds(60), 100, List.of(block), (b, o) -> 3);
        assertThat(parse(new Each(), "{block}").run(input(Record.of("a", 1)), new Out(), c)).isEqualTo(3);
    }

    @Test
    void stopsWhenDownstreamIsDone() {
        int[] runs = {0};
        var c = ctx(Map.of(), Instant.now().plusSeconds(60), 100, List.of(block), (b, o) -> {
            runs[0]++;
            o.print("x");
            return 0;
        });
        Out out = new Out();
        out.acceptMax = 1;
        parse(new Each(), "{block}").run(input(Record.of("a", 1), Record.of("a", 2)), out, c);
        assertThat(runs[0]).isEqualTo(1);
    }

    @Test
    void missingBlockIsAnError() {
        Out out = new Out();
        assertThat(parse(new Each(), "{block}").run(input(Record.of("a", 1)), out, ctx(Map.of()))).isEqualTo(2);
        assertThat(out.errors).hasSize(1);
    }

    @Test
    void cancelStopsReadingTheRestOfALongStream() {
        var in = new Counting(1_000_000, i -> Record.of("n", i));
        int[] seen = {0};
        var c = ctx(Map.of(), Instant.now().plusSeconds(60), 100, List.of(block), (b, o) -> 0, () -> ++seen[0] > 5);
        int status = parse(new Each(), "{block}").run(in, new Out(), c);
        assertThat(status).isEqualTo(124);
        assertThat(in.reads.get()).isLessThan(20);
    }
}
