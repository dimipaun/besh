package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.limits;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.sx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.ast.Node.*;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Review-fix tests: linear-time literal assignment, trailing text, piped assignments, error-only failures, depth. */
class ParserHardeningTest {
    private static final ScriptParser DEFAULT_64K = new ScriptParser(limits(32, 64 * 1024));

    // ---- 1. performance

    @Test
    @Timeout(2)
    void manyEmptyListAssignmentsParseInLinearTime() {
        String src = "x=[];".repeat(13_107);
        assertThat(DEFAULT_64K.parse(src).statements()).hasSize(13_107);
    }

    @Test
    @Timeout(2)
    void manyRecordAssignmentsParseInLinearTime() {
        String src = "x={\"a\":1};".repeat(13_000);
        assertThat(new ScriptParser(limits(32, 256 * 1024)).parse(src).statements()).hasSize(13_000);
    }

    @Test
    @Timeout(2)
    void longSingleValuesParseQuickly() {
        String list = "x=[" + "1,".repeat(30_000) + "1]";
        assertThat(DEFAULT_64K.parse(list).statements()).hasSize(1);
        String rec = "x={" + "\"a\":1,".repeat(8_000) + "\"b\":2}";
        assertThat(DEFAULT_64K.parse(rec).statements()).hasSize(1);
    }

    @Test
    void positionsAfterTheReLexStayInScriptCoordinates() {
        var s = ParseSupport.parse("echo a\nx=[1,\n  2]\ny={\"k\": [3]}");
        Assignment y = (Assignment) s.statements().get(2);
        assertThat(y.position().line()).isEqualTo(4);
        RecordLiteral r = (RecordLiteral) y.value().parts().get(0);
        assertThat(r.entries().get(0).position().column()).isEqualTo(4);
        Assignment x = (Assignment) s.statements().get(1);
        ListLiteral l = (ListLiteral) x.value().parts().get(0);
        assertThat(l.items().get(1).position().line()).isEqualTo(3);
        assertThat(l.items().get(1).position().column()).isEqualTo(3);
        ParseException e = fail("echo a\nx=[1,\n  2,,]");
        assertThat(e.position().line()).isEqualTo(3);
        assertThat(e.position().column()).isEqualTo(5);
    }

    @Test
    void unterminatedLiteralValueIsPositioned() {
        ParseException e = fail("echo a\nx=[1, 2");
        assertThat(e.position().line()).isEqualTo(2);
        assertThat(e.position().column()).isEqualTo(3);
    }

    // ---- 2. trailing text after a literal value

    @ParameterizedTest
    @ValueSource(strings = {"x=[1]b", "x=[1,2]rm", "x=[]junk", "x={\"a\":1}b", "x=[1]\"q\"", "x=[1]$y", "x=[1]'q'",
            "x={\"a\": 1}$(echo)"})
    void trailingTextAfterALiteralValueIsAnError(String src) {
        assertThat(fail(src).getMessage()).contains("literal in an assignment must be followed");
    }

    @Test
    void aLiteralValueFollowedBySpaceOrSeparatorIsFine() {
        assertThat(sx("x=[1]; y=[2]")).isEqualTo("S(A(x=[1]); A(y=[2]))");
        assertThat(sx("x={\"a\": 1}\ny=2")).isEqualTo("S(A(x={\"a\": 1}); A(y=2))");
        // a following word is not literal tail: it is judged exactly as after x=1
        assertThat(fail("x=1 y").getMessage()).contains("unexpected 'y'");
        assertThat(fail("x=[1] y").getMessage()).contains("unexpected 'y'");
    }

    // ---- 3. assignment as a later pipe stage

    @Test
    void assignmentCannotBeAPipeStage() {
        assertThat(fail("echo hi | x=1").getMessage()).contains("an assignment cannot be piped in v1");
        assertThat(fail("echo hi | cat | x=[1]").getMessage()).contains("an assignment cannot be piped in v1");
        assertThat(fail("a=1 | b").getMessage()).contains("piped");
        assertThat(sx("x=1 && y=2")).isEqualTo("S(AND(A(x=1), A(y=2)))");
    }

    // ---- 4. only ParseException

