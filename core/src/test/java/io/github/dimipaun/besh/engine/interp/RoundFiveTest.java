package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Round-5: uploads are read under the budget (a bounded line, a bounded parse), and the budget's accounting
 * mutations are pinned. Limits are small so a regression fails a named assertion, never the test JVM.
 */
@Timeout(60)
class RoundFiveTest {
    static final String TOO_BIG = "input line exceeds the size limit";
    static final long VAR = 64 * 1024;

    Kit k = new Kit();
    Budget budget;
    Interpreter.Result result;

    RoundFiveTest() {
        k.limits = DefaultLimits.builder().maxVariableBytes(VAR).build();
        k.def("recs", (in, out, ctx, a) -> { for (Record r = in.read(); r != null; r = in.read()) out.emit(r); return 0; });
        k.accepts.put("recs", InputKind.RECORDS);
    }

    private Interpreter.Result run(Interpreter in, Map<String, Object> vars, Map<String, String> files, Node... st) {
        in.budgetHook = b -> budget = b;
        return result = in.run(new Script(List.of(st), pos()), new Interpreter.Request("alice", vars, files, Set.of(),
                Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
    }

    private Interpreter.Result run(String content, Node... st) throws Exception {
        return run(k.interpreter(), Map.of(), Map.of("f", k.upload(content)), st);
    }

    private void clean() {
        assertThat(budget.corrupted).as("accounting never underflowed").isFalse();
        assertThat(budget.peak()).as("peak held bytes within the shared budget").isLessThanOrEqualTo(VAR);
        assertThat(budget.used()).as("every charge was released").isZero();
    }

    private void refusedWith(String message) {
        assertThat(result.status()).as("refused").isNotZero();
        assertThat(k.errs).as("the fixed error").anyMatch(e -> e.endsWith(": " + message));
        clean();
    }

    private static Node recsF() {
        return pipe(cmd("recs", List.of(in("f", true))));
    }

    private static Node textF() {
        return pipe(cmd("cat", List.of(in("f", true))));
    }

    // ---- 1: bounded reads ----

    @Test
    void anOversizeSingleLineIsRefused() throws Exception {
        run("{\"a\":\"" + "x".repeat((int) VAR * 3) + "\"}\n", recsF());
        refusedWith(TOO_BIG);
        assertThat(k.records).isEmpty();
    }

    @Test
    void anOversizeSingleTextLineIsRefused() throws Exception {
        run("x".repeat((int) VAR * 3) + "\n", textF());
        refusedWith(TOO_BIG);
        assertThat(k.records).isEmpty();
    }

    @Test
    void aTextLineAtTheBoundaryWorksAndOneMoreIsRefused() throws Exception {
        int fits = (int) VAR - 80; // a text record is its line plus 80 bytes
        run("x".repeat(fits) + "\n", textF());
        assertThat(result.status()).isZero();
        assertThat(k.records).hasSize(1);
        clean();
        k = new Kit();
        k.limits = DefaultLimits.builder().maxVariableBytes(VAR).build();
        run("x".repeat(fits + 1) + "\n", textF());
        refusedWith(TOO_BIG);
    }

    @Test
    void aManyTokenLineIsRefused() throws Exception {
        run("{\"a\":[" + "{},".repeat(9000) + "{}]}\n", recsF()); // 27 KB, but 18000 tokens against 4096
        refusedWith(TOO_BIG);
        assertThat(k.records).isEmpty();
    }

    @Test
    void aDeeplyNestedLineIsRefused() throws Exception {
        int d = k.limits.maxLiteralNestingDepth() + 8;
        run("[".repeat(d).replace("[", "{\"a\":") + "1" + "}".repeat(d) + "\n", recsF());
        refusedWith(TOO_BIG);
    }

    @Test
    void validLinesStillWorkAndKeepTheirTypes() throws Exception {
        run("{\"a\":1,\"b\":[true,null,2.5],\"c\":{\"d\":\"x\"}}\n\n{\"a\":2}\r\n", recsF());
        assertThat(result.status()).isZero();
        assertThat(k.records).hasSize(2);
        assertThat(k.records.get(0).fields()).containsEntry("a", 1).containsEntry("b", Arrays.asList(true, null, 2.5));
        assertThat(k.records.get(1).fields()).containsEntry("a", 2);
        clean();
    }

    @Test
    void invalidAndNonObjectLinesFailWithoutDetail() throws Exception {
        for (String bad : new String[] {"[1]", "null", "{\"a\":1}{", "{\"a\":1,\"a\":2}", "{\"a\":1E400}", "nope"}) {
            k = new Kit();
            k.limits = DefaultLimits.builder().maxVariableBytes(VAR).build();
            run(bad + "\n", recsF());
            assertThat(result.status()).as(bad).isNotZero();
            assertThat(k.errs).as(bad).hasSize(1);
            clean();
        }
    }

    /** Runs every stage of a pipeline at once, ignoring the feed (stages here are independent). */
    private final Executor parallel = (stages, out, pipefail) -> {
        Output so = new Output() {
            public synchronized boolean emit(Record r) { return out.emit(r); }
            public synchronized boolean print(String l) { return out.print(l); }
            public synchronized void err(String m) { out.err(m); }
        };
        Input none = new Input() {
            public Record read() { return null; }
            public String readLine() { return null; }
        };
        AtomicInteger st = new AtomicInteger();
        List<Thread> ts = new ArrayList<>();
        for (Executor.Stage s : stages) {
            Thread t = new Thread(() -> st.accumulateAndGet(s.command().run(none, so, s.context()), (x, y) -> x | y), "stage-" + ts.size());
            ts.add(t);
            t.start();
        }
        for (Thread t : ts) {
            try {
                t.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        return st.get();
    };

    private Interpreter parallelInterpreter() {
        k.def("blk", (in, out, ctx, a) -> ctx.runBlock((Block) a.get(0), Map.of(), out));
        return new Interpreter(k.registry, parallel, k.stager, k.authorizer, k.auditor, k.limits);
    }

    private static Node eight(Node inner) {
        Node[] els = new Node[8];
        for (int i = 0; i < 8; i++) {
            els[i] = cmd("blk", block(inner));
        }
        return pipe(els);
    }

    @Test
    void eightConcurrentStagesRefuseAnOversizeLineWithinTheBudget() throws Exception {
        String h = k.upload("{\"a\":\"" + "x".repeat((int) VAR * 3) + "\"}\n");
        Interpreter in = parallelInterpreter();
        // the first refusal kills the run (Session.dead): a block that has not yet got past its dead checks is
        // skipped, not refused. Hold each input reader at its first cancellation poll, which comes after every dead
        // check and right before the read, until all eight are there, so every one reads the line and refuses.
        Set<Thread> blockThreads = ConcurrentHashMap.newKeySet();
        Set<Thread> readers = ConcurrentHashMap.newKeySet();
        CountDownLatch all = new CountDownLatch(8);
        k.def("blk", (i, out, ctx, a) -> {
            blockThreads.add(Thread.currentThread());
            return ctx.runBlock((Block) a.get(0), Map.of(), out);
        });
        in.budgetHook = b -> budget = b;
        result = in.run(new Script(List.of(eight(recsF())), pos()), new Interpreter.Request("alice", Map.of(), Map.of("f", h), Set.of(),
                Instant.now().plus(Duration.ofMinutes(1)), () -> {
                    Thread t = Thread.currentThread();
                    if (t.getName().startsWith("stage") && !blockThreads.contains(t) && readers.add(t)) {
                        all.countDown();
                        try {
                            if (!all.await(20, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("readers did not all start");
                            }
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    return false;
                }), k.out);
        assertThat(readers).as("one input reader per stage").hasSize(8);
        assertThat(k.errs).as("every stage refused").filteredOn(e -> e.endsWith(TOO_BIG)).hasSize(8);
        clean();
    }

    @Test
    void eightConcurrentStagesReadValidLinesWithinTheBudget() throws Exception {
        String h = k.upload("{\"a\":\"" + "x".repeat(2000) + "\"}\n");
        run(parallelInterpreter(), Map.of(), Map.of("f", h), eight(recsF()));
        assertThat(result.status()).isZero();
        assertThat(k.records).hasSize(8);
        clean();
    }

    @Test
    void insideEachAnOversizeLineIsRefusedAndTheBudgetIsBalanced() throws Exception {
        k.def("each", (in, out, ctx, a) -> {
            int st = 0;
            for (Record r = in.read(); r != null; r = in.read()) st |= ctx.runBlock((Block) a.get(0), Map.of(), out);
            return st;
        });
        String h = k.upload("{\"a\":\"" + "x".repeat((int) VAR * 3) + "\"}\n");
        run(k.interpreter(), Map.of(), Map.of("f", h), pipe(cmd("rec", lit("1")), cmd("each", block(recsF()))));
        refusedWith(TOO_BIG);
    }

    // ---- 2: mutation survivors ----

    @Test
    void everyBlockRunChargesItsOwnCopyOfTheVariableMap() {
        int n = 40;
        Map<String, Object> vars = new LinkedHashMap<>();
        long stored = 0;
        for (int i = 0; i < n; i++) {
            vars.put("v" + i, "x");
            stored += Store.entry("v" + i, Expander.size("x", Long.MAX_VALUE, 8));
        }
        k.limits = DefaultLimits.builder().build();
        CyclicBarrier all = new CyclicBarrier(8);
        Interpreter in = parallelInterpreter();
        in.budgetHook = bd -> budget = bd;
        result = in.run(new Script(List.of(eight(set("w", lit("1")))), pos()), new Interpreter.Request("alice", vars, Map.of(), Set.of(),
                Instant.now().plus(Duration.ofMinutes(1)), () -> {
                    if (Thread.currentThread().getName().startsWith("stage")) { // block runs poll once per statement
                        try {
                            all.await(20, TimeUnit.SECONDS); // so all eight block runs are alive together
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    return false;
                }), k.out);
        assertThat(result.status()).isZero();
        long copy = (long) n * Expander.CONTAINER;
        // the variables, one stage snapshot, eight block handles and eight block runs, each a copy of the map
        assertThat(budget.peak()).as("the per-run copies were charged").isGreaterThanOrEqualTo(stored + 16 * copy);
        assertThat(budget.corrupted).isFalse();
        assertThat(budget.used()).isZero();
    }

    @Test
    void aDeadFlagSetBetweenStatementsStopsAScriptWithoutPipelines() {
        Interpreter in = k.interpreter();
        Session[] ses = new Session[1];
        in.sessionHook = s -> ses[0] = s;
        AtomicInteger polls = new AtomicInteger();
        var r = in.run(new Script(List.of(set("a", lit("1")), set("a", lit("2")), set("a", lit("3"))), pos()),
                new Interpreter.Request("alice", Map.of(), Map.of(), Set.of(), Instant.now().plus(Duration.ofMinutes(1)),
                        () -> {
                            if (polls.incrementAndGet() == 3) {
                                ses[0].dead = true; // after the second statement passed its dead check
                            }
                            return false;
                        }), k.out);
        assertThat(r.status()).as("a dead run ends with status 1").isEqualTo(1);
        assertThat(r.variables()).as("the third statement never ran").containsEntry("a", "2");
        assertThat(k.errs).as("and says nothing more").isEmpty();
    }

    @Test
    void aConcatenationIsChargedBeforeItIsAppended() {
        // 21 KB of 64 KB fits the logical bound, but the 40 KB charge of the second part does not fit the budget
        Map<String, Object> vars = Map.of("a", "x".repeat(20_000), "b", "y".repeat(20_000), "c", "z".repeat(1_000));
        Interpreter in = k.interpreter();
        var r = run(in, vars, Map.of(), set("d", dq(v("c"), v("a"), v("b"))));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).anyMatch(e -> e.contains("size limit"));
        assertThat(in.peakConcat.get()).as("a refused part was never appended").isLessThanOrEqualTo(1_000);
        clean();
    }

    // ---- 3: accounting errors never throw ----

    @Test
    void aReleaseBelowZeroIsClampedAndFlagged() {
        Budget b = new Budget(100);
        assertThat(b.tryCharge(5)).isTrue();
        b.release(5);
        assertThat(b.corrupted).isFalse();
        b.release(5); // a double release
        assertThat(b.corrupted).as("flagged, not thrown").isTrue();
        assertThat(b.used()).as("clamped").isZero();
    }

    @Test
    void anAccountingErrorEndsTheRunWithStatusOneAndAFixedMessage() {
        Interpreter in = k.interpreter();
        in.budgetHook = b -> budget = b;
        k.def("leak", (i, out, ctx, a) -> { budget.release(10); return 0; });
        var r = run(in, Map.of(), Map.of(), p("leak"), p("echo", lit("after")));
        assertThat(k.errs).anyMatch(e -> e.endsWith(": internal accounting error"));
        assertThat(r.status()).isEqualTo(1);
        assertThat(budget.used()).isZero();
    }

    // ---- 4: cosmetic ----

    @Test
    void dyingOfTheLoopBudgetInsideASubstitutionPrintsOneLine() {
        k.limits = DefaultLimits.builder().maxLoopIterations(3).build();
        Word items = word(new ListLiteral(java.util.stream.IntStream.range(0, 3).mapToObj(i -> lit("i" + i)).toList(), pos()));
        k.def("each", (in, out, ctx, a) -> 0);
        run(k.interpreter(), Map.of(), Map.of(), p("echo", subst(new For("i", List.of(items, items), script(p("true")), pos()))));
        assertThat(k.errs).as("one line, the first").hasSize(1).allMatch(e -> e.contains("iteration limit"));
    }
}
