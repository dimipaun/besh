package io.github.dimipaun.besh.lang.lex;

import static io.github.dimipaun.besh.lang.lex.LexSupport.lex;
import static io.github.dimipaun.besh.lang.lex.LexSupport.limits;
import static io.github.dimipaun.besh.lang.lex.LexSupport.show;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import io.github.dimipaun.besh.lang.ParseException;
import java.time.Duration;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class LexerRobustnessTest {
    private static ParseException fail(String src) {
        return (ParseException) catchThrowable(src);
    }

    private static Throwable catchThrowable(String src) {
        try {
            lex(src);
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    @Test
    void deepNestingNeverOverflowsTheStack() {
        var huge = new Lexer(limits(Integer.MAX_VALUE));
        assertThatThrownBy(() -> huge.lex("[".repeat(100_000))).isInstanceOf(ParseException.class);
        assertThatThrownBy(() -> huge.lex("$(\"".repeat(30_000))).isInstanceOf(ParseException.class);
        assertThat(huge.lex("[".repeat(100_000) + "]".repeat(100_000))).hasSize(2);
    }

    @Test
    void depthLimitStillApplies() {
        assertThatThrownBy(() -> lex("[".repeat(9) + "]".repeat(9))).isInstanceOf(ParseException.class)
                .hasMessageContaining("nesting");
        assertThat(lex("[".repeat(8) + "]".repeat(8))).hasSize(2);
    }

    @Test
    void manyTokensLexInLinearTime() {
        var src = "a\n".repeat(250_000);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThat(lex(src)).hasSize(500_001));
    }

    @Test
    void overLengthScriptIsRefused() {
        var small = new Lexer(limits(8, 10));
        assertThat(small.lex("0123456789")).hasSize(2);
        assertThatThrownBy(() -> small.lex("01234567890")).isInstanceOf(ParseException.class)
                .hasMessageContaining("longer than 10");
    }

    @Test
    void lineContinuation() {
        assertThat(show("a \\\nb")).containsExactly("WORD:a", "WORD:b");
        assertThat(show("a \\\r\nb")).containsExactly("WORD:a", "WORD:b");
        assertThat(lex("a \\\r\nb").get(1).position().toString()).isEqualTo("2:1");
    }

    @Test
    void backslashAtEndOfInput() {
        assertThat(show("a \\")).containsExactly("WORD:a", "WORD:\\");
    }

    @Test
    void commentStartRules() {
        assertThat(show("a#b")).containsExactly("WORD:a#b");
        assertThat(show("\"a\"#b")).containsExactly("DOUBLE_QUOTED:\"a\"", "WORD:#b");
        assertThat(show("$(x)#y")).containsExactly("COMMAND_SUBSTITUTION:$(x)", "WORD:#y");
        assertThat(show("a #b")).containsExactly("WORD:a", "COMMENT:#b");
    }

    @Test
    void ampersandAndPipe() {
        assertThat(show("a && b")).containsExactly("WORD:a", "AND_IF:&&", "WORD:b");
        assertThat(fail("a & b").getMessage()).contains("background");
        assertThat(fail("a |& b").getMessage()).contains("background");
        assertThat(fail("a |& b").position().column()).isEqualTo(4);
    }

    @Test
    void positions() {
        var crlf = lex("a\r\nb");
        assertThat(crlf.get(2).position().toString()).isEqualTo("2:1");
        assertThat(crlf.get(2).position().offset()).isEqualTo(3);
        assertThat(lex("a\tb").get(1).position().column()).isEqualTo(3);
        assertThat(lex("a\nb\n  c").get(4).position().toString()).isEqualTo("3:3");
        // columns count UTF-16 chars: a non-BMP character is two
        assertThat(lex("😀 a").get(1).position().column()).isEqualTo(4);
    }

    @Test
    void mismatchedClosersAreLexErrors() {
        assertThat(fail("x [1)").getMessage()).contains("mismatched");
        assertThat(fail("x [1)").position().column()).isEqualTo(5);
        assertThat(fail("$(a]").getMessage()).contains("mismatched");
        assertThat(fail("${a)").getMessage()).contains("mismatched");
        assertThat(show("[(1), {\"a\": [2]}]")).hasSize(1);
    }

    @Test
    void controlCharactersAreErrors() {
        var e = fail("a\0b");
        assertThat(e.getMessage()).contains("unexpected control character");
        assertThat(e.position().column()).isEqualTo(2);
        assertThat(fail("\u0001").getMessage()).contains("control character");
        assertThat(fail("@p\u007f").getMessage()).contains("control character");
        assertThat(show("'a\0b'")).hasSize(1);
        assertThat(show("a\tb\r\n")).containsExactly("WORD:a", "WORD:b", "NEWLINE:\n");
    }

    @Test
    void positionalVariableIsWordPieces() {
        assertThat(show("$1")).containsExactly("WORD:$", "WORD:1");
    }

    @Test
    @Timeout(30)
    void edgeInputsOnlyEverThrowParseException() {
        for (var src : new String[] {"{\"k\"", "{\"k\": ", "{\"", "{", "[", "$", "${", "$(", "\"", "'", "\\", "", "a\ud83d",
                "\ud83d", "\"\\"}) {
            var t = catchThrowable(src);
            assertThat(t).as(src).satisfiesAnyOf(x -> assertThat(x).isNull(), x -> assertThat(x).isInstanceOf(ParseException.class));
        }
    }

    @Test
    @Timeout(60)
    void fuzzOnlyEverThrowsParseException() {
        var alphabet = "a ${}[]()\"'\\,:#><|;&@\n\t".toCharArray();
        var rnd = new Random(42);
        for (int n = 0; n < 20_000; n++) {
            var sb = new StringBuilder();
            for (int len = rnd.nextInt(12); len > 0; len--) {
                sb.append(alphabet[rnd.nextInt(alphabet.length)]);
            }
            var src = sb.toString();
            var t = catchThrowable(src);
            assertThat(t).as(src).satisfiesAnyOf(x -> assertThat(x).isNull(), x -> assertThat(x).isInstanceOf(ParseException.class));
        }
    }
}
