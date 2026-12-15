package io.github.dimipaun.besh.lang.lex;

import static io.github.dimipaun.besh.lang.lex.LexSupport.limits;
import static io.github.dimipaun.besh.lang.lex.LexSupport.show;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.lang.ParseException;
import org.junit.jupiter.api.Test;

class LexerLiteralTest {
    @Test
    void braceBeforeQuotedKeyIsRecord() {
        assertThat(show("echo { \"k\": {\"n\": [1, \"}\"]} }")).containsExactly(
                "WORD:echo", "RECORD_LITERAL:{ \"k\": {\"n\": [1, \"}\"]} }");
    }

    @Test
    void otherBraceIsBlock() {
        assertThat(show("each { echo hi }")).containsExactly(
                "WORD:each", "BLOCK_OPEN:{", "WORD:echo", "WORD:hi", "BLOCK_CLOSE:}");
        assertThat(show("each {}")).containsExactly("WORD:each", "BLOCK_OPEN:{", "BLOCK_CLOSE:}");
    }

    @Test
    void interpolationInsideLiteralStaysRaw() {
        assertThat(show("echo {\"a\": $(echo \"}\")}")).containsExactly(
                "WORD:echo", "RECORD_LITERAL:{\"a\": $(echo \"}\")}");
    }

    @Test
    void unterminatedRecordReportsOpeningColumn() {
        assertThatThrownBy(() -> show("echo {\"a\": 1"))
                .isInstanceOfSatisfying(ParseException.class, e -> assertThat(e.position().column()).isEqualTo(6));
    }

    @Test
    void unterminatedListReportsOpeningColumn() {
        assertThatThrownBy(() -> show("x [1, 2"))
                .isInstanceOfSatisfying(ParseException.class, e -> assertThat(e.position().column()).isEqualTo(3));
    }

    @Test
    void nestingBeyondLimitFails() {
        var lexer = new Lexer(limits(2));
        assertThat(lexer.lex("echo [[1]]")).hasSize(3);
        assertThatThrownBy(() -> lexer.lex("echo [[[1]]]"))
                .isInstanceOf(ParseException.class).hasMessageContaining("nesting");
        assertThatThrownBy(() -> lexer.lex("echo $(a $(b $(c)))"))
                .isInstanceOf(ParseException.class).hasMessageContaining("nesting");
    }
}
