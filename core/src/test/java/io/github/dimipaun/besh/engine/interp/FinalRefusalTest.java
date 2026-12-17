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
import io.github.dimipaun.besh.toolbox.filter.Head;
import io.github.dimipaun.besh.toolbox.filter.Select;
import io.github.dimipaun.besh.toolbox.logic.Grep;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;
import picocli.CommandLine.Command;

/**
 * Only a FINAL refusal counts: a put the pipe waited out (and then got its charge) is not a refusal, so a
 * successful script never ends with status 1 and never fails silently.
 */
@Timeout(value = 120, threadMode = ThreadMode.SEPARATE_THREAD)
class FinalRefusalTest {
    static final long VAR = 16_000;
    static final String PIPE = "select a < @f | head -n 100000 | head -n 100000 | grep zzz";
    static final String ROWS = ("{\"a\":\"" + "x".repeat(3000) + "\"}\n").repeat(40);

    final Kit k = new Kit();

    private Interpreter.Result run(String script, List<Class<? extends ShellCommand>> extra) throws Exception {
        k.limits = DefaultLimits.builder().maxVariableBytes(VAR).build();
        k.real = new io.github.dimipaun.besh.staging.InMemoryFileStager(new byte[32], k.limits, "http://x",
                Duration.ofMinutes(5), java.time.Clock.systemUTC());
        DefaultCommandRegistry reg = new DefaultCommandRegistry();
        for (var c : List.of(Select.class, Head.class, Grep.class, Echo.class)) {
            reg.register(c);
        }
        for (var c : extra) {
            reg.register(c);
        }
        Interpreter in = new Interpreter(reg, new VirtualThreadExecutor(), k.stager, k.authorizer, k.auditor, k.limits);
        String h = k.upload(ROWS);
        return in.run(new ScriptParser(k.limits).parse(script), new Interpreter.Request("alice", Map.of(), Map.of("f", h),
                Set.of(), Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
    }

    /** A charge that is refused, then given up on quietly with status 1 (no exception): never a FINAL refusal. */
    @Command(name = "waits")
    @Accepts(InputKind.ANY) @Emits(OutputKind.ANY)
    public static final class Waits implements ShellCommand {
        public int run(Input in, Output out, Context ctx) {
            if (ctx.charge(1L << 40)) {
                ctx.release(1L << 40);
            }
            return 1;
        }
    }

    @Test
    void aRefusedChargeThatTheCommandDoesNotGiveUpOnIsNotCountedInACondition() throws Exception {
        var r = run("if waits; then echo t; else echo e; fi; echo after", List.of(Waits.class));
        assertThat(r.status()).as("status, errors " + k.errs).isZero();
        assertThat(k.errs).isEmpty();
        assertThat(k.lines).containsExactly("e", "after");
    }

    @Test
    void aRefusedChargeThatTheCommandDoesNotGiveUpOnIsNotCountedInACapture() throws Exception {
        var r = run("x=$(waits); echo st=$?; echo after", List.of(Waits.class));
        assertThat(r.status()).as("status, errors " + k.errs).isZero();
        assertThat(k.errs).isEmpty();
        assertThat(k.lines).containsExactly("st=1", "after"); // waits itself returns 1
    }

    /**
     * Near the limit a put the pipe waits out succeeds; one that nothing can drain is refused for good, printed, and
     * fatal. Each run is one or the other, never a silent status 1. How often each happens is thread timing, so the
     * only count asserted is that a wait-out is seen at least once (it never is if waiting out were broken); runs go on
     * until then, bounded, so a slow machine cannot fail on the odds.
     */
    private int again(String script, List<String> expected) throws Exception {
        int clean = 0;
        for (int i = 0; i < 100 || clean == 0 && i < 3000; i++) {
            k.lines.clear();
            k.errs.clear();
            var r = run(script, List.of());
            if (r.status() == 0) {
                assertThat(k.lines).as("run " + i + ": output").isEqualTo(expected);
                assertThat(k.errs).as("run " + i + ": no error on success").isEmpty();
                clean++;
            } else {
                assertThat(k.errs).as("run " + i + ": a refusal is printed, never silent").isNotEmpty()
                        .anyMatch(e -> e.endsWith("variable exceeds the size limit") || e.contains("size limit exceeded"));
                assertThat(k.lines).as("run " + i + ": the script ended").isEmpty();
            }
        }
        return clean;
    }

    @Test
    void aConditionWhosePipeWaitedOutRefusalsTakesTheElseBranchAndTheScriptGoesOn() throws Exception {
        assertThat(again("if " + PIPE + "; then echo t; else echo e; fi; echo after", List.of("e", "after")))
                .as("a refusal is waited out at least once").isPositive();
    }

    @Test
    void aCaptureOverTheSamePipeSucceedsOrIsFatalWithTheFixedError() throws Exception {
        assertThat(again("x=$(" + PIPE + "); echo after", List.of("after")))
                .as("a refusal is waited out at least once").isPositive();
    }
}
