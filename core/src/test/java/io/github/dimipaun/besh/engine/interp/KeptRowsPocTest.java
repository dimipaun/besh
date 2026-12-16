package io.github.dimipaun.besh.engine.interp;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.ShellCommand;
import picocli.CommandLine.Command;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.engine.exec.VirtualThreadExecutor;
import io.github.dimipaun.besh.engine.registry.DefaultCommandRegistry;
import io.github.dimipaun.besh.lang.parse.ScriptParser;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.toolbox.convert.Echo;
import io.github.dimipaun.besh.toolbox.filter.Count;
import io.github.dimipaun.besh.toolbox.filter.Group;
import io.github.dimipaun.besh.toolbox.filter.Head;
import io.github.dimipaun.besh.toolbox.filter.Select;
import io.github.dimipaun.besh.toolbox.filter.Sort;
import io.github.dimipaun.besh.toolbox.filter.Tail;
import io.github.dimipaun.besh.toolbox.filter.Uniq;
import io.github.dimipaun.besh.toolbox.logic.Each;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

/**
 * Round-7: the rows a pipe queues or a command keeps are charged to the session budget. Real toolbox commands, the
 * real {@link VirtualThreadExecutor} and small limits, so a regression fails a named assertion, never the JVM.
 */
@Timeout(value = 60, threadMode = ThreadMode.SEPARATE_THREAD)
class KeptRowsPocTest {
    static final long VAR = 64 * 1024;
    static final String FIXED = "command failed: size limit exceeded (memory budget)";
    static final String TOO_BIG = "input line exceeds the size limit";

    /** Holds nearly the whole budget, then drains its input: the source is the stage that gets refused. */
    @Command(name = "hog")
    @Accepts(InputKind.ANY) @Emits(OutputKind.ANY)
    public static final class Hog implements ShellCommand {
        public int run(Input in, Output out, Context ctx) {
            while (ctx.charge(16)) { /* take whatever is free */ }
            for (Record r; (r = in.read()) != null;) { // each row read frees some budget: take it back at once
                while (ctx.charge(16)) { /* again */ }
            }
            return 0;
        }
    }

    /** Reads one record, then fails the way sort does when refused: the stage after the source fails first. */
    @Command(name = "kaboom")
    @Accepts(InputKind.ANY) @Emits(OutputKind.ANY)
    public static final class Kaboom implements ShellCommand {
        public int run(Input in, Output out, Context ctx) {
            in.read();
            throw new io.github.dimipaun.besh.util.SizeBudgetExceeded();
        }
    }

    /** Holds nearly the whole budget and emits a record the pipe behind it cannot be charged for. */
    @Command(name = "fat")
    @Accepts(InputKind.ANY) @Emits(OutputKind.ANY)
    public static final class Fat implements ShellCommand {
        public int run(Input in, Output out, Context ctx) {
            in.read();
            while (ctx.charge(100)) { /* take whatever is left */ }
            out.emit(Record.of("p", "x".repeat(5000)));
            while (in.read() != null) { /* drain */ }
            return 0;
        }
    }

    final Kit k = new Kit();
    Budget budget;

    private Interpreter interpreter(long var, java.util.function.Consumer<Budget> hook) {
        k.limits = DefaultLimits.builder().maxVariableBytes(var).build();
        k.real = new io.github.dimipaun.besh.staging.InMemoryFileStager(new byte[32], k.limits, "http://x",
                Duration.ofMinutes(5), java.time.Clock.systemUTC());
        DefaultCommandRegistry reg = new DefaultCommandRegistry();
        for (var c : List.of(Select.class, Sort.class, Tail.class, Count.class, Group.class, Uniq.class, Head.class,
                Each.class, Echo.class, Hog.class, Kaboom.class, Fat.class)) {
            reg.register(c);
        }
        Interpreter in = new Interpreter(reg, new VirtualThreadExecutor(), k.stager, k.authorizer, k.auditor, k.limits);
        in.budgetHook = hook;
        return in;
    }

    private Interpreter.Result run(String script, String file, long var) throws Exception {
        Interpreter in = interpreter(var, b -> budget = b);
        String h = k.upload(file);
        return in.run(new ScriptParser(k.limits).parse(script), new Interpreter.Request("alice", Map.of(), Map.of("f", h),
                Set.of(), Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
    }

    /** {@code n} lines like {@code {"a":[{},{},...]}} of about 1 KB each; each costs ~27 KB of logical size. */
    static String bigRows(int n) {
        String row = "{\"a\":[" + "{},".repeat(339) + "{}]}\n";
        return row.repeat(n);
    }

    private void endedWithSizeError(Interpreter.Result r) {
        endedWithSizeError(r, 1);
    }

    /** One fixed error line per refused pipeline, nothing else. */
    private void endedWithSizeError(Interpreter.Result r, int pipelines) {
        assertThat(r.status()).as("status").isEqualTo(1);
        assertThat(k.errs).as("one fixed error line per refused pipeline").hasSize(pipelines).containsOnly(FIXED);
        assertThat(budget.peak()).as("peak within the limit").isLessThanOrEqualTo(VAR);
        assertThat(budget.used()).as("back to baseline").isZero();
        assertThat(budget.corrupted).as("accounting never underflowed").isFalse();
    }

    @Test
    void sortOfBigRowsEndsWithTheSizeErrorNotAnOutOfMemory() throws Exception {
        endedWithSizeError(run("select a < @f | sort | count", bigRows(300), VAR));
    }

    @Test
    void tailOfBigRowsEndsWithTheSizeError() throws Exception {
        endedWithSizeError(run("select a < @f | tail -n 10000 | count", bigRows(300), VAR));
    }

    @Test
    void groupAndUniqOfBigDistinctKeysEndWithTheSizeError() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 100; i++) sb.append("{\"k\":\"").append(i).append("x".repeat(3000)).append("\"}\n");
        endedWithSizeError(run("select k < @f | group k | count", sb.toString(), VAR));
        k.errs.clear();
        endedWithSizeError(run("select k < @f | uniq k | count", sb.toString(), VAR));
    }

