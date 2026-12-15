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
        assertThat(log.lines.get(0)).contains("request", "user=alice", "script=\"echo hi | count\"", "status=3",
                "duration=42ms");
    }

    @Test
    void writesOneCommandEntryWithResolvedArguments() {
        var log = new Capture();
        new LoggingAuditor(log).command(new Auditor.CommandEntry(Instant.EPOCH, "alice", "rm",
                List.of("tmp", 7), 0, Duration.ofMillis(5)));
        assertThat(log.lines).hasSize(1);
        assertThat(log.lines.get(0)).contains("command", "user=alice", "name=rm", "args=[tmp, 7]", "status=0",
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
}
