package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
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
        for (String p : List.of("/etc/passwd", "../x", "./users.csv", ".hidden", "-x", "a/b")) {
            var r = cat(p);
            assertThat(r.status).as(p).isEqualTo(1);
            assertThat(r.records).isEmpty();
            assertThat(r.errors.get(0)).contains("not a staged object");
        }
    }

    @Test
    void missingObjectFails() {
        assertThat(cat("nope.csv").status).isEqualTo(1);
    }
}
