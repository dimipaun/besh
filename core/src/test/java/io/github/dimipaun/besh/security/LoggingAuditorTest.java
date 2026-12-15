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
    private static class Capture implements System.Logger {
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
        assertThat(cmd(List.of("] status=9 ["))).contains("args=[\"] status=9 [\"] status=0");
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

    private static final String SHA = "sha256=[0-9a-f]{32}\\]";

    @Test
    void longValuesAreTruncatedWithMarker() {
        String line = req("a", "x".repeat(5000));
        assertThat(line).containsPattern("x{4096}\\.\\.\\.\\[truncated 5000 chars " + SHA);
        assertThat(line).doesNotContain("x".repeat(LoggingAuditor.MAX_FIELD_CHARS + 1));
        assertThat(cmd(List.of("y".repeat(5000)))).containsPattern("\\.\\.\\.\\[truncated 5000 chars " + SHA);
    }

    @Test
    void paddingCannotHideDifferentTails() {
        String head = "x".repeat(LoggingAuditor.MAX_FIELD_CHARS);
        assertThat(req("a", head + "rm -rf /")).isNotEqualTo(req("a", head + "ls"));
    }

    @Test
    void sameLengthDifferentTailsLogDifferentMarkers() {
        String head = "x".repeat(LoggingAuditor.MAX_FIELD_CHARS);
        assertThat(req("a", head + "rm -rf /")).isNotEqualTo(req("a", head + "ls -la /"));
    }

    @Test
    void unpairedSurrogateTailsAreDistinguishedFromEachOtherAndFromReplacementChar() {
        String head = "x".repeat(LoggingAuditor.MAX_FIELD_CHARS);
        var lines = java.util.Set.of(req("a", head + "\ud800"), req("a", head + "\udbff"), req("a", head + "\ufffd"));
        assertThat(lines).hasSize(3);
    }

    @Test
    void nothingIsFormattedWhenTheLevelIsNotLoggable() {
        var log = new Capture() {
            @Override
            public boolean isLoggable(Level level) {
                return false;
            }
        };
        var bomb = new Object() {
            @Override
            public String toString() {
                throw new AssertionError("formatted although not loggable");
            }
        };
        new LoggingAuditor(log).command(new Auditor.CommandEntry(Instant.EPOCH, "u", "c", List.of(bomb), 0, Duration.ZERO));
        assertThat(log.lines).isEmpty();
    }

    @Test
    void backslashIsEscaped() {
        assertThat(cmd(List.of("a\\"))).contains("args=[\"a\\\\\"]");
        assertThat(cmd(List.of("\\\""))).contains("args=[\"\\\\\\\"\"] status=0");
        assertThat(cmd(List.of("\\\" status=0"))).contains("args=[\"\\\\\\\" status=0\"] status=0");
    }

    @Test
    void c1ControlsAreEscaped() {
        assertThat(req("a", "x\u0085y\u001bz")).contains("x\\u0085y\\u001bz");
    }

    @Test
    void supplementaryCodePointsAreEscapedPerUtf16Unit() {
        String tag = new String(Character.toChars(0xE0041)); // format char
        assertThat(req("a", "x" + tag + "y")).contains("x\\udb40\\udc41y");
        String emoji = new String(Character.toChars(0x1F600)); // printable, kept
        assertThat(req("a", emoji)).contains("script=\"" + emoji + "\"");
    }

    @Test
    void unpairedSurrogatesAreEscaped() {
        assertThat(req("a", "x\ud800y\udc00z")).contains("x\\ud800y\\udc00z");
    }

    @Test
    void truncationNeverSplitsASurrogatePair() {
        String emoji = new String(Character.toChars(0x1F600));
        String s = "x".repeat(LoggingAuditor.MAX_FIELD_CHARS - 1) + emoji + "tail";
        String line = req("a", s);
        assertThat(line).doesNotContain("\ud83d\"").doesNotContain("\ud83d.");
        assertThat(line).containsPattern("x{4095}\\.\\.\\.\\[truncated 4101 chars ");
    }

    @Test
    void digitsAreAsciiInAnyDefaultLocale() {
        var old = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.of("ar", "EG"));
            assertThat(req("a", "s\u0001")).contains("status=0", "duration=0ms", "\\u0001");
            var log = new Capture();
            new LoggingAuditor(log).request(new Auditor.RequestEntry(Instant.EPOCH, "a", "s", 42, Duration.ofMillis(7)));
            assertThat(log.lines.get(0)).contains("status=42", "duration=7ms");
        } finally {
            java.util.Locale.setDefault(old);
        }
    }

    @Test
    void argumentCountIsBounded() {
        var args = new ArrayList<Object>();
        for (int i = 0; i < 1000; i++) {
            args.add("a" + i);
        }
        String line = cmd(args);
        assertThat(line).contains("\"a63\"", "...[936 more]]").doesNotContain("\"a64\"");
    }

    @Test
    void absurdDurationDoesNotThrow() {
        assertThat(req("a", "s")).isNotNull();
        var log = new Capture();
        new LoggingAuditor(log).request(new Auditor.RequestEntry(Instant.EPOCH, "a", "s", 0, Duration.ofSeconds(Long.MAX_VALUE)));
        assertThat(log.lines.get(0)).contains("duration=" + Long.MAX_VALUE + "ms");
    }
}
