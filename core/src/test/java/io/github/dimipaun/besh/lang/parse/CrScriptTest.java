package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.sx;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CrScriptTest {
    @Test
    void loneCrSeparatesStatementsAndNeverLeavesAStrayCr() {
        assertThat(sx(parse("a\rb\r"))).isEqualTo("S(C(a); C(b))");
        assertThat(sx(parse("echo x\r\n  echo y\r\n"))).isEqualTo("S(C(echo x); C(echo y))");
        assertThat(sx(parse("x=1\recho $x"))).doesNotContain("\r");
    }

    @Test
    void errorPositionsCountALoneCrAsALine() {
        assertThat(fail("echo a\recho b |").position().line()).isEqualTo(2);
        assertThat(fail("echo a\r\necho b |").position().line()).isEqualTo(2);
    }

    @Test
    void aBlockAcrossLoneCrLines() {
        assertThat(sx(parse("each {\recho a\r}"))).doesNotContain("\r");
    }
}
