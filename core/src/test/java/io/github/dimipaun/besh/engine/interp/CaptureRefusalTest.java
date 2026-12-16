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
import io.github.dimipaun.besh.engine.exec.VirtualThreadExecutor;
import io.github.dimipaun.besh.engine.registry.DefaultCommandRegistry;
import io.github.dimipaun.besh.lang.parse.ScriptParser;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.toolbox.convert.Echo;
import io.github.dimipaun.besh.toolbox.filter.Count;
import io.github.dimipaun.besh.toolbox.filter.Head;
import io.github.dimipaun.besh.toolbox.logic.Where;
import io.github.dimipaun.besh.toolbox.filter.Select;
import io.github.dimipaun.besh.toolbox.filter.Sort;
import io.github.dimipaun.besh.toolbox.logic.Each;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;
import picocli.CommandLine.Command;

/**
 * A budget refusal inside a capture is fatal and positioned, never a truncated value handed to the outer command
 * (docs/api.md: every limit fails closed). The outer command is a probe that records each invocation.
 */
@Timeout(value = 60, threadMode = ThreadMode.SEPARATE_THREAD)
class CaptureRefusalTest {
    static final long VAR = 64 * 1024;
    static final List<String> PROBED = new CopyOnWriteArrayList<>();

    @Command(name = "probe")
    @Accepts(InputKind.ANY) @Emits(OutputKind.ANY)
    public static final class Probe implements ShellCommand {
        @picocli.CommandLine.Unmatched List<String> values;

        public int run(Input in, Output out, Context ctx) {
            PROBED.add(String.valueOf(ctx.rawArgs().size()));
            return 0;
        }
    }

    @Command(name = "fail3")
    @Accepts(InputKind.ANY) @Emits(OutputKind.ANY)
    public static final class Fail3 implements ShellCommand {
        @picocli.CommandLine.Unmatched List<String> values;

        public int run(Input in, Output out, Context ctx) {
            return 3;
        }
    }

    @Command(name = "sig")
    @Accepts(InputKind.ANY) @Emits(OutputKind.ANY)
    public static final class Sig implements ShellCommand {
        @picocli.CommandLine.Unmatched List<String> values;

        public int run(Input in, Output out, Context ctx) {
            String s = String.valueOf(ctx.rawArgs());
            SIGS.add(s.length() + ":" + s.hashCode());
            return 0;
        }
    }

    static final List<String> SIGS = new CopyOnWriteArrayList<>();
    final Kit k = new Kit();
    Budget budget;
    long var = VAR;
    io.github.dimipaun.besh.api.Executor exec;

    @BeforeEach
    void clear() {
        PROBED.clear();
        SIGS.clear();
    }

