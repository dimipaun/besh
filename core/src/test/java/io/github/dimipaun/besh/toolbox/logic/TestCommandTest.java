package io.github.dimipaun.besh.toolbox.logic;

import static io.github.dimipaun.besh.toolbox.logic.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class TestCommandTest {
    @Test
    void trueExpressionIsZero() {
        Out out = new Out();
        assertThat(parse(new TestCommand(), "$n > 3").run(input(), out, ctx(Map.of("n", 5)))).isZero();
        assertThat(out.records).isEmpty();
    }

    @Test
    void falseExpressionIsOne() {
        assertThat(parse(new TestCommand(), "$n", ">", "3").run(input(), new Out(), ctx(Map.of("n", 1)))).isEqualTo(1);
    }

    @Test
    void badExpressionIsTwo() {
        Out out = new Out();
        assertThat(parse(new TestCommand(), "x").run(input(), out, ctx(Map.of()))).isEqualTo(2);
        assertThat(out.errors).hasSize(1);
    }
}
