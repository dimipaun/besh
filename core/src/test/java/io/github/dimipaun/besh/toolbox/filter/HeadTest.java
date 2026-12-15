package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Record;
import picocli.CommandLine;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HeadTest {
    @Test
    void takesFirstN() {
        assertThat(lines(run(new Head(), text("a", "b", "c"), "-n", "2"))).containsExactly("a", "b");
    }

    @Test
    void stopsUpstreamWhenEmitReturnsFalse() {
        Harness h = run(new Head(), text("a", "b", "c", "d"), 1000, 1, "-n", "3");
        assertThat(h.out).hasSize(1);
        assertThat(h.pulled).isEqualTo(1);
    }

    @Test
    void defaultsToTen() {
        var in = java.util.stream.IntStream.range(0, 15).mapToObj(i -> Record.text("l" + i)).toList();
        assertThat(run(new Head(), in).out).hasSize(10);
    }

    @Test
    void rejectsNegativeN() {
        Harness h = run(new Head(), text("a"), "-n", "-1");
        assertThat(h.status).isEqualTo(1);
        assertThat(h.errors).singleElement().asString().contains("head");
        assertThat(h.out).isEmpty();
    }

    @Test
    void zeroEmitsNothingAndReadsNothing() {
        Harness h = run(new Head(), text("a", "b"), "-n", "0");
        assertThat(h.out).isEmpty();
        assertThat(h.pulled).isZero();
    }

    @Test
    void rejectsNonNumericN() {
        assertThatThrownBy(() -> run(new Head(), text("a"), "-n", "x")).isInstanceOf(CommandLine.ParameterException.class);
    }

    @Test
    void stopsWhenCancelled() {
        Harness h = run(new Head(), text("a", "b", "c", "d"), 1000, Integer.MAX_VALUE, 2, "-n", "4");
        assertThat(h.status).isEqualTo(124);
        assertThat(h.pulled).isEqualTo(2);
    }
}
