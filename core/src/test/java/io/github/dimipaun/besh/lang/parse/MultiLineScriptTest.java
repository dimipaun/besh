package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.sx;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F49: a newline separates commands like ';'. */
class MultiLineScriptTest {

    @Test
    void newlineSeparatesCommands() {
        assertThat(sx("a\nb\n\n\nc\n")).isEqualTo("S(C(a); C(b); C(c))");
        assertThat(sx("a\r\nb\r\n")).isEqualTo("S(C(a); C(b))");
    }

    @Test
    void commentsAndBlankLinesAreIgnored() {
        assertThat(sx("# header\na # trailing\n\n  # indented\nb a#b")).isEqualTo("S(C(a); C(b a#b))");
    }

    @Test
    void controlFlowAcrossLines() {
        assertThat(sx("if a\nthen\n  b\n  c\nelif d\nthen\n  e\nelse\n  f\nfi\n"))
                .isEqualTo("S(IF(C(a), S(C(b); C(c)), S(IF(C(d), S(C(e)), S(C(f))))))");
        assertThat(sx("for x in 1 2\ndo\n  echo $x\ndone")).isEqualTo("S(FOR(x in 1 2; S(C(echo $x))))");
        assertThat(sx("while a\ndo\n  b\ndone")).isEqualTo("S(WHILE(C(a), S(C(b))))");
    }

    @Test
    void listsAndPipesContinueAfterTheOperator() {
        assertThat(sx("a &&\n  b ||\n  c")).isEqualTo("S(OR(AND(C(a), C(b)), C(c)))");
        assertThat(sx("a |\n  b")).isEqualTo("S(P(C(a) | C(b)))");
    }

    @Test
    void backslashNewlineContinuesALine() {
        assertThat(sx("echo a \\\n  b")).isEqualTo("S(C(echo a b))");
    }

    @Test
    void literalsMayRunOverLines() {
        assertThat(sx("echo {\n  \"a\": 1,\n  \"b\": [1,\n 2]\n}\necho x"))
                .isEqualTo("S(C(echo {\"a\": 1, \"b\": [1, 2]}); C(echo x))");
    }

    @Test
    void errorsReportTheirLineAndColumn() {
        var e = fail("a\nb\nif c; then\n  d\n  echo {\"x\": }\nfi");
        assertThat(e.position().line()).isEqualTo(5);
        assertThat(e.position().column()).isEqualTo(14);
        e = fail("a\n\nif b; then c\n");
        assertThat(e.position().line()).isEqualTo(4);
        assertThat(e.position().column()).isEqualTo(1);
    }

    @Test
    void eachBlockSpansLinesAndLiteralsInside() {
        assertThat(sx("ls | each {\n  echo {\"n\": $name}\n}")).isEqualTo("S(P(C(ls) | C(each {S(C(echo {\"n\": $name}))})))");
    }
}
