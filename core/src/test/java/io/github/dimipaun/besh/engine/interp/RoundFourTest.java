package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Round-4: ONE session-wide {@link Budget}. Limits are small so a regression fails a named assertion, never the
 * test JVM; every test also checks that the budget's peak stayed within the limit and ended at zero.
 */
@Timeout(60)
class RoundFourTest {
    Kit k = new Kit();
    Budget budget;
    long var;

    private void limits(long bytes) {
        var = bytes;
        k.limits = DefaultLimits.builder().maxVariableBytes(bytes).build();
    }

    private Interpreter.Result run(Map<String, Object> vars, Map<String, String> files, Node... st) {
        Interpreter in = k.interpreter();
        in.budgetHook = b -> budget = b;
        return in.run(new Script(List.of(st), pos()), new Interpreter.Request("alice", vars, files, Set.of(),
                Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
    }

    /** Runs with {@code @f} = {@code lines} lines of {@code width} characters. */
    private Interpreter.Result runF(int lines, int width, Node... st) throws Exception {
        String h = k.upload(("x".repeat(width) + "\n").repeat(lines));
        return run(Map.of(), Map.of("f", h), st);
    }

    private void refused(Interpreter.Result r) {
        assertThat(r.status()).as("the doomed work is refused").isNotZero();
        assertThat(k.errs).as("a size error").anyMatch(e -> e.contains("size limit") || e.contains("capture limit"));
        assertThat(budget.peak()).as("peak held bytes within the shared budget").isLessThanOrEqualTo(var);
        assertThat(budget.used()).as("every charge was released").isZero();
        assertThat(budget.corrupted).as("accounting never underflowed").isFalse();
    }

    /** The shared budget refused a source that is not itself over the maximum: the pipeline failed (fixed text from the executor; the fake one says "command failed"), the statement went on. */
    private void refusedByBudget(Interpreter.Result r) {
        assertThat(r.status()).as("a capture cut by the budget ends the script").isNotZero();
        assertThat(k.errs).as("the refused pipeline reported once").filteredOn(e -> e.endsWith("command failed")).hasSize(1);
        assertThat(budget.peak()).as("peak held bytes within the shared budget").isLessThanOrEqualTo(var);
        assertThat(budget.used()).as("every charge was released").isZero();
        assertThat(budget.corrupted).as("accounting never underflowed").isFalse();
    }

    private static Node catf() {
        return pipe(cmd("cat", List.of(in("f", true))));
    }

    private static Word cap() {
        return subst(catf());
    }

    private void defEach() {
        k.def("each", (in, out, ctx, a) -> {
            int st = 0;
            for (Record r = in.read(); r != null; r = in.read()) {
                st |= ctx.runBlock((Block) a.get(0), Map.of("it", String.valueOf(r.isText() ? r.line() : "r")), out);
            }
            return st;
        });
    }

    private void defHead() {
        k.def("head", (in, out, ctx, a) -> {
            int n = Integer.parseInt(String.valueOf(a.get(0)));
            for (Record r = in.read(); r != null && n-- > 0; r = in.read()) {
                out.emit(r);
            }
            return 0;
        });
    }

    // ---- 1: for items ----

    @Test
    void forItemsAreChargedAndHeldForTheLoop() throws Exception {
        limits(64 * 1024);
        Word[] items = new Word[300];
        Arrays.fill(items, cap()); // 300 captures of 40 KB
        refused(runF(1, 40_000, new For("x", List.of(items), script(p("true")), pos())));
        assertThat(k.ran).as("the loop body never ran").noneMatch(r -> r.startsWith("true"));
    }

    @Test
    void nestedForsOverCapturesStayInBudget() throws Exception {
        limits(64 * 1024);
        Node body = p("true");
        for (int i = 0; i < 30; i++) {
            body = new For("x" + i, List.of(cap()), script(body), pos());
        }
        refused(runF(200, 40, body)); // one level is ~27 KB, three do not fit
    }

    @Test
    void aForOverOneCaptureStillRuns() throws Exception {
        limits(64 * 1024);
        var r = runF(20, 40, new For("x", List.of(cap()), script(p("true")), pos()));
        assertThat(r.status()).isZero();
        assertThat(k.ran).filteredOn(x -> x.startsWith("true")).hasSize(20);
        assertThat(budget.used()).isZero();
    }

    // ---- 2: each blocks draw on the same pool ----

    private Word level(int n) { // $(cat @f; echo a | each { v=<level n-1> })
        if (n == 0) {
            return cap();
        }
        return subst(catf(), pipe(cmd("echo", lit("a")), cmd("each", block(set("v", level(n - 1))))));
    }

    @Test
    void eachBlocksNestedFifteenDeepShareTheBudget() throws Exception {
        limits(16 * 1024);
        defEach();
        refused(runF(10, 80, set("v", level(15)))); // ~2 KB a level: 15 levels do not fit, each alone does
    }

    @Test
    void siblingEachBlocksInSiblingStagesShareTheBudget() throws Exception {
        limits(16 * 1024);
        defEach();
        refused(runF(40, 80, pipe(cmd("echo", level(1)), cmd("true", level(1)))));
    }

    // ---- 3: variable-map copies ----

    private List<Node> vars(int n, Node... more) {
        List<Node> st = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            st.add(set("abc" + i, lit("")));
        }
        st.addAll(Arrays.asList(more));
        return st;
    }

    private static Word nest(int n) {
        return n == 0 ? lit("a") : subst(pipe(cmd("echo", lit("a")), cmd("head", lit("1")), cmd("head", lit("1"), nest(n - 1))));
    }

    @Test
    void nestedSubstitutionsChargeTheirVariableMapCopies() {
        limits(64 * 1024);
        defHead();
        List<Node> st = vars(200, set("x", nest(6)));
        var r = run(Map.of(), Map.of(), st.toArray(new Node[0]));
        refused(r); // each level copies 200 variables twice (child map, stage snapshot)
    }

    @Test
    void aShallowSubstitutionOverManyVariablesStillRuns() {
        limits(64 * 1024);
        defHead();
        var r = run(Map.of(), Map.of(), vars(200, set("x", nest(1))).toArray(new Node[0]));
        assertThat(r.status()).isZero();
        assertThat(budget.used()).isZero();
    }

    @Test
    void stagesShareOneSnapshotPerStoreVersion() {
        List<Object> seen = new ArrayList<>();
        k.def("who", (in, out, ctx, a) -> { seen.add(ctx.variables()); return 0; });
        k.run(set("a", lit("1")), pipe(cmd("who"), cmd("who"), cmd("who")), p("who"), set("a", lit("2")), p("who"));
        assertThat(seen).hasSize(5);
        assertThat(seen.get(1)).as("stages of a pipeline share the copy").isSameAs(seen.get(0));
        assertThat(seen.get(2)).isSameAs(seen.get(0));
        assertThat(seen.get(3)).as("no assignment in between: still the same version").isSameAs(seen.get(0));
        assertThat(seen.get(4)).as("an assignment made a new version").isNotSameAs(seen.get(0));
        assertThat(((Map<?, ?>) seen.get(4)).get("a")).isEqualTo("2");
        assertThat(((Map<?, ?>) seen.get(0)).get("a")).as("the old snapshot is not mutated").isEqualTo("1");
    }

    // ---- 4: numbers ----

    @Test
    void bigNumbersAreChargedByTheirDigits() {
        int digits = Expander.size(new BigInteger("9".repeat(999)), Long.MAX_VALUE, 8) > 0 ? 999 : 0;
        assertThat(Expander.size(new BigInteger("9".repeat(digits)), 1 << 20, 8)).as("999-digit integer (~470 B physical)").isGreaterThanOrEqualTo(400);
        assertThat(Expander.size(new BigDecimal("9".repeat(digits) + ".5"), 1 << 20, 8)).as("999-digit decimal").isGreaterThanOrEqualTo(400);
        assertThat(Expander.size(7, 1 << 20, 8)).as("a small number stays flat").isEqualTo(Expander.ELEMENT);
    }

    @Test
    void manyBigRequestNumbersAreRefused() {
        limits(2000);
        Map<String, Object> in = new LinkedHashMap<>();
        for (int i = 0; i < 5; i++) {
            in.put("n" + i, new BigInteger("9".repeat(999)));
        }
        var r = run(in, Map.of(), p("true"));
        assertThat(r.status()).isEqualTo(1);
        assertThat(k.errs).anyMatch(e -> e.contains("size limit"));
        assertThat(k.ran).isEmpty();
    }

    // ---- 5: a pipeline source is held across the stages ----

    @Test
    void aPipelineSourceStaysChargedAcrossTheStages() throws Exception {
        limits(64 * 1024);
        WordPart src = new CommandSubstitution(new Script(List.of(catf()), pos()), pos());
        refusedByBudget(runF(2, 25_000, pipe(src, cmd("cat"), cmd("true", cap())))); // 50 KB held + 50 KB
    }

    // ---- 6: each is fatal when the loop budget runs out ----

    @Test
    void runningOutOfLoopBudgetInsideEachEndsTheRunWithTheFirstErrorOnly() {
        k.limits = DefaultLimits.builder().maxLoopIterations(3).build();
        defEach();
        var r = k.run(pipe(cmd("echo", lit("a"), lit("b"), lit("c"), lit("d"), lit("e"), lit("f"), lit("g")),
                cmd("each", block(p("true")))), p("echo", lit("after")));
        assertThat(r.status()).isEqualTo(1);
        assertThat(k.errs).as("one error, not one per remaining record").filteredOn(e -> e.contains("iteration limit")).hasSize(1);
        assertThat(k.ran).filteredOn(x -> x.startsWith("true")).as("blocks that ran").hasSize(3);
        assertThat(k.lines).as("the script stopped").doesNotContain("after");
    }

    // ---- the smaller charge sites, each pinned in combination with a held capture or store ----

    @Test
    void aForOverAStoredListChargesItsItemList() {
        Word items = word(new ListLiteral(java.util.stream.IntStream.range(0, 2000).mapToObj(i -> lit("ab")).toList(), pos()));
        limits(80 * 1024); // the list is ~68 KB in the store; its 2000-slot item list is 32 KB more
        refused(run(Map.of(), Map.of(), set("l", items), new For("x", List.of(var("l")), script(p("true")), pos())));
        assertThat(k.ran).as("the loop body never ran").noneMatch(r -> r.startsWith("true"));
        k.errs.clear();
        limits(120 * 1024);
        assertThat(run(Map.of(), Map.of(), set("l", items), new For("x", List.of(var("l")), script(p("true")), pos())).status()).isZero();
    }

    @Test
    void aSubstitutionChargesItsCopyOfTheVariableMapEvenWithoutACommand() {
        limits(64 * 1024);
        Word w = lit("a");
        for (int i = 0; i < 6; i++) {
            w = subst(set("y", w)); // no stage anywhere: only the child's map copy is allocated
        }
        refused(run(Map.of(), Map.of(), vars(200, set("x", w)).toArray(new Node[0])));
    }

    @Test
    void aBlockArgumentChargesItsSnapshotOfTheVariableMap() throws Exception {
        limits(64 * 1024);
        List<Node> st = vars(200, pipe(cmd("echo", cap()), cmd("true", block(p("true")), block(p("true")))));
        String h = k.upload("x".repeat(25_000) + "\n");
        refused(run(Map.of(), Map.of("f", h), st.toArray(new Node[0]))); // 25 KB held, then two 12.8 KB map copies
    }

    @Test
    void argumentSlotsAreChargedNotOnlyTheirContents() throws Exception {
        limits(64 * 1024);
        Word[] many = new Word[1000];
        Arrays.fill(many, lit("w"));
        refused(runF(1, 50_000, pipe(cmd("echo", cap()), cmd("true", many)))); // 50 KB held + 1000 slots of 16 B
    }

    @Test
    void aConcatenationChargesItsBuilderAndItsResult() throws Exception {
        limits(64 * 1024);
        refused(runF(1, 30_000, set("x", cap()), p("echo", dq(v("x"), v("x"))))); // 30 KB held, 60 KB built twice over
    }

    // ---- 7: the old mutation survivors ----

    @Test
    void anOuterCaptureAndTheInnerOneShareTheBudget() throws Exception {
        limits(64 * 1024);
        refusedByBudget(runF(1, 40_000, set("x", subst(catf(), p("echo", cap())))));
    }

    @Test
    void twoCapturesOfOneStatementShareTheBudgetAcrossStages() throws Exception {
        limits(64 * 1024);
        refusedByBudget(runF(1, 40_000, pipe(cmd("echo", cap()), cmd("grep", cap()))));
        assertThat(k.ran).noneMatch(r -> r.startsWith("grep"));
    }

    @Test
    void anOverwrittenContainerIsNotRetainedByTheIdentityCache() {
        Budget b = new Budget(1 << 20);
        Store s = new Store(b);
        List<Object> big = List.of("a", "b");
        assertThat(s.put("x", big, Expander.size(big, 1 << 20, 8), 0)).isTrue();
        assertThat(s.retained()).isEqualTo(1);
        assertThat(s.put("x", "plain", Expander.size("plain", 1 << 20, 8), 0)).isTrue();
        assertThat(s.retained()).as("the old container was dropped").isZero();
    }

    @Test
    void storeTotalEqualsTheRecomputedSumAndTheBudgetCharge() {
        Random rnd = new Random(7);
        Budget b = new Budget(1 << 20);
        Store s = new Store(b);
        for (int i = 0; i < 500; i++) {
            Object v = switch (rnd.nextInt(4)) {
                case 0 -> "s".repeat(rnd.nextInt(50));
                case 1 -> List.of("a".repeat(rnd.nextInt(20)), 3);
                case 2 -> Record.of("k", "v".repeat(rnd.nextInt(20)));
                default -> new BigInteger("9".repeat(1 + rnd.nextInt(300)));
            };
            long size = Expander.size(v, 1 << 20, 8);
            assertThat(s.put("v" + rnd.nextInt(20), v, size, 0)).isTrue();
            assertThat(s.used).as("logical total after put " + i).isEqualTo(s.recomputed(8));
            assertThat(b.used()).as("budget equals what the store holds").isEqualTo(s.charged()).isEqualTo(s.used);
        }
        s.close();
        assertThat(b.used()).isZero();
    }

    @Test
    void aChildStoreChargesOnlyWhatItOwns() {
        Budget b = new Budget(1 << 20);
        Store s = new Store(b);
        s.put("x", "hello", Expander.size("hello", 1 << 20, 8), 0);
        long parent = b.used();
        Store c = s.copy();
        c.put("x", "hi", Expander.size("hi", 1 << 20, 8), 0); // overwrites an inherited entry
        assertThat(b.used()).as("the inherited entry stays charged by its owner").isEqualTo(parent + Store.entry("x", Expander.size("hi", 1 << 20, 8)));
        c.close();
        assertThat(b.used()).isEqualTo(parent);
    }

    @Test
    void concurrentChargesNeverExceedTheLimit() throws Exception {
        Budget b = new Budget(10_000);
        AtomicInteger granted = new AtomicInteger();
        List<Thread> ts = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            Thread th = new Thread(() -> {
                for (int i = 0; i < 1000; i++) {
                    if (b.tryCharge(10)) {
                        granted.incrementAndGet();
                    }
                }
            });
            ts.add(th);
            th.start();
        }
        for (Thread th : ts) {
            th.join();
        }
        assertThat(granted.get()).as("exactly the limit's worth was granted").isEqualTo(1000);
        assertThat(b.used()).isEqualTo(10_000);
        assertThat(b.peak()).isLessThanOrEqualTo(10_000);
    }

