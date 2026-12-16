package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Every command driven through the real registry and PicocliAdapter, so binding failures cannot hide. */
class RealAdapterTest {
    private static final Map<String, String> STAGED = Map.of("users.csv", "a\nb\n");

    private static Fakes.Result real(String name, List<Object> args, List<Record> in) {
        return Fakes.runReal(name, args, STAGED, in);
    }

    @Test
    void echoBindsStringsRecordsAndOptionLookingValues() {
        for (Object a : List.of("hi", "-x", "@/etc/passwd", "--")) {
            assertThat(real("echo", List.of(a), List.of()).records).as(a.toString()).containsExactly(Record.text((String) a));
        }
        assertThat(real("echo", List.of(Map.of("a", 1)), List.of()).records).containsExactly(Record.of("a", 1));
        assertThat(real("echo", List.of(List.of(Map.of("n", 1), Map.of("n", 2))), List.of()).records)
                .containsExactly(Record.of("n", 1), Record.of("n", 2));
        assertThat(real("echo", List.of("-n", "--help", "x"), List.of()).records).hasSize(3);
    }

    @Test
    void catBindsWithAndWithoutDoubleDash() {
        // cat names never start with '-', so '--' is only needed to refuse such a name cleanly rather than as an option
        assertThat(real("cat", List.of("users.csv"), List.of()).lines()).containsExactly("a", "b");
        assertThat(real("cat", List.of("--", "users.csv"), List.of()).lines()).containsExactly("a", "b");
    }

    @Test
    void splitBindsAndNeedsDoubleDashForOptionLookingText() {
        assertThat(real("split", List.of("a b"), List.of()).lines()).containsExactly("a", "b");
        assertThat(real("split", List.of(":", "a:b"), List.of()).lines()).containsExactly("a", "b");
        assertThat(real("split", List.of("--", "-x y"), List.of()).lines()).containsExactly("-x", "y");
    }

    @Test
    void t2rR2tDescribeBind() {
        assertThat(real("t2r", List.of("--csv", "--header"), Fakes.text("n,v", "a,1")).records)
                .containsExactly(Record.of("n", "a", "v", "1"));
        assertThat(real("r2t", List.of("--csv"), List.of(Record.of("n", "a"))).lines()).containsExactly("n", "a");
        assertThat(real("describe", List.of(), List.of(Record.of("n", "a"))).records).hasSize(1);
    }
}
