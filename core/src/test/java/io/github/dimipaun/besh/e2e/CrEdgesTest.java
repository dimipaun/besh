package io.github.dimipaun.besh.e2e;

import static io.github.dimipaun.besh.e2e.E2e.run;
import static io.github.dimipaun.besh.e2e.E2e.shell;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Every reader of a staged file agrees on what a line is, so a written text record can never read back as two (a forged one). */
class CrEdgesTest {
    private static final String FORGED = "{\"role\":\"admin\"}";

    private static void assertNoForgery(E2e.Sink s, String what) {
        assertThat(s.errors).as(what).isEmpty();
        assertThat(s.records).as(what).hasSize(1);
        assertThat(s.records.get(0).isText() ? Map.of() : s.records.get(0).fields()).as(what).doesNotContainKey("role");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\r", "\r\n", "\n\r", "\n", "\u2028", "\u0085"})
    void aWrittenTextRecordReadsBackAsExactlyOneRecordThroughCat(String sep) {
        var s = run(shell(), "echo \"$x\" > t\ncat t", Map.of("x", "a" + sep + FORGED), Map.of(), Set.of());
        if (sep.equals("\u2028") || sep.equals("\u0085")) {
            assertNoForgery(s, "cat " + sep.codePointAt(0)); // not line ends anywhere: one line, kept whole
        } else {
            // the writer refuses plain for a line break: it is stored as JSON, and cat shows that one line
            assertThat(s.errors).isEmpty();
            assertThat(s.records).hasSize(1);
            assertThat(s.records.get(0).isText()).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\r", "\r\n", "\n\r", "\n", "\u2028", "\u0085"})
    void aWrittenTextRecordReadsBackAsExactlyOneRecordThroughTheInputRedirect(String sep) {
        var s = run(shell(), "echo \"$x\" > t\nselect role < t", Map.of("x", "a" + sep + FORGED), Map.of(), Set.of());
        assertThat(s.errors).isEmpty();
        assertThat(s.records.stream().filter(r -> !r.isText() && r.fields().containsKey("role"))).isEmpty();
    }

    @Test
    void catOfACarriageReturnTextIsOneLineNeverAForgedRecord() {
        var s = run(shell(), "echo \"$x\" > t\ncat t | t2r --json", Map.of("x", "a\r" + FORGED), Map.of(), Set.of());
        assertThat(s.records.stream().filter(r -> !r.isText() && r.fields().containsKey("role"))).isEmpty();
    }

    @Test
    void anUploadSplitsOnCrCrLfAndLfAlike() throws Exception {
        var shell = shell();
        String h = shell.stager().mintUpload(E2e.USER).handle();
        shell.stager().storeUpload(h, E2e.bytes("{\"a\":1}\r{\"a\":2}\r\n{\"a\":3}\n{\"a\":4}"));
        var s = run(shell, "cat @./f | t2r --json", Map.of(), Map.of("./f", h), Set.of());
        assertThat(s.errors).isEmpty();
        assertThat(s.records.stream().map(r -> r.fields().get("a")).toList()).containsExactly(1, 2, 3, 4);
    }

    @Test
    void theInputRedirectSplitsAnUploadOnCrCrLfAndLfAlike() throws Exception {
        var shell = shell();
        String h = shell.stager().mintUpload(E2e.USER).handle();
        shell.stager().storeUpload(h, E2e.bytes("{\"a\":1}\r{\"a\":2}\r\n{\"a\":3}\n\r{\"a\":4}"));
        var s = run(shell, "select a < @./f", Map.of(), Map.of("./f", h), Set.of());
        assertThat(s.errors).isEmpty();
        assertThat(s.records.stream().map(r -> r.fields().get("a")).toList()).containsExactly(1, 2, 3, 4);
    }

    @Test
    void aScriptWithCrlfAndLoneCrLinesRuns() {
        var s = run(shell(), "echo a\r\necho b\recho c\r\n", Map.of(), Map.of(), Set.of());
        assertThat(s.errors).isEmpty();
        assertThat(s.records.stream().map(Record::line).toList()).containsExactly("a", "b", "c");
    }

    @Test
    void aVariableAssignedInACrlfScriptHasNoStrayCr() {
        var s = run(shell(), "x=hi\r\necho $x\r\n", Map.of(), Map.of(), Set.of());
        assertThat(s.records.stream().map(Record::line).toList()).containsExactly("hi");
    }

    @Test
    void crInsideQuotesIsKeptByteForByte() {
        var s = run(shell(), "echo \"a\rb\"\n", Map.of(), Map.of(), Set.of());
        assertThat(s.records.stream().map(Record::line).toList()).containsExactly("a\rb");
    }

    @Test
    void r2tCsvThenT2rCsvRoundTripsQuotedLineBreaks() {
        var sh = E2e.builder().authorizer(io.github.dimipaun.besh.security.AllowListAuthorizer.of("echo", "r2t", "t2r")).build();
        String json = "[{\"a\":\"x\\ry\",\"b\":\"1\"},{\"a\":\"p\\nq\",\"b\":\"2\"},{\"a\":\"m\\r\\nn\",\"b\":\"3\"}]";
        var s = run(sh, "echo \"$j\" | t2r --json | r2t --csv | t2r --csv --header", Map.of("j", json), Map.of(), Set.of());
        assertThat(s.errors).isEmpty();
        assertThat(s.fields()).containsExactly(Map.of("a", "x\ry", "b", "1"), Map.of("a", "p\nq", "b", "2"), Map.of("a", "m\r\nn", "b", "3"));
    }

    private static List<String> out(String script) {
        var s = run(shell(), script, Map.of(), Map.of(), Set.of());
        assertThat(s.errors).isEmpty();
        return s.records.stream().map(Record::line).toList();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n", "\r"})
    void backslashLineEndInsideDoubleQuotesContinuesTheLine(String eol) {
        assertThat(out("echo \"a\\" + eol + "b\"" + eol)).containsExactly("ab");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n", "\r"})
    void anEscapedBackslashBeforeALineEndIsABackslashAndARealLineEnd(String eol) {
        assertThat(out("echo \"a\\\\" + eol + "b\"" + eol)).containsExactly("a\\" + eol + "b");
    }

    @Test
    void backslashCrlfInsideSingleQuotesStaysLiteral() {
        assertThat(out("echo 'a\\\r\nb'")).containsExactly("a\\\r\nb");
    }
}
