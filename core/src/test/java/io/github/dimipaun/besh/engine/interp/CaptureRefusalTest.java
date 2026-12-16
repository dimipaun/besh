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

    final Kit k = new Kit();
    Budget budget;

    @BeforeEach
    void clear() {
        PROBED.clear();
    }

    private Interpreter.Result run(String script, String file) throws Exception {
        k.limits = DefaultLimits.builder().maxVariableBytes(VAR).build();
        k.real = new io.github.dimipaun.besh.staging.InMemoryFileStager(new byte[32], k.limits, "http://x",
                Duration.ofMinutes(5), java.time.Clock.systemUTC());
        DefaultCommandRegistry reg = new DefaultCommandRegistry();
        for (var c : List.of(Select.class, Sort.class, Echo.class, Each.class, Probe.class, Fail3.class)) {
            reg.register(c);
        }
        Interpreter in = new Interpreter(reg, new VirtualThreadExecutor(), k.stager, k.authorizer, k.auditor, k.limits);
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
     * The capture of fail3 is never refused, so it is never blamed: the outer pipeline's refusals (the only ones
     * here) belong to the outer run. The one other possible end is the each block's own binding refusal, positioned
     * at the block (column 22), not at the capture (column 26).
     */
    @Test
    void anInnocentCaptureInsideAnEachBlockIsNotMadeFatalByTheOuterPipelinesRefusals() throws Exception {
        int blamedBlock = 0;
        for (int i = 0; i < 200; i++) {
            PROBED.clear();
            k.lines.clear();
            k.errs.clear();
            var r = run("select a < @f | each { x=$(fail3); echo k } || echo fallback; echo after", BIG);
            assertThat(k.errs).as("run " + i + ": never blamed on the capture").noneMatch(e -> e.startsWith("1:26"));
            assertThat(k.errs).as("run " + i + ": no cancellation noise").noneMatch(e -> e.contains("cancelled"));
            if (r.status() == 0) {
                assertThat(k.lines).as("run " + i).endsWith("fallback", "after");
                assertThat(k.errs).as("run " + i).containsExactly("command failed: size limit exceeded (memory budget)");
            } else {
                blamedBlock++;
                assertThat(k.errs).as("run " + i).contains("1:22: variable exceeds the size limit");
            }
        }
        assertThat(blamedBlock).as("the block's own refusal is the rare end").isLessThan(120);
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
}
