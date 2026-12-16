package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Round-2 findings: running size bounds (they OOM or time out when they regress), whole-store budget, JSON scalars. */
@Timeout(30)
class RoundTwoTest {
    Kit k = new Kit();

    private static Word many(int n, WordPart one) {
        WordPart[] ps = new WordPart[n];
        Arrays.fill(ps, one);
        return word(ps);
    }

    private static Word listOf(Word... items) {
        return word(new ListLiteral(List.of(items), pos()));
    }

    private static Word rec(String key, Word value) {
        return word(new RecordLiteral(List.of(new Entry(dq(l(key)), value, pos())), pos()));
    }

    private void limit(long bytes) {
        k.limits = DefaultLimits.builder().maxVariableBytes(bytes).build();
    }

    private static Node[] doubling(String var, String seed, int times) {
        List<Node> st = new ArrayList<>(List.of(set(var, lit(seed))));
        for (int i = 0; i < times; i++) {
            st.add(set(var, word(v(var), v(var))));
        }
        return st.toArray(new Node[0]);
    }

    private void failsFatally(Interpreter.Result r) {
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).anyMatch(e -> e.contains("size limit"));
    }

    // ---- 1: bound while building ----
    @Test
    void manyFreshCopiesAsArgumentsStopEarly() {
        limit(64 * 1024);
        List<Node> st = new ArrayList<>(List.of(doubling("a", "x", 15))); // 32 KB
        st.add(p("echo", many(1, v("a")), word(v("a"), l("x")))); // warm
        k.lines.clear(); k.errs.clear();
        Word[] args = new Word[100_000]; // 3 GB if built: OOM when the running bound regresses
        Arrays.fill(args, word(v("a"), l("x")));
        st.set(st.size() - 1, p("echo", args));
        failsFatally(k.run(st.toArray(new Node[0])));
        assertThat(k.lines).isEmpty();
    }

    @Test
    void manyFreshCopiesInAListLiteralStopEarly() {
        limit(64 * 1024);
        List<Node> st = new ArrayList<>(List.of(doubling("a", "x", 15)));
        Word[] items = new Word[100_000];
        Arrays.fill(items, word(v("a"), l("x")));
        st.add(set("b", listOf(items)));
        failsFatally(k.run(st.toArray(new Node[0])));
    }

    @Test
    void manyFreshCopiesInARecordStopEarly() {
        limit(64 * 1024);
        List<Node> st = new ArrayList<>(List.of(doubling("a", "x", 15)));
        List<Entry> es = new ArrayList<>();
        for (int i = 0; i < 100_000; i++) {
            es.add(new Entry(lit("k" + i), word(v("a"), l("x")), pos()));
        }
        st.add(set("b", word(new RecordLiteral(es, pos()))));
        failsFatally(k.run(st.toArray(new Node[0])));
    }

    @Test
    void spreadFanOutOfEmptyStringsStopsEarly() {
        limit(64 * 1024);
        List<Node> st = new ArrayList<>(List.of(set("l", listOf(lit(""), lit("")))));
        for (int i = 0; i < 14; i++) {
            st.add(set("l", listOf(spread("l"), spread("l"))));
        }
        Word[] args = new Word[100_000];
        Arrays.fill(args, spread("l"));
        st.add(p("true", args));
        failsFatally(k.run(st.toArray(new Node[0])));
        assertThat(k.ran).isEmpty();
    }

    @Test
    void spreadFanOutInAListLiteralStopsEarly() {
        limit(64 * 1024);
        List<Node> st = new ArrayList<>(List.of(set("l", listOf(lit(""), lit("")))));
        for (int i = 0; i < 14; i++) {
            st.add(set("l", listOf(spread("l"), spread("l"))));
        }
        Word[] items = new Word[100_000];
        Arrays.fill(items, spread("l"));
        st.add(set("m", listOf(items)));
        failsFatally(k.run(st.toArray(new Node[0])));
    }

    @Test
    void concatStopsInsideTheLoop() {
        limit(64 * 1024);
        List<Node> st = new ArrayList<>(List.of(doubling("a", "x", 14))); // 16 KB
        st.add(set("b", many(140_000, v("a")))); // 2.2 GB if materialized: over a StringBuilder's limit
        failsFatally(k.run(st.toArray(new Node[0])));
    }

    // ---- 2: the whole store is one budget ----
    @Test
    void manyVariablesShareOneBudget() {
        limit(64 * 1024);
        List<Node> st = new ArrayList<>(List.of(doubling("a", "x", 13))); // 8 KB
        for (int i = 0; i < 1000; i++) {
            st.add(set("v" + i, word(v("a"), v("a"))));
        }
        var r = k.run(st.toArray(new Node[0]));
        failsFatally(r);
        assertThat(r.variables().size()).isLessThan(10);
    }

    @Test
    void commandSubstitutionResultsCountToo() {
        limit(64 * 1024);
        k.def("big", (in, out, ctx, a) -> { out.print("y".repeat(8000)); return 0; });
        List<Node> st = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            st.add(set("v" + i, subst(p("big"))));
        }
        var r = k.run(st.toArray(new Node[0]));
        failsFatally(r);
        assertThat(r.variables().size()).isLessThan(10);
    }

    @Test
    void overwritingReleasesTheBudget() {
        limit(64 * 1024);
        List<Node> st = new ArrayList<>(List.of(set("x", lit("x".repeat(20_000))), set("y", lit("y".repeat(15_000)))));
        List<Node> body = List.of(set("a", var("x")), set("a", var("y")));
        for (int i = 0; i < 10_000; i++) {
            st.addAll(body);
        }
        var r = k.run(st.toArray(new Node[0]));
        assertThat(r.status()).isZero();
        assertThat(k.errs).isEmpty();
    }

    @Test
    void requestVariablesCountAtStart() {
        limit(1000);
        var r = k.run(Map.of("big", "x".repeat(900)), Set.of(), set("small", lit("y".repeat(200))));
        failsFatally(r);
        assertThat(r.variables()).doesNotContainKey("small");
    }

    @Test
    void aFailedAssignmentLeavesTheStoreUnchanged() {
        limit(1000);
        var r = k.run(set("a", lit("x".repeat(400))), set("b", lit("y".repeat(400))), set("a", word(v("b"), v("b"), v("b"))), p("echo", lit("after")));
        failsFatally(r);
        assertThat(r.variables().get("a")).isEqualTo("x".repeat(400));
        assertThat(k.lines).isEmpty();
    }

    @Test
    void blocksAreCountedAtTheirSnapshotSize() {
        limit(1000);
        var r = k.run(set("a", lit("x".repeat(400))), set("b", block(p("echo", lit("hi")))), set("c", block(p("echo", lit("hi")))));
        failsFatally(r);
    }

    // ---- 3: JSON scalars in literals ----
    private Map<String, Object> fields(Interpreter.Result r, String var) {
        return castMap(r.variables().get(var));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object o) {
        return o instanceof io.github.dimipaun.besh.api.Record rc ? rc.fields() : (Map<String, Object>) o;
    }

    @Test
    void unquotedScalarsInARecordAreTyped() {
        var r = k.run(set("r", word(new RecordLiteral(List.of(
                new Entry(dq(l("age")), lit("30"), pos()), new Entry(dq(l("pi")), lit("-1.5e2"), pos()),
                new Entry(dq(l("ok")), lit("true"), pos()), new Entry(dq(l("no")), lit("false"), pos()),
                new Entry(dq(l("n")), lit("null"), pos()), new Entry(dq(l("s")), dq(l("30")), pos()),
                new Entry(dq(l("t")), sq("true"), pos()), new Entry(dq(l("big")), lit("12345678901"), pos()),
                new Entry(dq(l("huge")), lit("123456789012345678901234567890"), pos())), pos()))));
        Map<String, Object> m = fields(r, "r");
        assertThat(m.get("age")).isEqualTo(30);
        assertThat(m.get("pi")).isEqualTo(-150.0);
        assertThat(m.get("ok")).isEqualTo(true);
        assertThat(m.get("no")).isEqualTo(false);
        assertThat(m).containsEntry("n", null);
        assertThat(m.get("s")).isEqualTo("30");
        assertThat(m.get("t")).isEqualTo("true");
        assertThat(m.get("big")).isEqualTo(12345678901L);
        assertThat(m.get("huge")).isEqualTo(new BigInteger("123456789012345678901234567890"));
    }

    @Test
    void unquotedScalarsInAListAreTyped() {
        var r = k.run(set("l", listOf(lit("1"), lit("2.5"), lit("true"), lit("null"), dq(l("1")))));
        assertThat(new ArrayList<Object>((List<?>) r.variables().get("l"))).isEqualTo(Arrays.<Object>asList(1, 2.5, true, null, "1"));
    }

    @Test
    void aCommandWordStaysAString() {
        k.run(p("echo", lit("30")));
        assertThat(k.ran).containsExactly("echo [30]");
    }

    @Test
    void hugeNumbersAreRefused() {
        var r = k.run(set("l", listOf(lit("1e999999"))), p("echo", lit("after")));
        assertThat(r.status()).isNotZero();
        assertThat(k.lines).isEmpty();
        assertThat(k.errs).anyMatch(e -> e.contains("number"));
        k.errs.clear();
        r = k.run(set("l", listOf(lit("9".repeat(10_000)))), p("echo", lit("after")));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).anyMatch(e -> e.contains("number"));
        assertThat(k.lines).isEmpty();
    }

    // ---- 3b: depth units ----
    @Test
    void elifChainAndNestedIfsRun() {
        Node tail = p("echo", lit("deep"));
        Script orElse = script(tail);
        for (int i = 0; i < 15; i++) {
            orElse = script(new If(p("false"), script(p("echo", lit("no"))), orElse, pos()));
        }
        var r = k.run(orElse);
        assertThat(r.status()).isZero();
        assertThat(k.lines).containsExactly("deep");
        k.lines.clear();
        Script nested = script(tail);
        for (int i = 0; i < 16; i++) {
            nested = script(new If(p("true"), nested, null, pos()));
        }
        assertThat(k.run(nested).status()).isZero();
        assertThat(k.lines).containsExactly("deep");
    }

    @Test
    void elifDoesNotConsumeDepth() {
        // a chain of 150 elifs is deeper than any nesting the cap allows if each consumed a level (cap is 192, nested ifs share it)
        Script orElse = script(p("echo", lit("deep")));
        for (int i = 0; i < 400; i++) {
            orElse = script(new If(p("false"), script(p("echo", lit("no"))), orElse, pos()));
        }
        var r = k.run(orElse);
        assertThat(r.status()).isZero();
        assertThat(k.errs).isEmpty();
    }

    // ---- 4: follow-ups ----
    @Test
    void valueNestingIsBounded() {
        List<Node> st = new ArrayList<>(List.of(set("d", lit("x"))));
        for (int i = 0; i < 200_000; i++) {
            st.add(set("d", listOf(var("d"))));
        }
        var r = k.run(st.toArray(new Node[0]));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).anyMatch(e -> e.contains("nested too deeply"));
    }

    @Test
    void aFailedCreateIsNotADownload() {
        var failing = new io.github.dimipaun.besh.spi.FileStager() {
            public Target mintUpload(String u) { return k.stager.mintUpload(u); }
            public Target mintDownload(String u, String n) { return k.stager.mintDownload(u, n); }
            public boolean validate(String u, Direction d, String h) { return k.stager.validate(u, d, h); }
            public java.io.InputStream openForReading(String u, String h) throws java.io.IOException { return k.stager.openForReading(u, h); }
            public java.io.OutputStream createForWriting(String u, String n) throws java.io.IOException { throw new java.io.IOException("full"); }
            public java.io.InputStream open(String u, String n) throws java.io.IOException { return k.stager.open(u, n); }
            public List<String> names(String u) { return k.stager.names(u); }
            public void storeUpload(String h, java.io.InputStream b) throws java.io.IOException { k.stager.storeUpload(h, b); }
            public java.io.InputStream openDownload(String h) throws java.io.IOException { return k.stager.openDownload(h); }
        };
        var r = new Interpreter(k.registry, k.executor, failing, k.authorizer, k.auditor, k.limits).run(
                script(pipe(cmd("echo", List.of(out("a", true)), lit("1")))),
                new Interpreter.Request("alice", Map.of(), Map.of(), Set.of(), Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        assertThat(k.errs).anyMatch(e -> e.contains("cannot create"));
        assertThat(r.downloads()).isEmpty();
    }

    @Test
    void aSecondInputRedirectIsRejected() {
        var r = k.run(Map.of(), Map.of("a", "h", "b", "h"), Set.of(),
                pipe(cmd("cat", List.of(in("a", true), in("b", true)))));
        assertThat(r.status()).isNotZero();
        assertThat(k.ran).isEmpty();
        assertThat(k.errs).anyMatch(e -> e.contains("input redirect"));
    }

    @Test
    void anExecutorRuntimeExceptionIsAFixedFailure() {
        Interpreter it = new Interpreter(k.registry, (stages, o, pf) -> { throw new IllegalStateException("secret-detail"); },
                k.stager, k.authorizer, k.auditor, k.limits);
        var r = it.run(script(pipe(cmd("echo", List.of(out("o", false)), lit("a")))),
                new Interpreter.Request("alice", Map.of(), Map.of(), Set.of(), Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        assertThat(r.status()).isEqualTo(1);
        assertThat(String.join("|", k.errs)).doesNotContain("secret-detail").contains("failed");
    }

    @Test
    void hostCommandsSeeUnmodifiableLists() {
        List<Object> seen = new ArrayList<>();
        k.def("peek", (in, out, ctx, a) -> { seen.add(a.get(0)); return 0; });
        k.run(set("l", listOf(lit("a"))), p("peek", var("l")));
        @SuppressWarnings("unchecked") List<Object> l = (List<Object>) seen.get(0);
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class, () -> l.add("x"));
    }
}
