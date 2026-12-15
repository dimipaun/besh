package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Record;
import picocli.CommandLine;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TailTest {
    @Test
    void keepsLastN() {
        assertThat(lines(run(new Tail(), text("a", "b", "c"), "-n", "2"))).containsExactly("b", "c");
    }

    @Test
    void failsPastBufferCap() {
        Harness h = run(new Tail(), text("a"), 2, Integer.MAX_VALUE, "-n", "3");
        assertThat(h.status).isEqualTo(1);
        assertThat(h.errors).hasSize(1);
    }

    @Test
    void defaultsToTen() {
        var in = java.util.stream.IntStream.range(0, 15).mapToObj(i -> Record.text("l" + i)).toList();
        assertThat(run(new Tail(), in).out).hasSize(10);
    }

    @Test
    void rejectsNegativeN() {
        Harness h = run(new Tail(), text("a", "b"), "-n", "-1");
        assertThat(h.status).isEqualTo(1);
        assertThat(h.errors).singleElement().asString().contains("tail");
        assertThat(h.out).isEmpty();
        assertThat(h.pulled).isZero();
    }

    @Test
    void zeroStopsImmediately() {
        Harness h = run(new Tail(), text("a", "b"), "-n", "0");
        assertThat(h.status).isZero();
        assertThat(h.out).isEmpty();
        assertThat(h.pulled).isZero();
    }

    @Test
    void exactlyAtCapPasses() {
        Harness h = run(new Tail(), text("a", "b", "c"), 2, Integer.MAX_VALUE, "-n", "2");
        assertThat(h.status).isZero();
        assertThat(lines(h)).containsExactly("b", "c");
    }

    @Test
    void rejectsNonNumericN() {
        assertThatThrownBy(() -> run(new Tail(), text("a"), "-n", "x")).isInstanceOf(CommandLine.ParameterException.class);
    }
}
