package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.sx;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** F43: the command word and the path after {@code @} are literal, or the script does not parse. */
class LiteralCommandWordTest {

    @ParameterizedTest
    @ValueSource(strings = {"$c", "$c arg", "${c}", "$(echo ls)", "\"$c\"", "ls$c", "$c.name", "...$c", "x | $c",
            "a && $c", "echo x; $c", "if $c; then a; fi", "while $c; do a; done", "x | each { $c }",
            "echo $(a; $c)", "@f | cat"})
    void nonLiteralCommandWordIsRejected(String src) {
        assertThat(fail(src).getMessage()).contains("literal");
    }

    @ParameterizedTest
    @ValueSource(strings = {"cat @$f", "cat @\"a b\"", "cat @${f}", "cat @$(x)", "cat @a$f", "cat < @$f", "echo x > @$f",
            "cat @'x'", "cat @", "cat > @"})
    void nonLiteralPathIsRejected(String src) {
        fail(src);
        assertThat(fail("cat @$f").getMessage()).contains("literal");
    }

    @ParameterizedTest
    @ValueSource(strings = {"echo x > $f", "echo x > \"$f\"", "echo x > $(date)", "echo x > ${f}", "echo x > obj$n", "cat < $f",
            "echo x > {\"a\": 1}"})
    void serverObjectTargetMustBeALiteralName(String src) {
        assertThat(fail(src).getMessage()).contains("literal");
    }

    @Test
    void quotedLiteralCommandWordIsStillLiteral() {
        assertThat(sx("'ls' -l")).isEqualTo("S(C(ls -l))");
        assertThat(sx("\"ls\"")).isEqualTo("S(C(ls))");
        assertThat(sx("l's'")).isEqualTo("S(C(ls))");
    }

    @Test
    void expansionsAreStillFineAsArguments() {
        assertThat(sx("cat $f ${g} $(h) @path")).isEqualTo("S(C(cat $f ${g} $(S(C(h))) @path))");
    }

    @Test
    void errorPointsAtTheCommandWord() {
        assertThat(fail("echo a\n  $c b").position().line()).isEqualTo(2);
        assertThat(fail("echo a\n  $c b").position().column()).isEqualTo(3);
        assertThat(fail("cat @$f").position().column()).isEqualTo(5);
    }
}
