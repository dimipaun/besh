package io.github.dimipaun.besh.lang.lex;

import static io.github.dimipaun.besh.lang.lex.LexSupport.lex;
import static io.github.dimipaun.besh.lang.lex.LexSupport.show;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Unquoted CRLF and a lone CR are line ends (one NEWLINE token each); quoted content is byte-for-byte. */
class CrLineEndsTest {
    @Test
    void loneCrIsANewline() {
        assertThat(show("a\rb")).containsExactly("WORD:a", "NEWLINE:\n", "WORD:b");
        assertThat(show("a\r\nb")).containsExactly("WORD:a", "NEWLINE:\n", "WORD:b");
        assertThat(show("a\n\rb")).containsExactly("WORD:a", "NEWLINE:\n", "NEWLINE:\n", "WORD:b");
        assertThat(show("a \r b")).containsExactly("WORD:a", "NEWLINE:\n", "WORD:b");
    }

    @Test
    void aCommentEndsAtAnyLineEnd() {
        assertThat(show("a #c\rb")).containsExactly("WORD:a", "COMMENT:#c", "NEWLINE:\n", "WORD:b");
        assertThat(show("a #c\r\nb")).containsExactly("WORD:a", "COMMENT:#c", "NEWLINE:\n", "WORD:b");
    }

    @Test
    void aBackslashLoneCrContinuesTheLine() {
        assertThat(show("a \\\rb")).containsExactly("WORD:a", "WORD:b");
    }

    @Test
    void positionsCountEveryLineEndOnce() {
        assertThat(lex("a\rb").get(2).position().toString()).isEqualTo("2:1");
        assertThat(lex("a\r\nb\rc").get(4).position().toString()).isEqualTo("3:1");
    }

    @Test
    void quotedContentIsUntouched() {
        assertThat(show("echo \"a\rb\"")).containsExactly("WORD:echo", "DOUBLE_QUOTED:\"a\rb\"");
        assertThat(show("echo 'a\r\nb'")).containsExactly("WORD:echo", "SINGLE_QUOTED:'a\r\nb'");
    }

    @Test
    void aBackslashLineEndInsideQuotesIsOneTokenAndCountsTheLineOnce() {
        for (String eol : new String[] {"\n", "\r\n", "\r"}) {
            assertThat(show("echo \"a\\" + eol + "b\"")).containsExactly("WORD:echo", "DOUBLE_QUOTED:\"a\\" + eol + "b\"");
            assertThat(lex("\"a\\" + eol + "b\" c").get(1).position().toString()).isEqualTo("2:4");
        }
    }
}
