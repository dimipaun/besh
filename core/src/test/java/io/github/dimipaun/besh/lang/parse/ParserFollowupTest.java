package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.ast.Node;
import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Height edges (independent recursive count, per node family) and the redirect forms the parser must refuse. */
class ParserFollowupTest {
    /** Independent of ScriptParser.children: walks every Node-typed record component, recursively. */
    static int recursiveHeight(Object n) {
        int max = 0;
        for (RecordComponent rc : n.getClass().getRecordComponents()) {
            try {
                Object v = rc.getAccessor().invoke(n);
                if (v instanceof Node c) {
                    max = Math.max(max, recursiveHeight(c));
                } else if (v instanceof List<?> l) {
                    for (Object o : l) {
                        if (o instanceof Node c) {
                            max = Math.max(max, recursiveHeight(c));
                        }
                    }
                }
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
        return 1 + max;
    }

    private static void sameHeight(String family, String src, int atLeast) {
        Node.Script s = parse(src);
        assertThat(ScriptParser.height(s)).as(family).isEqualTo(recursiveHeight(s)).isGreaterThanOrEqualTo(atLeast);
    }

    private static String nest(String open, String inner, String close, int n) {
        return open.repeat(n) + inner + close.repeat(n);
    }

    private static final int N = 12;

    @Test void heightDoubleQuotedParts() { sameHeight("dq", nest("echo \"a$(", "x", ")\"", N), N * 3); }
    @Test void heightRecordLiteralValues() { sameHeight("record", nest("echo {\"a\": $(", "x", ")}", N), N * 3); }
    @Test void heightListItems() { sameHeight("list", nest("echo [$(", "x", ")]", N), N * 3); }
    @Test void heightEachBlockBodies() { sameHeight("each", nest("x | each { ", "y", " }", N), N * 3); }
    @Test void heightCommandSubstitution() { sameHeight("subst", nest("echo $(", "x", ")", N), N * 3); }
    @Test void heightForBodies() { sameHeight("for", nest("for a in 1; do ", "x", "; done", N), N * 2); }
    @Test void heightWhileBodies() { sameHeight("while", nest("while a; do ", "x", "; done", N), N * 2); }
    @Test void heightIfElifElse() {
        sameHeight("if-then", nest("if a; then ", "x", "; fi", N), N * 2);
        sameHeight("elif", "if a; then b; " + "elif a; then b; ".repeat(N) + "else c; fi", N);
        sameHeight("else", nest("if a; then b; else ", "x", "; fi", N), N * 2);
    }
    @Test void heightAndOrChains() { sameHeight("and-or", "a" + " && a || a".repeat(N), N * 2); }

    private static String word(Random r, int d) {
        return switch (r.nextInt(d <= 0 ? 4 : 9)) {
            case 0 -> "\"w\"";
            case 1 -> "$v";
            case 2 -> "\"p $v\"";
            case 3 -> "'q'";
            case 4 -> "$(" + stmt(r, d - 1) + ")";
            case 5 -> "\"p$(" + stmt(r, d - 1) + ")q\"";
            case 6 -> "{\"k\": " + word(r, d - 1) + ", \"j\": [" + word(r, d - 1) + ", " + word(r, d - 1) + "]}";
            case 7 -> "[" + word(r, d - 1) + ", {\"m\": " + word(r, d - 1) + "}]";
            default -> "...$(" + stmt(r, d - 1) + ")";
        };
    }

    private static String cmd(Random r, int d) {
        StringBuilder sb = new StringBuilder("echo");
        for (int i = r.nextInt(3); i >= 0; i--) {
            sb.append(' ').append(word(r, d));
        }
        return sb.toString();
    }

    private static String stmt(Random r, int d) {
        if (d <= 0) {
            return cmd(r, 0);
        }
        return switch (r.nextInt(9)) {
            case 0 -> cmd(r, d) + " | " + cmd(r, d);
            case 1 -> stmt(r, d - 1) + (r.nextBoolean() ? " && " : " || ") + stmt(r, d - 1);
            case 2 -> "if " + stmt(r, d - 1) + "; then " + stmt(r, d - 1) + "; elif " + stmt(r, d - 1) + "; then "
                    + stmt(r, d - 1) + "; else " + stmt(r, d - 1) + "; fi";
            case 3 -> "for x in " + word(r, d - 1) + " " + word(r, d - 1) + "; do " + stmt(r, d - 1) + "; done";
            case 4 -> "while " + stmt(r, d - 1) + "; do " + stmt(r, d - 1) + "; done";
            case 5 -> "ls | each { " + stmt(r, d - 1) + "; " + stmt(r, d - 1) + " }";
            case 6 -> "x=" + word(r, d - 1);
            default -> cmd(r, d);
        };
    }

    @Test
    void heightMatchesTheRecursiveCountOverGeneratedScripts() {
        int parsed = 0;
        for (long seed = 0; seed < 800; seed++) {
            String src = stmt(new Random(seed), 3) + "; " + stmt(new Random(seed + 1000), 2);
            Node.Script s;
            try {
                s = parse(src);
            } catch (ParseException e) {
                continue; // over a cap: not a sample
            }
            parsed++;
            assertThat(ScriptParser.height(s)).as("seed " + seed + ": " + src).isEqualTo(recursiveHeight(s));
        }
        assertThat(parsed).isGreaterThanOrEqualTo(300);
    }

    // ---- redirects Besh does not have

    @ParameterizedTest
    @ValueSource(strings = {"echo 2> x", "echo 2>x", "echo 1> x", "cat 0< x", "echo 2>@out", "echo a 12> x"})
    void fileDescriptorRedirectsAreRejected(String src) {
        var e = fail(src);
        assertThat(e.getMessage()).contains("file descriptor redirects are not supported");
        assertThat(e.position().line()).isEqualTo(1);
        int i = Math.max(src.indexOf('>'), src.indexOf('<'));
        while (Character.isDigit(src.charAt(i - 1))) {
            i--;
        }
        assertThat(e.position().column()).as("at the fd number").isEqualTo(i + 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"echo 2 > x", "echo a2> x", "echo \"2\"> x", "echo $x2> x", "echo > 2", "echo 2", "echo \u06622> x", "echo \u0662> x"})
    void spacedOrNonNumericFormsStillParse(String src) {
        parse(src);
    }

    @ParameterizedTest
    @ValueSource(strings = {"echo ${x}2> x", "echo \"$x\"2> x", "echo $(echo a)2>x", "echo ${x}2 > x"})
    void aDigitGluedToTheEndOfAWordIsPartOfTheWord(String src) {
        parse(src);
    }

    @Test
    void aGluedDigitRedirectToAVariableIsRefusedAsANonLiteralTarget() {
        assertThat(fail("echo ${x}2>$y").getMessage()).contains("target");
    }

    @Test
    void aSpacedDigitAfterAnExpansionIsStillAFileDescriptor() {
        for (String src : new String[] {"echo $x 2> x", "echo \"$x\" 2> x", "echo ${x} 2>x"}) {
            assertThat(fail(src).getMessage()).contains("file descriptor redirects are not supported");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"echo >(x)", "cat < <x", "cat < <(x)", "echo > >x", "echo >(x) y", "cat <(x)"})
    void redirectTargetsStartingWithParenOrAngleAreRejected(String src) {
        var e = fail(src);
        assertThat(e.getMessage()).contains("target");
        assertThat(e.position().line()).isEqualTo(1);
    }
}
