package io.github.dimipaun.besh.lang.lex;

import static io.github.dimipaun.besh.lang.lex.LexSupport.show;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LexerCommentTest {
    @Test
    void hashInsideQuotesIsLiteral() {
        assertThat(show("echo \"a # b\" 'c # d'")).containsExactly(
                "WORD:echo", "DOUBLE_QUOTED:\"a # b\"", "SINGLE_QUOTED:'c # d'");
    }

    @Test
    void hashAtWordStartIsComment() {
        assertThat(show("echo hi # note\nls")).containsExactly(
                "WORD:echo", "WORD:hi", "COMMENT:# note", "NEWLINE:\n", "WORD:ls");
    }

    @Test
    void hashInsideWordIsNotComment() {
        assertThat(show("echo a#b")).containsExactly("WORD:echo", "WORD:a#b");
    }

    @Test
    void hashInsideLiteralIsNotComment() {
        assertThat(show("echo {\"a\": \"#x\"}")).containsExactly("WORD:echo", "RECORD_LITERAL:{\"a\": \"#x\"}");
        assertThat(show("echo [\"#x\", 1]")).containsExactly("WORD:echo", "LIST_LITERAL:[\"#x\", 1]");
    }
}
