package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.limits;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.lang.ParseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ParserErrorTest {

    private static void at(String src, int line, int col, String text) {
        ParseException e = fail(src);
        assertThat(e.position().line()).as(e.getMessage()).isEqualTo(line);
        assertThat(e.position().column()).as(e.getMessage()).isEqualTo(col);
        assertThat(e.getMessage()).contains(text);
    }

    @Test
    void missingValueReportsColumn31() {
        at("echo {\"name\": \"alice\", \"age\": }", 1, 31, "expected value after ':'");
    }

    @Test
    void literalErrorsCarryLineAndColumnOnLaterLines() {
        at("echo ok\necho {\"a\": 1 \"b\": 2}", 2, 14, "expected ',' or '}'");
        at("echo {\"a\"  1}", 1, 12, "expected ':'");
        at("echo {\"a\": 1,}", 1, 14, "expected quoted key");
        at("echo {\"a\": nope}", 1, 12, "unexpected 'nope'");
        at("echo [1,,2]", 1, 9, "expected value");
        at("echo {\"a\": \"\\q\"}", 1, 13, "invalid escape");
        at("echo {\"$x\": 1}", 1, 7, "keys cannot contain");
    }

    @Test
    void appendIsRejected() {
        at("echo hi >> out", 1, 9, ">>");
    }

    @ParameterizedTest
    @ValueSource(strings = {"a[0]=1", "a=(1 2)", "echo ${a[@]}", "echo ${a[0]}", "echo \"${a[@]}\"", "declare -a x"})
    void bashArraysAreRejected(String src) {
        assertThat(fail(src).getMessage()).containsAnyOf("array", "declare");
    }

    @ParameterizedTest
    @ValueSource(strings = {"cat <<EOF", "cat <<< x", "(echo hi)", "f() { echo hi; }", "function f { echo; }",
            "case x in y) echo;; esac"})
    void unsupportedConstructsSayNotSupportedInV1(String src) {
        assertThat(fail(src).getMessage()).contains("not supported in v1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"echo ${$(date)}", "echo ${a$(date)}", "echo ${x:-$y}", "echo ${${x}}", "echo ${`date`}",
            "echo \"${$(date)}\"", "echo ${#x}", "echo ${x:-d}"})
    void bracedExpansionsAreLeavesOnly(String src) {
        fail(src);
    }

    @Test
    void backticksAreRejected() {
        assertThat(fail("echo `date`").getMessage()).contains("backticks");
        assertThat(fail("echo \"a `date`\"").getMessage()).contains("backticks");
        assertThat(fail("echo {\"a\": \"`date`\"}").getMessage()).contains("backticks");
    }

    @Test
    void bareScalarSourceMustBeRecords() {
        for (String src : new String[] {"'hello' | grep x", "42 | grep x", "true | grep x", "null | grep x",
                "[1, 2] | grep x", "[\"a\"] | grep x"}) {
            assertThat(fail(src).getMessage()).contains("pipe elements must be records");
        }
        at("[1] | cat", 1, 2, "pipe elements must be records");
    }

    @Test
    void literalOutsideSourcePositionIsRejected() {
        fail("{\"a\": 1}");
        fail("echo x | {\"a\": 1}");
    }

    @Test
    void mismatchedClosersAreLexerErrors() {
        fail("echo [1)");
        fail("echo $(echo ]");
    }

    @Test
    void controlFlowErrorsPointAtTheProblem() {
        at("if a; then b", 1, 13, "expected 'fi'");
        at("fi", 1, 1, "unexpected 'fi'");
        at("if a; then b; done", 1, 15, "unexpected 'done'");
        at("for x a; do b; done", 1, 7, "expected 'in'");
        at("while a; do b", 1, 14, "expected 'done'");
        at("if a; then fi", 1, 12, "expected a command");
        at("echo a; ; echo b", 1, 9, "expected a command");
        at("echo }", 1, 6, "unexpected '}'");
        at("echo { x }", 1, 6, "only allowed after 'each'");
        at("a | if x; then y; fi", 1, 5, "cannot be piped");
        at("a=1 | b", 1, 5, "piped");
        at("echo hi |", 1, 10, "expected a command");
        at("each { echo x", 1, 14, "expected '}'");
    }

    @Test
    void spreadMustBeAWholeArgumentOverAnExpansion() {
        fail("echo ...");
        fail("echo ...abc");
        fail("echo ...$a$b");
        fail("echo ... $a");
    }

    @Test
    void errorsInsideSubstitutionsUseScriptPositions() {
        at("echo hi\necho $(cat >> x)", 2, 12, ">>");
        at("echo \"$(echo ${a[0]})\"", 1, 14, "array");
        at("echo $(echo $(fi))", 1, 15, "unexpected 'fi'");
    }

    @Test
    void scriptLengthIsHonoured() {
        assertThatThrownBy(() -> new ScriptParser(limits(8, 10)).parse("echo 12345678901"))
                .isInstanceOf(ParseException.class).hasMessageContaining("longer than 10");
    }

    @Test
    void nestingBeyondTheLimitFails() {
        ScriptParser p = new ScriptParser(limits(3, 1000));
        p.parse("echo $(echo $(echo $(echo x)))");
        assertThatThrownBy(() -> p.parse("echo $(echo $(echo $(echo $(echo x))))")).isInstanceOf(ParseException.class)
                .hasMessageContaining("nesting");
    }

    @Test
    void twentyThousandNestedConstructsGiveAParseExceptionNotAStackOverflow() {
        int n = 20_000;
        ScriptParser huge = new ScriptParser(limits(Integer.MAX_VALUE, Integer.MAX_VALUE));
        String[] scripts = {
                "echo " + "$(".repeat(n) + "x" + ")".repeat(n),
                "echo " + "[".repeat(n) + "]".repeat(n),
                "echo " + "{\"a\": ".repeat(n) + "1" + "}".repeat(n),
                "echo \"" + "$(".repeat(n) + "x" + ")".repeat(n) + "\"",
                "each { ".repeat(n) + "echo x" + " }".repeat(n),
                "if a; then\n".repeat(n) + "b\n" + "fi\n".repeat(n),
                "while a; do\n".repeat(n) + "b\n" + "done\n".repeat(n),
                "a" + " && a".repeat(n),
                "if a; then b; " + "elif a; then b; ".repeat(n) + "fi",
        };
        for (String s : scripts) {
            assertThatThrownBy(() -> huge.parse(s)).isInstanceOf(ParseException.class);
        }
    }
}
