package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CatTest {
    private static Fakes.Result cat(String name) {
        return Fakes.run(new Cat(), List.of("--", name), List.of(), Map.of("users.csv", "a\nb\n"), List.of());
    }

    @Test
    void emitsStagedLines() {
        assertThat(cat("users.csv").records).containsExactly(Record.text("a"), Record.text("b"));
    }

    @Test
    void serverPathRefused() {
        for (String p : List.of("/etc/passwd", "../x", "./users.csv", ".hidden", "-x", "a/b", "@/etc/passwd", "a\nb: forged")) {
            var r = cat(p);
            assertThat(r.status).as(p).isEqualTo(1);
            assertThat(r.records).isEmpty();
            assertThat(r.errors).containsExactly("cat: argument is not a staged object name");
        }
    }

    @Test
    void missingObjectFails() {
        assertThat(cat("nope.csv").status).isEqualTo(1);
    }

    @Test
    void atArgumentNeverReadsAFile(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var secret = dir.resolve("secret");
        java.nio.file.Files.writeString(secret, "MARKER-7f3a\n");
        var arg = "@" + secret;
        var all = new ArrayList<String>();
        for (var cmd : List.<io.github.dimipaun.besh.api.ShellCommand>of(new Cat(), new Split())) {
            var r = Fakes.run(cmd, List.of(arg), List.of(), Map.of(), List.of());
            all.addAll(r.errors);
            all.addAll(r.lines());
        }
        assertThat(String.join("\n", all)).doesNotContain("MARKER-7f3a");
    }

    @Test
    void cancelStopsWith124() {
        var r = Fakes.run(new Cat(), List.of("users.csv"), List.of(), Map.of("users.csv", "a\nb\n"), List.of(),
                java.time.Instant.MAX, () -> true, 1000);
        assertThat(r.status).isEqualTo(124);
    }

    @Test
    void midReadFailureIsNotReportedAsMissing() {
        var r = Fakes.run(new Cat(), List.of("bad"), List.of(), Map.of("bad", Fakes.FAIL_MID_READ), List.of());
        assertThat(r.status).isEqualTo(1);
        assertThat(r.errors).containsExactly("cat: read error");
    }

    @Test
    void lineOverTheBoundFailsCleanly() {
        var r = Fakes.runBounded(new Cat(), List.of("f"), Map.of("f", "ok\n" + "x".repeat(11) + "\n"), List.of(), 10);
        assertThat(r.lines()).containsExactly("ok");
        assertThat(r.status).isEqualTo(1);
        assertThat(r.errors).containsExactly("cat: line exceeds the size limit");
    }

    @Test
    void lineEndingsAreLfCrLfAndCr() {
        var r = Fakes.run(new Cat(), List.of("f"), List.of(), Map.of("f", "a\r\nb\rc\n\nd"), List.of());
        assertThat(r.lines()).containsExactly("a", "b", "c", "", "d");
    }

    @Test
    void aCrThenABraceLineIsTwoLinesNotOne() {
        var r = Fakes.run(new Cat(), List.of("f"), List.of(), Map.of("f", "a\r{\"role\":\"admin\"}\n"), List.of());
        assertThat(r.lines()).containsExactly("a", "{\"role\":\"admin\"}");
    }
}
