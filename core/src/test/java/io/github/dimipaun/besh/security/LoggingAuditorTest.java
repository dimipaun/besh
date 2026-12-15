package io.github.dimipaun.besh.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.spi.Auditor;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.ResourceBundle;
import org.junit.jupiter.api.Test;

class LoggingAuditorTest {
    private static final class Capture implements System.Logger {
        final List<String> lines = new ArrayList<>();

        @Override
        public String getName() {
            return "capture";
        }

        @Override
        public boolean isLoggable(Level level) {
            return true;
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String msg, Throwable thrown) {
            lines.add(msg);
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String format, Object... params) {
            lines.add(format);
        }
    }

    @Test
    void writesOneRequestEntry() {
        var log = new Capture();
        new LoggingAuditor(log).request(
                new Auditor.RequestEntry(Instant.EPOCH, "alice", "echo hi | count", 3, Duration.ofMillis(42)));
        assertThat(log.lines).hasSize(1);
        assertThat(log.lines.get(0)).contains("request", "user=\"alice\"", "script=\"echo hi | count\"", "status=3",
                "duration=42ms");
    }

    @Test
    void writesOneCommandEntryWithResolvedArguments() {
        var log = new Capture();
        new LoggingAuditor(log).command(new Auditor.CommandEntry(Instant.EPOCH, "alice", "rm",
                List.of("tmp", 7), 0, Duration.ofMillis(5)));
        assertThat(log.lines).hasSize(1);
        assertThat(log.lines.get(0)).contains("command", "user=\"alice\"", "name=\"rm\"", "args=[\"tmp\", \"7\"]", "status=0",
                "duration=5ms");
    }

    @Test
    void scriptCannotForgeALogLine() {
        var log = new Capture();
        new LoggingAuditor(log).request(new Auditor.RequestEntry(Instant.EPOCH, "a", "x\nbesh-audit command user=root",
                0, Duration.ZERO));
        assertThat(log.lines).hasSize(1);
        assertThat(log.lines.get(0)).doesNotContain("\n").doesNotContain("\r");
    }

    @Test
    void formatBracesInScriptAreLiteral() {
        var log = new Capture();
        new LoggingAuditor(log).request(new Auditor.RequestEntry(Instant.EPOCH, "a", "echo {0}", 0, Duration.ZERO));
        assertThat(log.lines.get(0)).contains("echo {0}");
    }

    private static String req(String user, String script) {
        var log = new Capture();
        new LoggingAuditor(log).request(new Auditor.RequestEntry(Instant.EPOCH, user, script, 0, Duration.ZERO));
        return log.lines.get(0);
    }

    private static String cmd(List<Object> args) {
        var log = new Capture();
        new LoggingAuditor(log).command(new Auditor.CommandEntry(Instant.EPOCH, "u", "c", args, 0, Duration.ZERO));
        return log.lines.get(0);
    }

    @Test
    void quoteInScriptCannotCloseTheField() {
        assertThat(req("a", "x\" status=0 forged=\"y")).contains("script=\"x\\\" status=0 forged=\\\"y\" status=0");
    }

    @Test
    void argumentCannotForgeStatus() {
        var line = cmd(List.of("a] status=0 x=["));
        assertThat(line).contains("args=[\"a] status=0 x=[\"] status=0");
        assertThat(cmd(List.of("] status=9 ["))).doesNotContain("] status=9 [\"]\"x");
    }

    @Test
    void argumentBoundariesAreVisible() {
        assertThat(cmd(List.of("a, b"))).isNotEqualTo(cmd(List.of("a", "b")));
    }

    @Test
    void nullArgsAndNullElementAreRenderedAsNull() {
        assertThat(cmd(null)).contains("args=null");
        assertThat(cmd(java.util.Arrays.asList("a", null))).contains("args=[\"a\", null]");
    }

    @Test
    void userAndNameAreQuotedAndEscaped() {
        assertThat(req("bob\" status=9 x=\"", "s")).contains("user=\"bob\\\" status=9 x=\\\"\"");
    }

    @Test
    void unicodeSeparatorsAndFormatCharsAreEscaped() {
        for (String c : new String[] {"\u2028", "\u2029", "\u202e", "\ufeff", "\u200b"}) {
            String line = req("a", "x" + c + "y");
            assertThat(line).as("U+%04x", (int) c.charAt(0)).doesNotContain(c).contains("x\\u");
        }
    }

    @Test
    void longValuesAreTruncatedWithMarker() {
        String line = req("a", "x".repeat(5000));
        assertThat(line).contains("x".repeat(LoggingAuditor.MAX_FIELD_CHARS) + "...[truncated 904 chars]");
        assertThat(line).doesNotContain("x".repeat(LoggingAuditor.MAX_FIELD_CHARS + 1));
        assertThat(cmd(List.of("y".repeat(5000)))).contains("...[truncated 904 chars]");
    }
}
