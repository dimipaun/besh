package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.lang.ast.Node.Script;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

/** A Throwable out of the block run's own setup must not leak its charge, and a command is audited regardless. */
class ChargeReleaseTest {
    @Test
    void aStoreCopyThatOverflowsStillReleasesTheBlockCharge() {
        Kit k = new Kit();
        Budget[] budget = new Budget[1];
        int[] status = new int[1];
        k.def("blk", (in, out, ctx, a) -> {
            BlockHandle h = (BlockHandle) a.get(0);
            Store bad = new Store(h.session().budget) {
                @Override Store copy() { throw new StackOverflowError("injected"); }
            };
            bad.vars.put("x", "y"); // a non-zero copyCost, so a leak is visible
            status[0] = ctx.runBlock(new BlockHandle(h.node(), h.session(), bad, h.depth()), Map.of(), out);
            return 0;
        });
        Interpreter in = k.interpreter();
        in.budgetHook = b -> budget[0] = b;
        in.run(new Script(List.of(p("blk", block(p("true")))), pos()), new Interpreter.Request("alice", Map.of(), Map.of(),
                Set.of(), Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        assertThat(status[0]).isEqualTo(1);
        assertThat(budget[0].used()).as("the block's charge was released").isZero();
        assertThat(budget[0].corrupted).isFalse();
        assertThat(k.audit).as("the command is audited once, with a sane duration").hasSize(1);
        assertThat(k.audit.get(0).duration()).isGreaterThanOrEqualTo(Duration.ZERO);
    }
}
