package io.github.dimipaun.besh.engine.exec;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Meter;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Executor.Stage;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.toolbox.filter.Count;
import io.github.dimipaun.besh.toolbox.filter.Group;
import io.github.dimipaun.besh.toolbox.filter.Head;
import io.github.dimipaun.besh.toolbox.filter.Sort;
import io.github.dimipaun.besh.toolbox.filter.Tail;
import io.github.dimipaun.besh.toolbox.filter.Uniq;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;
import picocli.CommandLine;

/**
 * Seeded random pipelines of row-keeping and streaming stages over random rows, random tiny budgets, random
 * deadlines and random cancels: the budget always returns to zero, never goes past its limit, never goes
 * negative, and run() never throws. A failure names the seed.
 */
@Timeout(value = 120, threadMode = ThreadMode.SEPARATE_THREAD)
class RandomPipelinesTest {
    private static final long BASE_SEED = 20260515L;
    private static final int ITERATIONS = 150;

    private static ShellCommand pick(Random rnd, String[] label) {
        ShellCommand c;
        switch (rnd.nextInt(8)) {
            case 0 -> { c = new Sort(); parse(c, "k"); label[0] = "sort"; }
            case 1 -> { c = new Tail(); parse(c, "-n", String.valueOf(1 + rnd.nextInt(30))); label[0] = "tail"; }
            case 2 -> { c = new Uniq(); parse(c, "k"); label[0] = "uniq"; }
            case 3 -> { c = new Group(); parse(c, "k"); label[0] = "group"; }
            case 4 -> { c = new Count(); label[0] = "count"; }
            case 5 -> { c = new Head(); parse(c, "-n", String.valueOf(1 + rnd.nextInt(40))); label[0] = "head"; }
            case 6 -> { c = (in, out, ctx) -> { for (Record r; !ctx.isCancelled() && (r = in.read()) != null;) if (!out.emit(r)) break; return 0; }; label[0] = "cat"; }
            default -> { c = (in, out, ctx) -> { for (Record r; !ctx.isCancelled() && (r = in.read()) != null;) if (r.isText() || r.fields().size() > 1) if (!out.emit(r)) break; return 0; }; label[0] = "filter"; }
        }
        return c;
    }

    private static void parse(ShellCommand c, String... args) {
        new CommandLine(c).parseArgs(args);
    }

    private static Record row(Random rnd) {
        int pad = rnd.nextInt(5) == 0 ? rnd.nextInt(2000) : rnd.nextInt(100);
        return rnd.nextBoolean() ? Record.text("t".repeat(pad) + rnd.nextInt(20))
                : Record.of("k", rnd.nextInt(20) + "x".repeat(pad), "n", rnd.nextInt(1000), "pad", "p".repeat(pad));
    }

    @Test
    void budgetAlwaysReturnsToZeroUnderRandomPipelinesCancelsAndDeadlines() {
        for (int i = 0; i < ITERATIONS; i++) {
            long seed = BASE_SEED + i;
            Random rnd = new Random(seed);
            long budget = 100L << rnd.nextInt(14); // 100 B .. ~800 KB, in powers of two, then jittered
            budget = Math.min(1 << 20, budget + rnd.nextInt((int) budget));
            Meter m = new Meter(budget);
            Limits limits = DefaultLimits.builder().maxBufferedRows(1 + rnd.nextInt(60)).maxVariableBytes(budget)
                    .maxExecutionTime(Duration.ofMillis(30 + rnd.nextInt(250))).build();
            AtomicBoolean cancelled = new AtomicBoolean();
            int rows = rnd.nextInt(5) == 0 ? Integer.MAX_VALUE : rnd.nextInt(300);
            long rowSeed = rnd.nextLong();
            ShellCommand source = (in, out, ctx) -> {
                Random rr = new Random(rowSeed);
                for (int n = 0; n < rows && !ctx.isCancelled(); n++) {
                    if (!out.emit(row(rr))) break;
                }
                return 0;
            };
            List<Stage> stages = new ArrayList<>();
            StringBuilder desc = new StringBuilder("source");
            stages.add(new Stage(source, Fakes.ctx(limits, cancelled, m)));
            int n = 1 + rnd.nextInt(4);
            for (int s = 0; s < n; s++) {
                String[] label = new String[1];
                stages.add(new Stage(pick(rnd, label), Fakes.ctx(limits, cancelled, m)));
                desc.append(" | ").append(label[0]);
            }
            Thread canceller = null;
            if (rnd.nextInt(3) == 0) {
                long ms = rnd.nextInt(60);
                canceller = Thread.ofVirtual().start(() -> {
                    try {
                        Thread.sleep(ms);
                    } catch (InterruptedException e) {
                        return;
                    }
                    cancelled.set(true);
                });
            }
            Executor exec = rnd.nextInt(4) == 0 ? new SyncExecutor() : new VirtualThreadExecutor(t -> t, 1 + rnd.nextInt(80));
            String ctx = "seed " + seed + ": " + desc + ", budget " + budget + ", " + exec.getClass().getSimpleName();
            int status;
            try {
                status = exec.execute(stages, new Fakes.Sink(), rnd.nextBoolean());
            } catch (Throwable t) {
                throw new AssertionError(ctx + " threw " + t, t);
            } finally {
                if (canceller != null) canceller.interrupt();
            }
            assertThat(status).as(ctx + " status").isBetween(0, 124);
            assertThat(m.used()).as(ctx + " used returns to baseline").isZero();
            assertThat(m.peak()).as(ctx + " peak within the limit").isLessThanOrEqualTo(budget);
            assertThat(m.negative()).as(ctx + " never released more than charged").isFalse();
        }
    }
}