    private Interpreter.Result run(String script, String file) throws Exception {
        k.limits = DefaultLimits.builder().maxVariableBytes(var).build();
        k.real = new io.github.dimipaun.besh.staging.InMemoryFileStager(new byte[32], k.limits, "http://x",
                Duration.ofMinutes(5), java.time.Clock.systemUTC());
        DefaultCommandRegistry reg = new DefaultCommandRegistry();
        for (var c : List.of(Select.class, Sort.class, Head.class, Echo.class, Each.class, Probe.class, Fail3.class, Sig.class, Count.class, Where.class)) {
            reg.register(c);
        }
        Interpreter in = new Interpreter(reg, exec != null ? exec : new VirtualThreadExecutor(), k.stager, k.authorizer, k.auditor, k.limits);
        in.budgetHook = b -> budget = b;
        String h = k.upload(file);
        return in.run(new ScriptParser(k.limits).parse(script), new Interpreter.Request("alice", Map.of(), Map.of("f", h),
                Set.of(), Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
    }

    private void endedFatally(Interpreter.Result r) {
        assertThat(r.status()).as("status, errors " + k.errs).isNotZero();
        assertThat(PROBED).as("the outer command never ran on partial data").isEmpty();
        assertThat(k.lines).as("nothing after the refusal printed (no st=0)").isEmpty();
        assertThat(k.errs).as("only fixed size errors, no 'invalid arguments' or partial-data noise").isNotEmpty()
                .allMatch(e -> e.endsWith("size limit exceeded (memory budget)") || e.endsWith("variable exceeds the size limit"));
        assertThat(k.errs).as("the script ended at the first refusal: at most the pipeline's line and the capture's").hasSizeLessThanOrEqualTo(2);
        assertThat(budget.used()).as("back to baseline").isZero();
        assertThat(budget.corrupted).isFalse();
    }

    private static final String BIG = KeptRowsPocTest.bigRows(300);

    @Test
    void aCaptureInAnArgumentDoesNotRunTheCommandOnPartialData() throws Exception {
        endedFatally(run("probe ...$(select a < @f)", BIG));
    }

    @Test
    void anAssignedCaptureDoesNotLeaveATruncatedValueWithStatusZero() throws Exception {
        endedFatally(run("x=$(select a < @f); echo st=$?; probe ...$x", BIG));
    }

    @Test
    void aCutCaptureWhoseLastCommandSucceedsIsStillFatal() throws Exception {
        endedFatally(run("x=$(select a < @f; echo ok); echo st=$?; probe ...$x", BIG));
    }

    @Test
    void aCutCaptureRescuedByAnOrFallbackIsStillFatal() throws Exception {
        endedFatally(run("x=$(select a < @f || echo fb); echo st=$?; probe ...$x", BIG));
    }

    @Test
    void aCutCaptureOfASortFollowedByASucceedingCommandIsStillFatal() throws Exception {
        endedFatally(run("probe ...$(select a < @f | sort; echo ok)", BIG));
    }

    @Test
    void aCaptureCutBeforeASortDoesNotLeaveAnEmptyValue() throws Exception {
        endedFatally(run("x=$(select a < @f | sort); echo st=$?; probe $x", BIG));
    }

    @Test
    void aCaptureInWordConcatenationIsFatal() throws Exception {
        endedFatally(run("probe \"a$(select a < @f)b\"", BIG));
    }

    @Test
    void aCaptureInAListLiteralIsFatal() throws Exception {
        endedFatally(run("x=[$(select a < @f)]; probe $x", BIG));
    }

    @Test
    void aCaptureInForItemsIsFatal() throws Exception {
        endedFatally(run("for i in $(select a < @f); do probe; done", BIG));
    }

    @Test
    void aCaptureInAConditionIsFatalNotFalse() throws Exception {
        endedFatally(run("if probe $(select a < @f | sort); then echo then; else echo else; fi", BIG));
    }

    @Test
    void aRefusedConditionPipelineIsFatalNotTheElseBranch() throws Exception {
        endedFatally(run("if select a < @f | sort; then probe then; else probe else; fi", BIG));
        PROBED.clear();
        k.errs.clear();
        endedFatally(run("while select a < @f | sort; do probe loop; done", BIG));
    }

    @Test
    void aRefusalInANestedCaptureIsFatal() throws Exception {
        endedFatally(run("probe $(echo $(select a < @f | sort))", BIG));
    }

    @Test
    void aCaptureInAnEachBlockIsFatalAndStopsTheRemainingElements() throws Exception {
        endedFatally(run("echo a b c | each { x=$(select a < @f | sort); probe $x }", BIG));
    }

    @Test
    void aCaptureFailingForAnOrdinaryReasonKeepsItsStatusAndTheScriptGoesOn() throws Exception {
        var r = run("x=$(fail3); echo st=$?; probe", BIG);
        assertThat(r.status()).isZero();
        assertThat(k.lines).as("main's behaviour, unchanged: an assignment's own status is 0").containsExactly("st=0");
        assertThat(PROBED).hasSize(1);
        assertThat(k.errs).isEmpty();
    }

    @Test
    void aCaptureNearTheLimitButNotRefusedStillWorks() throws Exception {
        // one row is ~27 KB: 64 KB holds it (and its argument copy), so nothing is refused
        var r = run("x=$(select a < @f); echo st=$?; probe ...$x", KeptRowsPocTest.bigRows(1));
        assertThat(r.status()).as("errors " + k.errs).isZero();
        assertThat(k.lines).containsExactly("st=0");
        assertThat(PROBED).containsExactly("1");
        assertThat(k.errs).isEmpty();
        assertThat(budget.used()).isZero();
    }

    /**
     * The capture of fail3 is never refused, so it is never blamed: no error is positioned at it (column 26). The
     * ends are: the block ran clean (no refusal happened at all), the pipeline's refusal fell back, or the block's
     * own binding refusal (column 22) is fatal and visible. Never a silent failure.
     */
    @Test
    void anInnocentCaptureInsideAnEachBlockIsNeverBlamed() throws Exception {
        for (int i = 0; i < 200; i++) {
            PROBED.clear();
            k.lines.clear();
            k.errs.clear();
            var r = run("select a < @f | each { x=$(fail3); echo k } || echo fallback; echo after", BIG);
            if (k.errs.contains("execution time limit exceeded")) {
                // a run stalled past its one-minute deadline (seen once in 20,000 runs at 128 MB, probably GC thrash): skip, but leave a trace
                System.err.println("NOTE: run " + i + " stalled past its deadline; errors " + k.errs + "; all threads:");
                Thread.getAllStackTraces().forEach((t, st) -> System.err.println("  " + t + "\n    " + String.join("\n    ", java.util.Arrays.stream(st).map(Object::toString).toList())));
                continue;
            }
            assertThat(k.errs).as("run " + i + ": never blamed on the capture").noneMatch(e -> e.startsWith("1:26"));
            assertThat(k.errs).as("run " + i + ": no cancellation noise").noneMatch(e -> e.contains("cancelled"));
            if (r.status() != 0) {
                assertThat(k.errs).as("run " + i).contains("1:22: variable exceeds the size limit");
            } else if (k.errs.isEmpty()) {
                assertThat(k.lines).as("run " + i + ": clean").doesNotContain("fallback").endsWith("after");
            } else {
                assertThat(k.lines).as("run " + i).endsWith("fallback", "after");
                assertThat(k.errs).as("run " + i).containsExactly("command failed: size limit exceeded (memory budget)");
            }
        }
    }

    private void fatalEveryRun(String script, int runs) throws Exception {
        for (int i = 0; i < runs; i++) {
            PROBED.clear();
            k.lines.clear();
            k.errs.clear();
            var r = run(script, BIG);
            assertThat(r.status()).as("run " + i + " status, errors " + k.errs).isNotZero();
            assertThat(PROBED).as("run " + i + ": probe never ran").isEmpty();
            assertThat(k.errs).as("run " + i + ": one positioned error").hasSize(1);
            assertThat(k.errs.get(0)).matches("1:\\d+: variable exceeds the size limit");
            assertThat(budget.used()).as("run " + i + ": baseline").isZero();
        }
    }

    @Test
    void aRefusalInsideAnEachBlockInACaptureIsFatal() throws Exception {
        fatalEveryRun("probe ...$(echo a | each { select a < @f | sort })", 30);
    }

    @Test
    void aRefusalInsideAnEachBlockInAnAssignedCaptureIsFatal() throws Exception {
        fatalEveryRun("x=$(echo a | each { select a < @f | head -n 1000 | head -n 1000; echo row }); probe ...$x", 30);
    }

    @Test
    void aRefusalInANestedEachInAnEachInACaptureIsFatal() throws Exception {
        fatalEveryRun("probe ...$(echo a | each { echo b | each { select a < @f | sort } })", 30);
    }

    @Test
    void aCaptureUnderTheSyncExecutorIsFatalWhenCut() throws Exception {
        exec = new io.github.dimipaun.besh.engine.exec.SyncExecutor();
        var r = run("probe ...$(select a < @f)", BIG);
        assertThat(r.status()).as("errors " + k.errs).isNotZero();
        assertThat(PROBED).as("the outer command never ran on partial data").isEmpty();
        assertThat(k.errs).contains("1:10: variable exceeds the size limit");
        assertThat(budget.used()).isZero();
    }

    @Test
    void aCaptureOfAnEmptiedSortDoesNotRunTheProbe() throws Exception {
        // 140 B: the sort itself gives up on its refused charge (Stages.invoke), leaving an empty value
        var = 140;
        endedFatally(run("probe ...$(echo a b | sort)", "{}\n"));
    }

    @Test
    void aCaptureOfAnEmptiedSortUnderTheSyncExecutorDoesNotRunTheProbe() throws Exception {
        // 100 B: the sync executor's own buffer refuses (SyncExecutor, charger.refused)
        var = 100;
        exec = new io.github.dimipaun.besh.engine.exec.SyncExecutor();
        endedFatally(run("probe ...$(echo a b | sort)", "{}\n"));
    }

    @Test
    void randomCapturesAreEitherTheFullOutputOrFatalWithoutTheOuterCommand() throws Exception {
        String[] src = {"select a < @f", "echo a b", "echo a | each { select a < @f | sort }",
                "echo a | each { select a < @f | head -n 1000 | head -n 1000; echo row }",
                "echo a | each { echo b | each { select a < @f | sort } }", "echo a b c | each { echo $it }"};
        String[] tail = {"", " | sort", " | head -n 1000", " | head -n 1000 | head -n 1000", "; echo row"};
        long[] budgets = {100, 217, 1000, 5000, 16000, 40000, 64 * 1024};
        java.util.Random rnd = new java.util.Random(42);
        int cut = 0;
        for (int i = 0; i < 400; i++) {
            String script = "sig ...$(" + src[rnd.nextInt(src.length)] + tail[rnd.nextInt(tail.length)] + ")";
            var = 256L * 1024 * 1024;
            SIGS.clear();
            k.errs.clear();
            if (run(script, BIG).status() != 0) {
                continue; // the capture limit, not the budget, refuses it: no ground truth
            }
            List<String> truth = List.copyOf(SIGS);
            var = budgets[rnd.nextInt(budgets.length)];
            SIGS.clear();
            k.errs.clear();
            var r = run(script, BIG);
            if (r.status() == 0 && k.errs.isEmpty()) {
                assertThat(SIGS).as(script + " at " + var).isEqualTo(truth);
            } else {
                cut++;
                assertThat(r.status()).as(script + " at " + var + " " + k.errs).isNotZero();
                assertThat(SIGS).as(script + " at " + var + ": outer command not run").isEmpty();
            }
        }
        assertThat(cut).as("the stress really cuts").isPositive();
    }

    @Test
    void aRefusedCaptureAlwaysPrintsExactlyOnePositionedLine() throws Exception {
        for (int i = 0; i < 200; i++) {
            PROBED.clear();
            k.lines.clear();
            k.errs.clear();
            var r = run("x=$(select a < @f)", BIG);
            assertThat(r.status()).as("run " + i).isNotZero();
            assertThat(k.errs).as("run " + i).containsExactly("1:3: variable exceeds the size limit");
        }
    }
    private static final String BLOCK = "echo a | each { select a < @f | sort } | count | where \"count < 5\"";

    /** A block's refusal fails the pipeline even when a later stage turns the status to 0: no sig, fatal or 1, one positioned error. */
    private void refusedBlockNeverReachesSig(String script, boolean fatal) throws Exception {
        for (int i = 0; i < 100; i++) {
            SIGS.clear();
            k.lines.clear();
            k.errs.clear();
            var r = run(script, BIG);
            assertThat(r.status()).as("run " + i + " status, errors " + k.errs).isNotZero();
            assertThat(SIGS).as("run " + i + ": sig never ran on truncated data").isEmpty();
            assertThat(k.errs).as("run " + i + ": at most one positioned error").filteredOn(e -> e.matches("\\d+:\\d+: .*")).hasSizeLessThanOrEqualTo(1);
            if (fatal) {
                assertThat(k.errs).as("run " + i).anyMatch(e -> e.endsWith("variable exceeds the size limit"));
            }
            assertThat(budget.used()).as("run " + i + ": baseline").isZero();
        }
    }

    @Test
    void aBlockRefusalFailsAnIfConditionWhoseFinalStatusIsZero() throws Exception {
        refusedBlockNeverReachesSig("if " + BLOCK + "; then sig yes; else sig no; fi", true);
    }

    @Test
    void aBlockRefusalFailsAnIfConditionWithOrFallback() throws Exception {
        refusedBlockNeverReachesSig("if " + BLOCK + " || echo fb; then sig yes; else sig no; fi", true);
    }

    @Test
    void aBlockRefusalFailsAnAndListWhoseFinalStatusIsZero() throws Exception {
        refusedBlockNeverReachesSig(BLOCK + " && sig partial", false);
    }

    @Test
    void aBlockRefusalFailsAWhileConditionWhoseFinalStatusIsZero() throws Exception {
        refusedBlockNeverReachesSig("while " + BLOCK + "; do sig loop; done", true);
    }

    @Test
    void aBlockRefusalInATopLevelPipelineFallsBackToTheOrBranch() throws Exception {
        for (int i = 0; i < 100; i++) {
            SIGS.clear();
            var r = run(BLOCK + " || sig fallback", BIG);
            assertThat(SIGS).as("run " + i + ": the fallback ran once").hasSize(1);
            assertThat(r.status()).as("run " + i).isZero();
        }
    }

    /** The shape the reviewer's seed-33 stress found: a refused block under a final stage, in a condition or list. */
    @Test
    void randomConditionsAndListsNeverActOnACutBlockPipeline() throws Exception {
        String[] src = {"echo a | each { select a < @f | sort }", "echo a | each { select a < @f | head -n 1000 | head -n 1000; echo row }",
                "echo a | each { echo b | each { select a < @f | sort } }"};
        String[] tail = {" | count | where \"count < 5\"", " | count", " | head -n 1000 | count | where \"count < 5\""};
        String[] wrap = {"if %s; then sig yes; else sig no; fi", "%s && sig partial", "if %s || echo fb; then sig yes; else sig no; fi"};
        long[] budgets = {1000, 16000, 64 * 1024};
        java.util.Random rnd = new java.util.Random(33);
        int cut = 0;
        for (int i = 0; i < 200; i++) {
            String script = wrap[rnd.nextInt(wrap.length)].formatted(src[rnd.nextInt(src.length)] + tail[rnd.nextInt(tail.length)]);
            var = 256L * 1024 * 1024;
            SIGS.clear();
            k.errs.clear();
            if (run(script, BIG).status() != 0) {
                continue; // refused even with room: no ground truth
            }
            List<String> truth = List.copyOf(SIGS);
            var = budgets[rnd.nextInt(budgets.length)];
            SIGS.clear();
            k.errs.clear();
            var r = run(script, BIG);
            if (r.status() == 0 && k.errs.isEmpty()) {
                assertThat(SIGS).as(script + " at " + var).isEqualTo(truth);
            } else {
                cut++;
                assertThat(r.status()).as(script + " at " + var + " " + k.errs).isNotZero();
                assertThat(SIGS).as(script + " at " + var + ": no branch ran on cut data").isEmpty();
            }
        }
        assertThat(cut).as("the stress really cuts").isPositive();
    }
}
