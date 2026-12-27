package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.http.wire.ScriptRequest;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HeaderParserTest {
    private final HeaderParser parser = new HeaderParser(DefaultLimits.defaults());

    private ScriptRequest ok(String body) {
        return parser.parse(body.getBytes(StandardCharsets.UTF_8));
    }

    private void refused(String body, String error, Integer line) {
        assertThatThrownBy(() -> ok(body)).isInstanceOfSatisfying(Refusal.class, r -> {
            assertThat(r.status).isEqualTo(400);
            assertThat(r.body.get("error")).isEqualTo(error);
            assertThat(r.body.get("line")).isEqualTo(line);
            assertThat(r.body.get("where")).isEqualTo("header");
        });
    }

    @Test
    void fileNameWithEqualsAsJsonString() {
        ScriptRequest r = ok("File: \"my file=1.csv\"=https://host/stage/abc\n\ncat @\"my file=1.csv\"");
        assertThat(r.files()).isEqualTo(Map.of("my file=1.csv", "https://host/stage/abc"));
    }

    @Test
    void jsonStringFileNameWithEscapesAndNonAscii() {
        ScriptRequest r = ok("File: \"caf\\u00e9 \\\"x\\\"\"=/dev/null\n\n");
        assertThat(r.files()).containsOnlyKeys("café \"x\"");
    }

    @Test
    void unquotedPathWithSpaceOrNonAsciiOrLeadingQuoteIsRefused() {
        refused("File: my file=/dev/null\n\n", "invalid File path", 1);
        refused("File: café=/dev/null\n\n", "invalid File path", 1);
        refused("File: \"unterminated=/dev/null\n\n", "invalid File", 1);
        refused("File: \"a\"b=/dev/null\n\n", "invalid File", 1);
    }

    @Test
    void parsesEveryHeaderKind() {
        ScriptRequest r = ok("Var: limit=2\nSet: errexit nounset\nConfirm: tok\nRender: text\nFile: ./a=/dev/null\n\nusers");
        assertThat(r.vars()).isEqualTo(Map.of("limit", 2));
        assertThat(r.flags()).isEqualTo(Set.of("errexit", "nounset"));
        assertThat(r.confirmToken()).isEqualTo("tok");
        assertThat(r.renderText()).isTrue();
        assertThat(r.completeOffset()).isNull();
        assertThat(r.script()).isEqualTo("users");
    }

    @Test
    void detachIsItsOwnFieldAndNotAFlag() {
        ScriptRequest r = ok("Detach: true\nSet: errexit\n\nusers");
        assertThat(r.detach()).isTrue();
        assertThat(r.flags()).isEqualTo(Set.of("errexit"));
        assertThat(ok("\nusers").detach()).isFalse();
    }

    @Test
    void mixedLineEndsAndVerbatimValuesAndExactScript() {
        ScriptRequest r = ok("Var: s=\"a\"  \r\nSet: errexit\n\r\nline1\r\nline2\n");
        assertThat(r.vars()).isEqualTo(Map.of("s", "a"));
        assertThat(r.script()).isEqualTo("line1\r\nline2\n");
    }

    @Test
    void noHeadersNeedsTheBlankLine() {
        assertThat(ok("\nusers").script()).isEqualTo("users");
        refused("users", "missing blank line after the headers", null);
        refused("", "missing blank line after the headers", null);
        refused("Set: errexit\nusers", "missing blank line after the headers", null);
        refused("Set: errexit\nusers\n", "malformed header", 2);
    }

    @Test
    void spaceAfterColonIsRequired() {
        refused("Var:x=1\n\n", "malformed header", 1);
        refused("nocolon\n\n", "malformed header", 1);
    }

    @Test
    void namesAreCaseSensitiveAndUnknownIsRefusedWithoutEcho() {
        refused("var: x=1\n\n", "unknown header", 1);
        refused("Bogus: 1\n\n", "unknown header", 1);
    }

    @Test
    void bomAndInvalidUtf8() {
        refused("﻿\nusers", "body must not start with a byte-order mark", null);
        assertThatThrownBy(() -> parser.parse(new byte[] {'\n', (byte) 0xC3, 0x28}))
                .isInstanceOfSatisfying(Refusal.class, r -> assertThat(r.body.get("error")).isEqualTo("body is not valid UTF-8"));
    }

    @Test
    void duplicates() {
        refused("Set: errexit\nSet: nounset\n\n", "duplicate Set", 2);
        refused("Confirm: a\nConfirm: a\n\n", "duplicate Confirm", 2);
        refused("Render: text\nRender: text\n\n", "duplicate Render", 2);
        refused("Complete: 0\nComplete: 0\n\n", "duplicate Complete", 2);
        refused("File: ./a=/dev/null\nFile: ./a=/dev/null\n\n", "duplicate File: ./a", 2);
    }

    @Test
    void setRenderAndCompleteValues() {
        refused("Set: errexit bogus\n\n", "unknown Set flag", 1);
        refused("Set: \n\n", "unknown Set flag", 1);
        refused("Set: errexit  nounset\n\n", "unknown Set flag", 1);
        refused("Render: json\n\n", "invalid Render value", 1);
        refused("Complete: -1\n\nab", "invalid Complete offset", 1);
        refused("Complete: 3\n\nab", "invalid Complete offset", 1);
        refused("Complete: x\n\nab", "invalid Complete offset", 1);
        assertThat(ok("Complete: 2\n\nab").completeOffset()).isEqualTo(2);
    }

    @Test
    void completeOffsetBetweenSurrogatesIsRefused() {
        refused("Complete: 1\n\n😀", "invalid Complete offset", 1);
        assertThat(ok("Complete: 2\n\n😀").completeOffset()).isEqualTo(2);
    }

    @Test
    void tooManyHeadersAndTooLongScript() {
        HeaderParser small = new HeaderParser(DefaultLimits.builder().maxHeaderCount(2).maxScriptLength(5).build());
        assertThatThrownBy(() -> small.parse("Var: a=1\nVar: b=1\nVar: c=1\n\n".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOfSatisfying(Refusal.class, r -> {
                    assertThat(r.body.get("error")).isEqualTo("too many headers");
                    assertThat(r.body.get("line")).isEqualTo(3);
                });
        assertThatThrownBy(() -> small.parse("\nabcdef".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOfSatisfying(Refusal.class, r -> assertThat(r.body.get("where")).isEqualTo("script"));
        assertThat(small.parse("\nabcde".getBytes(StandardCharsets.UTF_8)).script()).isEqualTo("abcde");
    }
}
