package io.github.dimipaun.besh.lang.lex;

import static io.github.dimipaun.besh.lang.lex.LexSupport.lex;
import static io.github.dimipaun.besh.lang.lex.LexSupport.show;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Token;
import org.junit.jupiter.api.Test;

class LexerTest {
    @Test
    void operators() {
        assertThat(show("a | b ; c && d || e > f < g >> h\ni")).containsExactly(
                "WORD:a", "PIPE:|", "WORD:b", "SEMICOLON:;", "WORD:c", "AND_IF:&&", "WORD:d", "OR_IF:||",
                "WORD:e", "REDIRECT_OUT:>", "WORD:f", "REDIRECT_IN:<", "WORD:g", "REDIRECT_APPEND:>>",
                "WORD:h", "NEWLINE:\n", "WORD:i");
    }

    @Test
    void endsWithEof() {
        assertThat(lex("a").getLast().type()).isEqualTo(Token.Type.EOF);
        assertThat(lex("").getFirst().type()).isEqualTo(Token.Type.EOF);
    }

    @Test
    void quotes() {
        assertThat(show("echo 'a\\' \"b\\\"c\\n\"")).containsExactly(
                "WORD:echo", "SINGLE_QUOTED:'a\\'", "DOUBLE_QUOTED:\"b\\\"c\\n\"");
        assertThat(show("echo '$x $(y)'")).containsExactly("WORD:echo", "SINGLE_QUOTED:'$x $(y)'");
        assertThat(show("echo \"$(echo \"a\")\"")).containsExactly("WORD:echo", "DOUBLE_QUOTED:\"$(echo \"a\")\"");
    }

    @Test
    void variablesAndSubstitutions() {
        assertThat(show("echo $a $a.b.c ${a.b} $? $(x | $(y 'a)'))")).containsExactly(
                "WORD:echo", "VARIABLE:$a", "VARIABLE:$a.b.c", "BRACED_VARIABLE:${a.b}", "VARIABLE:$?",
                "COMMAND_SUBSTITUTION:$(x | $(y 'a)'))");
    }

    @Test
    void spreadAndPath() {
        assertThat(show("cat ...$xs @in.txt @$f")).containsExactly(
                "WORD:cat", "SPREAD:...", "VARIABLE:$xs", "PATH:@in.txt", "PATH:@$f");
    }

    @Test
    void positionsAreOneBased() {
        var toks = lex("a\n  bc");
        assertThat(toks.get(0).position().toString()).isEqualTo("1:1");
        assertThat(toks.get(2).position().toString()).isEqualTo("2:3");
        assertThat(toks.get(2).position().offset()).isEqualTo(4);
    }

    @Test
    void unterminatedQuoteReportsOpeningColumn() {
        assertThatThrownBy(() -> show("echo \"abc")).isInstanceOfSatisfying(ParseException.class,
                e -> assertThat(e.position().column()).isEqualTo(6));
        assertThatThrownBy(() -> show("echo 'abc")).isInstanceOfSatisfying(ParseException.class,
                e -> assertThat(e.position().column()).isEqualTo(6));
        assertThatThrownBy(() -> show("x $(a")).isInstanceOfSatisfying(ParseException.class,
                e -> assertThat(e.position().column()).isEqualTo(3));
    }
}
