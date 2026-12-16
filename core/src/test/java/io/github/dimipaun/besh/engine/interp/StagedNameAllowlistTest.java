package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.*;
import org.junit.jupiter.api.Test;

import java.io.IOException;

class StagedNameAllowlistTest {
    Kit k = new Kit();

    static List<String> bad() {
        return List.of("", ".hidden", "-x", "../x", "a/b", "./users.csv", "a b", "x".repeat(129), "/dev/null", "näme");
    }

    @Test
    void contextStagedRejectsBadNamesBeforeTheStager() {
        List<String> rejected = new ArrayList<>();
        k.def("probe", (in, out, ctx, a) -> {
            for (String n : bad()) {
                try { ctx.staged().open(n); } catch (IllegalArgumentException | IOException e) { if (e instanceof IllegalArgumentException) rejected.add(n); }
                try { ctx.staged().create(n); } catch (IllegalArgumentException | IOException e) { /* counted below */ }
            }
            return 0;
        });
        k.run(p("probe"));
        assertThat(rejected).containsExactlyElementsOf(bad());
        assertThat(k.stagerCalls).isEmpty();
    }

    @Test
    void goodNamesReachTheStager() throws Exception {
        k.def("probe", (in, out, ctx, a) -> {
            try (var o = ctx.staged().create("ok.name_1-x")) { o.write('x'); } catch (IOException e) { return 1; }
            return 0;
        });
        assertThat(k.run(p("probe")).status()).isZero();
        assertThat(k.stagerCalls).containsExactly("create:ok.name_1-x");
    }

    @Test
    void badRedirectTargetsFailWithAPositionBeforeTheStager() {
        for (String n : List.of("../x", ".hidden", "-x", "a/b", "x".repeat(129))) {
            var r = k.run(p("echo", lit("x")), cmd("echo", List.of(out(n, false)), lit("y")));
            assertThat(r.status()).isNotZero();
        }
        assertThat(k.stagerCalls).isEmpty();
        assertThat(k.errs).allMatch(e -> e.matches("\\d+:\\d+: invalid staged object name"));
        assertThat(k.ran).doesNotContain("echo [y]");
    }

    @Test
    void plainRedirectWritesAUserScopedObjectAsNdjson() throws Exception {
        k.run(cmd("rec", List.of(out("res.ndjson", false)), lit("a")), p("echo", lit("done")));
        try (var in = k.real.open("alice", "res.ndjson")) {
            assertThat(new String(in.readAllBytes())).isEqualTo("{\"args\":[\"a\"]}\n");
        }
        assertThat(k.real.names("bob")).isEmpty();
        assertThat(k.lines).containsExactly("done");
    }

    @Test
    void textOutputIsWrittenThroughTheCodecToo() throws Exception {
        k.run(cmd("echo", List.of(out("t", false)), lit("hi")));
        try (var in = k.real.open("alice", "t")) {
            assertThat(new String(in.readAllBytes())).isEqualTo("{\"line\":\"hi\"}\n");
        }
    }

    @Test
    void atPathBecomesAValidStagedNameNeverThePath() throws Exception {
        String handle = k.upload("col\n1\n");
        List<Object> seen = new ArrayList<>();
        k.def("show", (in, out, ctx, a) -> {
            seen.addAll(ctx.rawArgs());
            try (var s = ctx.staged().open((String) a.get(0))) { out.print(new String(s.readAllBytes()).strip()); } catch (IOException e) { return 1; }
            return 0;
        });
        var r = k.run(Map.of(), Map.of("./users.csv", handle), Set.of(), p("show", path("./users.csv")));
        assertThat(r.status()).isZero();
        assertThat(k.lines).containsExactly("col\n1");
        assertThat((String) seen.get(0)).matches("[A-Za-z0-9._-]{1,128}").doesNotContain("users");
    }

    @Test
    void inputRedirectFeedsTheCommand() throws Exception {
        String handle = k.upload("l1\nl2\n");
        k.run(Map.of(), Map.of("./in.txt", handle), Set.of(), cmd("cat", List.of(in("./in.txt", true))));
        assertThat(k.records).extracting(Record::line).containsExactly("l1", "l2");
    }

    @Test
    void missingFileForAtPathIsAnError() {
        var r = k.run(p("echo", path("./nope")));
        assertThat(r.status()).isNotZero();
        assertThat(k.stagerCalls).isEmpty();
    }

    @Test
    void redirectOnAMiddleStageIsRefused() {
        var r = k.run(pipe(cmd("echo", List.of(out("x", false)), lit("a")), cmd("cat")));
        assertThat(r.status()).isNotZero();
        assertThat(k.stagerCalls).isEmpty();
    }
}
