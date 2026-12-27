package io.github.dimipaun.besh.engine.plan;

import static io.github.dimipaun.besh.engine.plan.Fx.*;
import static io.github.dimipaun.besh.api.InputKind.NONE;
import static io.github.dimipaun.besh.api.OutputKind.TEXT;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.ShellService.Item;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ConfirmItemTest {
    @BeforeEach
    void resetPositions() { Fx.reset(); }

    private final Planner p = planner(Set.of("ok", "wipe", "purge"), info("ok", NONE, TEXT, null),
            info("wipe", NONE, TEXT, "Wipe everything?"), info("purge", NONE, TEXT, "Purge?"));

    @Test
    void noConfirmCommandMeansNoItems() {
        assertThat(((Plan.Ok) p.plan("u", script(cmd("ok")))).confirmations()).isEmpty();
    }

    @Test
    void confirmCommandsInsideBlocksAndSubstitutionsYieldItems() {
        Plan.Ok r = (Plan.Ok) p.plan("u", script(cmd("wipe"), cmd("ok", block(cmd("purge")), sub(cmd("wipe")))));
        assertThat(r.confirmations()).containsExactly(
                new Item(Item.Kind.CONFIRM, "wipe", "Wipe everything?"),
                new Item(Item.Kind.CONFIRM, "purge", "Purge?"),
                new Item(Item.Kind.CONFIRM, "wipe", "Wipe everything?"));
    }

    @Test
    void deniedConfirmCommandGivesDeniedNotAConfirmItem() {
        Planner none = planner(Set.of("ok"), info("wipe", NONE, TEXT, "Wipe?"), info("ok", NONE, TEXT, null));
        assertThat(none.plan("u", script(cmd("wipe")))).isInstanceOf(Plan.Denied.class);
    }

    @Test
    void twoIdenticalConfirmCommandsYieldTwoItemsAtTwoPositionsWithEarlyBindingToo() {
        var first = cmd("wipe");
        var second = cmd("wipe");
        Item item = new Item(Item.Kind.CONFIRM, "wipe", "Wipe everything?");
        assertThat(p.plan("u", script(cmd("ok"), first, second), EarlyBindingTest.unexpandable())).isEqualTo(
                new Plan.Ok(List.of(item, item), Set.of(first.position(), second.position()), Set.of()));
    }

    @Test
    void withoutArgumentsThePlanLeavesTheSetsEmpty() {
        assertThat(p.plan("u", script(cmd("wipe")))).isEqualTo(
                new Plan.Ok(List.of(new Item(Item.Kind.CONFIRM, "wipe", "Wipe everything?"))));
    }
}
