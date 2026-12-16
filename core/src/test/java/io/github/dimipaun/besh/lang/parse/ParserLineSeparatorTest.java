package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.parse;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.sx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.lang.ParseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Round-2 fixes: line separators in path refs and array forms, and the internal-error message. */
class ParserLineSeparatorTest {
    /** U+2028, U+2029 and U+0085 do not break a lexer word but are not matched by a regex dot. */
    private static final String[] SEPARATORS = {"\u2028", "\u2029", "\u0085"};

    @Test
    void pathRefsRejectExpansionsAndQuotesAfterALineSeparator() {
        for (String sep : SEPARATORS) {
            assertThat(fail("cat @$HOME" + sep).getMessage()).as("dollar " + sep).contains("must be literal");
            assertThat(fail("echo > @$x" + sep).getMessage()).as("redirect " + sep).contains("must be literal");
            assertThat(fail("echo > @x" + sep + "\"y\"").getMessage()).as("quotes " + sep).contains("must be literal");
            assertThat(fail("cat @" + sep + "`id`").getMessage()).as("backtick " + sep).contains("must be literal");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\r", "\n", "\r\n"})
    void aNewlineNeverLetsAnExpansionOrQuoteIntoAPath(String nl) {
        for (String src : new String[] {"cat @$HOME" + nl, "echo > @$x" + nl, "echo > @x" + nl + "\"y\""}) {
            try {
                assertThat(sx(parse(src))).as(src).doesNotContainPattern("(?s)@[^ ;,)]*[$`'\"]");
            } catch (ParseException e) {
                // rejected is fine
            }
        }
    }

    @Test
    void anArrayAssignmentWithALineSeparatorInTheIndexIsRejectedAsAnArray() {
        for (String sep : new String[] {"\n", "\r", "\u2028", "\u2029", "\u0085"}) {
            assertThat(fail("a[" + sep + "]=1").getMessage()).as(sep).contains("bash arrays");
        }
    }

    @Test
    void anInternalBugIsReportedAsSuchNotAsALiteralProblem() {
        var broken = (io.github.dimipaun.besh.spi.Limits) java.lang.reflect.Proxy.newProxyInstance(
                io.github.dimipaun.besh.spi.Limits.class.getClassLoader(),
                new Class<?>[] {io.github.dimipaun.besh.spi.Limits.class}, (p, m, a) -> {
                    if (m.getName().equals("maxLiteralNestingDepth")) return 32;
                    throw new IllegalStateException("boom");
                });
        assertThatThrownBy(() -> new ScriptParser(broken).parse("echo hi")).isInstanceOf(ParseException.class)
                .hasMessageContaining("internal parser error").hasMessageNotContaining("boom");
    }
}