    @Test
    void eachBlocksRunningTheSortPoCEndWithTheSizeError() throws Exception {
        endedWithSizeError(run("echo a b c d e f | each { select a < @f | sort | count }", bigRows(300), VAR), 6);
    }

    @Test
    void fourConcurrentSessionsEachEndWithTheSizeErrorAndTheirOwnBudgetAtBaseline() throws Exception {
        String file = bigRows(300);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<String>> fs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                int n = i;
                fs.add(pool.submit(() -> {
                    Kit kk = new Kit();
                    kk.limits = DefaultLimits.builder().maxVariableBytes(VAR).build();
                    kk.real = new io.github.dimipaun.besh.staging.InMemoryFileStager(new byte[32], kk.limits, "http://x",
                            Duration.ofMinutes(5), java.time.Clock.systemUTC());
                    DefaultCommandRegistry reg = new DefaultCommandRegistry();
                    for (var c : List.of(Select.class, Sort.class, Tail.class, Count.class)) reg.register(c);
                    Interpreter in = new Interpreter(reg, new VirtualThreadExecutor(), kk.stager, kk.authorizer, kk.auditor, kk.limits);
                    AtomicReference<Budget> b = new AtomicReference<>();
                    in.budgetHook = b::set;
                    String h = kk.upload(file);
                    var r = in.run(new ScriptParser(kk.limits).parse(n % 2 == 0 ? "select a < @f | sort | count" : "select a < @f | tail -n 10000 | count"),
                            new Interpreter.Request("alice", Map.of(), Map.of("f", h), Set.of(), Instant.now().plus(Duration.ofMinutes(1)), () -> false), kk.out);
                    boolean ok = r.status() == 1 && kk.errs.equals(List.of(FIXED))
                            && b.get().peak() <= VAR && b.get().used() == 0 && !b.get().corrupted;
                    return ok ? "ok" : "session " + n + " status=" + r.status() + " errs=" + kk.errs + " peak=" + b.get().peak() + " used=" + b.get().used();
                }));
            }
            for (Future<String> f : fs) assertThat(f.get()).isEqualTo("ok");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aStreamingFileLargerThanTheBudgetStillWorksThroughCount() throws Exception {
        var r = run("select a < @f | count", bigRows(3000), 4 * VAR); // ~81 MB of logical size through a 256 KB budget
        assertThat(r.status()).as("status, errors " + k.errs).isZero();
        assertThat(k.errs).isEmpty();
        assertThat(k.records).as("every row was counted").extracting(x -> x.fields().get("count")).containsExactly(3000L);
        assertThat(budget.peak()).isLessThanOrEqualTo(4 * VAR);
        assertThat(budget.used()).isZero();
        assertThat(budget.corrupted).isFalse();
    }

    @Test
    void handoffFromTheSourceToThePipeDoesNotChargeARowTwice() throws Exception {
        // each row costs ~25 KB (and its line another 25 KB while parsed): twice at once would be over 64 KB
        String row = "{\"a\":\"" + "y".repeat(25_000) + "\"}\n";
        for (String script : List.of("count < @f", "select a < @f | count")) { // the text path, then the record path
            k.records.clear();
            k.errs.clear();
            var r = run(script, row.repeat(8), VAR);
            assertThat(r.status()).as(script + ": status, errors " + k.errs).isZero();
            assertThat(k.errs).isEmpty();
            assertThat(k.records).extracting(x -> x.fields().get("count")).containsExactly(8L);
            assertThat(budget.peak()).as("one row at a time plus the queue").isLessThanOrEqualTo(VAR).isGreaterThan(20000);
            assertThat(budget.used()).isZero();
        }
    }

    @Test
    void underBudgetSortStillGivesTheSameRows() throws Exception {
        var r = run("select n < @f | sort n | head -n 3", "{\"n\":3}\n{\"n\":1}\n{\"n\":2}\n{\"n\":0}\n", VAR);
        assertThat(r.status()).isZero();
        assertThat(k.records).extracting(x -> x.fields().get("n")).containsExactly(0, 1, 2);
        assertThat(budget.used()).isZero();
        assertThat(budget.corrupted).isFalse();
    }