    @ParameterizedTest
    @ValueSource(strings = {"{\"k\"", "x={\"k\": ", "x={\"", "x=[", "{\"", "echo {\"k\"", "x=[\"a\"", "x={'k'"})
    void unterminatedLiteralsAreParseExceptions(String src) {
        ParseException e = fail(src);
        assertThat(e.position().line()).isGreaterThanOrEqualTo(1);
        assertThat(e.position().column()).isGreaterThanOrEqualTo(1);
    }

    // ---- 5. nesting limits

    private static String nest(String kind, int n) {
        return switch (kind) {
            case "if" -> "if a; then\n".repeat(n) + "b\n" + "fi\n".repeat(n);
            case "while" -> "while a; do\n".repeat(n) + "b\n" + "done\n".repeat(n);
            case "each" -> "each { ".repeat(n) + "echo x" + " }".repeat(n);
            case "subst" -> "echo $(".repeat(n) + "x" + ")".repeat(n);
            case "list" -> "echo " + "[".repeat(n) + "]".repeat(n);
            default -> throw new IllegalArgumentException(kind);
        };
    }

    private static final String[] KINDS = {"if", "while", "each", "subst", "list"};

    @Test
    void thirtyThreeLevelsFailUnderDefaultLimits() {
        for (String k : KINDS) {
            ParseException e = fail(nest(k, 33));
            assertThat(e.getMessage()).as(k).contains("nesting deeper than 32");
            ParseSupport.parse(nest(k, 32));
        }
    }

    @Test
    void sixtyFiveLevelsFailUnderUnlimitedLimitsAtTheParsersOwnCeiling() {
        ScriptParser unlimited = new ScriptParser(limits(Integer.MAX_VALUE, Integer.MAX_VALUE));
        int parsed = 0;
        for (String k : KINDS) {
            ParseException over = org.junit.jupiter.api.Assertions.assertThrows(ParseException.class, () -> unlimited.parse(nest(k, 65)));
            assertThat(over.getMessage()).as(k).startsWith("nesting deeper than 64 at ");
            // 64 levels is exactly within the nesting budget: it parses, or a kind taller than the tree ceiling is refused for that
            try {
                unlimited.parse(nest(k, 64));
                parsed++;
            } catch (ParseException e) {
                assertThat(e.getMessage()).as(k).startsWith("script nests too deeply");
            }
        }
        assertThat(parsed).as("kinds that parse at exactly 64 levels").isGreaterThan(0);
    }

    @Test
    void twentyThousandLevelsGetTheParsersOwnMessage() {
        ScriptParser unlimited = new ScriptParser(limits(Integer.MAX_VALUE, Integer.MAX_VALUE));
        for (String k : KINDS) {
            assertThatThrownBy(() -> unlimited.parse(nest(k, 20_000))).as(k).isInstanceOf(ParseException.class)
                    .hasMessageContaining("nesting deeper than 64").hasMessageNotContaining("too deeply");
        }
    }

    // ---- 6. hardening

    @Test
    void echoedTokenTextIsCapped() {
        String junk = "a".repeat(30_000);
        for (String src : new String[] {"for x " + junk, "echo [" + junk + "]", "if " + junk, "echo x | " + junk + " >",
                "echo >" + " >" + junk}) {
            ParseException e;
            try {
                ParseSupport.parse(src);
                continue;
            } catch (ParseException x) {
                e = x;
            }
            assertThat(e.getMessage().length()).as(src.substring(0, 12)).isLessThan(200);
        }
        assertThat(fail("for x " + junk).getMessage()).contains("…");
        assertThat(fail("echo [" + junk + "]").getMessage()).contains("…").hasSizeLessThan(200);
    }

    @Test
    void blockCloserStandsAlone() {
        assertThat(fail("each { a }x").getMessage()).contains("'}'");
        fail("each { a }\"x\"");
        fail("each { a }$x");
        sx("each { a }; echo");
        sx("each { a }\necho");
    }

    @Test
    void pathMustStartAWord() {
        fail("cat \"x\"@/etc/passwd");
        fail("cat $x@/etc/passwd");
        fail("cat 'x'@/p");
        assertThat(sx("cat @/etc/passwd")).isEqualTo("S(C(cat @/etc/passwd))");
    }

    @Test
    void spreadCannotBeAnAssignmentValue() {
        assertThat(fail("x=$x...$x").getMessage()).contains("spread");
        assertThat(sx("echo ...$x")).isEqualTo("S(C(echo ...$x))");
    }
}
