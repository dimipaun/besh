package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.*;
import org.junit.jupiter.api.Test;

class DevNullDiscardTest {
    Kit k = new Kit();

    @Test
    void outputToDevNullIsDiscardedAndNeverReachesTheStager() {
        var r = k.run(Map.of(), Map.of("./out.log", "/dev/null"), Set.of(), cmd("rec", List.of(out("./out.log", true)), lit("a")));
        assertThat(r.status()).isZero();
        assertThat(k.ran).containsExactly("rec [a]");
        assertThat(k.records).isEmpty();
        assertThat(k.stagerCalls).isEmpty();
        assertThat(r.downloads()).isEmpty();
    }

    @Test
    void otherwiseAnAtPathOutputIsAStagedDownload() throws Exception {
        var r = k.run(Map.of(), Map.of(), Set.of(), cmd("rec", List.of(out("./out.log", true)), lit("a")));
        String name = r.downloads().get("./out.log");
        assertThat(name).matches("[A-Za-z0-9._-]{1,128}");
        try (var in = k.real.open("alice", name)) {
            assertThat(new String(in.readAllBytes())).isEqualTo("{\"args\":[\"a\"]}\n");
        }
    }

    @Test
    void asInputDevNullFailsClosed() {
        var r = k.run(Map.of(), Map.of("./in", "/dev/null"), Set.of(), p("echo", path("./in")));
        assertThat(r.status()).isNotZero();
        assertThat(k.ran).isEmpty();
        assertThat(k.stagerCalls).isEmpty();
        assertThat(k.errs).singleElement().asString().matches("\\d+:\\d+: .*unreadable object");
    }

    @Test
    void asInputRedirectDevNullFailsClosedToo() {
        var r = k.run(Map.of(), Map.of("./in", "/dev/null"), Set.of(), cmd("cat", List.of(in("./in", true))));
        assertThat(r.status()).isNotZero();
        assertThat(k.stagerCalls).isEmpty();
    }
}