    @Test
    void whatAStageLeaksIsSettledAtTheEndOfTheRunAndALateStageCannotChargeTheNextOne() throws Exception {
        AtomicReference<Context> seen = new AtomicReference<>();
        k.def("leak", (in, out, ctx, a) -> {
            seen.set(ctx);
            assertThat(ctx.charge(500)).isTrue();
            assertThat(budget.used()).isGreaterThanOrEqualTo(500);
            return 0; // never released
        });
        Interpreter in = k.interpreter();
        in.budgetHook = b -> budget = b;
        var r = in.run(new io.github.dimipaun.besh.lang.ast.Node.Script(List.of(Kit.p("leak")), Kit.pos()),
                new Interpreter.Request("alice", Map.of(), Map.of(), Set.of(), Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        assertThat(r.status()).isZero();
        assertThat(budget.used()).as("the leak was settled").isZero();
        Context late = seen.get();
        assertThat(late.charge(10)).as("an abandoned stage cannot charge after the run").isFalse();
        late.release(1_000_000); // harmless
        assertThat(budget.used()).isZero();
        assertThat(budget.corrupted).as("a stray release cannot corrupt the budget").isFalse();
    }

    @Test
    void aStageCannotReleaseMoreThanItCharged() throws Exception {
        k.def("greedy", (in, out, ctx, a) -> {
            ctx.charge(100);
            ctx.release(10_000);
            return 0;
        });
        Interpreter in = k.interpreter();
        in.budgetHook = b -> budget = b;
        in.run(new io.github.dimipaun.besh.lang.ast.Node.Script(List.of(Kit.p("greedy")), Kit.pos()),
                new Interpreter.Request("alice", Map.of(), Map.of(), Set.of(), Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        assertThat(budget.corrupted).isFalse();
        assertThat(budget.used()).isZero();
    }

    @Test
    void onceCorruptedEveryChargeIsRefusedSoTheRestOfTheRunFailsClosed() {
        Budget b = new Budget(1000);
        assertThat(b.tryCharge(10)).isTrue();
        b.release(20); // a bug: below zero
        assertThat(b.corrupted).isTrue();
        assertThat(b.tryCharge(1)).as("fails closed").isFalse();
        assertThat(b.tryCharge(0)).isTrue();
        b.release(0);
        assertThat(b.used()).isZero();
    }

    @Test
    void commandsAndPipesChargeWithTheSameSizeWalkThatCapturesUse() {
        var limits = DefaultLimits.defaults();
        Record r = Record.of("a", List.of(Map.of("x", "yy"), 1), "b", "text");
        long depth = Math.max(limits.maxVarNestingDepth(), limits.maxLiteralNestingDepth());
        assertThat(io.github.dimipaun.besh.record.RecordSize.cost(r, limits))
                .isEqualTo(Expander.size(r, limits.maxVariableBytes(), (int) depth) + Expander.ELEMENT);
        assertThat(io.github.dimipaun.besh.record.RecordSize.cost(Record.text("abc"), limits)).isEqualTo(99);
    }

    private static final String SMALL = "{\"a\":1}\n".repeat(50);

    private void fallbackRuns(String pipeline, String file) throws Exception {
        k.errs.clear();
        k.lines.clear();
        var r = run(pipeline + " || echo fallback; echo after", file, VAR);
        assertThat(k.errs).as(pipeline + ": one fixed error").containsExactly(FIXED);
        assertThat(k.lines).as(pipeline + ": the script went on").containsExactly("fallback", "after");
        assertThat(r.status()).isZero();
        assertThat(budget.used()).isZero();
        assertThat(budget.corrupted).isFalse();
    }

    @Test
    void sortFailsFirstTheFallbackAndTheNextStatementRun() throws Exception {
        fallbackRuns("select a < @f | sort | count", bigRows(300));
    }

    @Test
    void sourceFailsFirstTheFallbackAndTheNextStatementRun() throws Exception {
        for (int i = 0; i < 20; i++) {
            fallbackRuns("select a < @f | hog | count", bigRows(300));
        }
    }

    @Test
    void theStageAfterTheSourceFailsFirstTheFallbackAndTheNextStatementRun() throws Exception {
        fallbackRuns("select a < @f | kaboom | count", SMALL);
    }

    @Test
    void thePipeFailsFirstTheFallbackAndTheNextStatementRun() throws Exception {
        fallbackRuns("select a < @f | fat | count", SMALL);
    }

    @Test
    void theSamePoCGivesTheSameObservableOutputTwoHundredTimes() throws Exception {
        for (int i = 0; i < 200; i++) {
            fallbackRuns("select a < @f | sort | count", bigRows(300));
        }
    }

    @Test
    void aSingleLineOverTheMaximumStillEndsTheScriptWithTooBig() throws Exception {
        String line = "{\"a\":\"" + "y".repeat((int) VAR) + "\"}\n";
        var r = run("select a < @f | count; echo after", line, VAR);
        assertThat(r.status()).isEqualTo(1);
        assertThat(k.errs).hasSize(1).allMatch(e -> e.endsWith(": " + TOO_BIG));
        assertThat(k.lines).as("the script ended").isEmpty();
    }
}
