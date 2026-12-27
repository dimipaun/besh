package io.github.dimipaun.besh.engine.plan;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.lang.Position;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PlanOkTest {
    private static final Item ITEM = new Item(Item.Kind.CONFIRM, "wipe", "Wipe?");
    private static final Position COMMAND = new Position(0, 1, 1);
    private static final Position WORD = new Position(5, 1, 6);

    @Test
    void theOneArgumentConstructorGivesEmptySets() {
        Plan.Ok ok = new Plan.Ok(List.of(ITEM));

        assertThat(ok.confirmations()).containsExactly(ITEM);
        assertThat(ok.asked()).isEmpty();
        assertThat(ok.computed()).isEmpty();
    }

    @Test
    void theCollectionsAreCopies() {
        List<Item> items = new ArrayList<>(List.of(ITEM));
        Set<Position> asked = new HashSet<>(Set.of(COMMAND));
        Set<Position> computed = new HashSet<>(Set.of(WORD));
        Plan.Ok ok = new Plan.Ok(items, asked, computed);

        items.clear();
        asked.clear();
        computed.clear();

        assertThat(ok.confirmations()).containsExactly(ITEM);
        assertThat(ok.asked()).containsExactly(COMMAND);
        assertThat(ok.computed()).containsExactly(WORD);
    }
}