    // ---- 8: over-limit request variables ----

    @Test
    void overLimitRequestVariablesAreReturnedUnchanged() {
        limits(100);
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("big", "x".repeat(500));
        in.put("n", null);
        var r = run(in, Map.of(), p("true"));
        assertThat(r.status()).isEqualTo(1);
        assertThat(r.variables()).as("the client keeps what it sent").isEqualTo(in);
        assertThat(k.ran).isEmpty();
    }

    @Test
    void overLimitRequestVariablesThatCannotFitTheEndEventAreDropped() {
        k.limits = DefaultLimits.builder().maxVariableBytes(100).maxOutputBytes(200).build();
        var r = run(Map.of("big", "x".repeat(500)), Map.of(), p("true"));
        assertThat(r.status()).isEqualTo(1);
        assertThat(r.variables()).isEmpty();
    }

    // ---- 9: the self-check ----

    private static final String[] NAMES = {"a", "b", "c"};

    private Word words(Random r, int d) {
        return switch (r.nextInt(d < 3 ? 8 : 4)) {
            case 0 -> lit("w" + r.nextInt(100));
            case 1 -> var(NAMES[r.nextInt(3)]);
            case 2 -> dq(v(NAMES[r.nextInt(3)]), l("-".repeat(r.nextInt(300))), v(NAMES[r.nextInt(3)]));
            case 3 -> r.nextBoolean() ? cap() : lit("x".repeat(r.nextInt(2000)));
            case 4 -> subst(stmt(r, d + 1));
            case 5 -> word(new ListLiteral(List.of(lit("1"), var(NAMES[r.nextInt(3)]), cap()), pos()));
            case 6 -> word(new RecordLiteral(List.of(new Entry(lit("k"), var(NAMES[r.nextInt(3)]), pos())), pos()));
            default -> block(stmt(r, d + 1));
        };
    }

    private Node stmt(Random r, int d) {
        int c = r.nextInt(d > 4 ? 3 : 10);
        Word w = words(r, d);
        return switch (c) {
            case 0 -> set(NAMES[r.nextInt(3)], w);
            case 1 -> p("echo", w, words(r, d));
            case 2 -> p("true");
            case 3 -> pipe(cmd("echo", w, lit("q")), cmd("cat"), cmd("each", block(stmt(r, d + 1))));
            case 4 -> new For("i", List.of(w, cap()), script(stmt(r, d + 1)), pos());
            case 5 -> new If(p("true"), script(stmt(r, d + 1)), script(stmt(r, d + 1)), pos());
            case 6 -> and(stmt(r, d + 1), stmt(r, d + 1));
            case 7 -> or(p("false"), stmt(r, d + 1));
            case 8 -> pipe(cmd("cat", List.of(in("f", true))), cmd("head", lit("3")), cmd("cat"));
            default -> seq(stmt(r, d + 1), stmt(r, d + 1));
        };
    }

    @Test
    void randomScriptsNeverLeakACharge() throws Exception {
        defEach();
        defHead();
        Random r = new Random(20260101);
        int ok = 0, failed = 0, cancelled = 0;
        for (int i = 0; i < 400; i++) {
            limits(new long[] {512, 4096, 32 * 1024, 1 << 20}[r.nextInt(4)]);
            k.errs.clear();
            k.lines.clear();
            List<Node> st = new ArrayList<>();
            for (int j = 0, n = 1 + r.nextInt(5); j < n; j++) {
                st.add(stmt(r, 0));
            }
            boolean cancel = i % 7 == 0;
            AtomicInteger polls = new AtomicInteger();
            int after = 3 + r.nextInt(30);
            k.real = new io.github.dimipaun.besh.staging.InMemoryFileStager(new byte[32], k.limits, "http://x",
                    Duration.ofMinutes(5), java.time.Clock.systemUTC()); // a fresh stager: the per-user object cap is not under test
            String h = k.upload(("y".repeat(1 + r.nextInt(100)) + "\n").repeat(r.nextInt(40)));
            Interpreter in = k.interpreter();
            in.budgetHook = b -> budget = b;
            var res = in.run(new Script(st, pos()), new Interpreter.Request("alice", Map.of("a", "init"), Map.of("f", h), Set.of(),
                    Instant.now().plus(Duration.ofMinutes(1)), () -> cancel && polls.incrementAndGet() > after), k.out);
            assertThat(budget.corrupted).as("run " + i + ": no underflow").isFalse();
            assertThat(budget.used()).as("run " + i + ": no leaked charge (status " + res.status() + ")").isZero();
            assertThat(budget.peak()).as("run " + i + ": never above the limit").isLessThanOrEqualTo(var);
            if (res.status() == 0) {
                ok++;
            } else if (res.status() == 124) {
                cancelled++;
            } else {
                failed++;
            }
        }
        assertThat(ok).as("successful runs").isGreaterThan(20);
        assertThat(failed).as("failed runs").isGreaterThan(20);
        assertThat(cancelled).as("cancelled runs").isGreaterThan(5);
    }
}
