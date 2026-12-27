package io.github.dimipaun.besh.engine.plan;

import static io.github.dimipaun.besh.engine.plan.Fx.*;
import static io.github.dimipaun.besh.api.OutputKind.RECORDS;
import static io.github.dimipaun.besh.api.OutputKind.TEXT;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.ShellCommand;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ConverterHintTest {
    @BeforeEach
    void resetPositions() { Fx.reset(); }

    private static Plan.Invalid textIntoRecords(Set<String> allowed) {
        Planner p = planner(allowed, info("src", InputKind.NONE, TEXT, null),
                info("recs", InputKind.RECORDS, RECORDS, null), info("t2r", InputKind.TEXT, RECORDS, null));
        return (Plan.Invalid) p.plan("u", script(pipe(cmd("src"), cmd("recs"))));
    }

    @Test
    void suggestsT2rWhenUserMayRunIt() {
        assertThat(textIntoRecords(Set.of("src", "recs", "t2r")).message()).contains("t2r");
    }

    @Test
    void neverSuggestsAConverterTheUserMayNotRun() {
        assertThat(textIntoRecords(Set.of("src", "recs")).message()).doesNotContain("t2r");
    }

    /** The built-in {@code t2r} is renamed to {@code to-records}; {@code t2r} is now the host's own command. */
    private static String messageAfterRename(Set<String> allowed) {
        CommandRegistry base = registry(info("src", InputKind.NONE, TEXT, null),
                info("recs", InputKind.RECORDS, RECORDS, null), info("t2r", InputKind.NONE, TEXT, null),
                info("to-records", InputKind.TEXT, RECORDS, null));
        CommandRegistry renamed = new CommandRegistry() {
            public Collection<CommandInfo> commands() { return base.commands(); }
            public Optional<CommandInfo> find(String n) { return base.find(n); }
            public String builtin(String original) { return original.equals("t2r") ? "to-records" : original; }
            public ShellCommand instantiate(String n, List<Object> a) { throw new UnsupportedOperationException(); }
        };
        Planner p = new Planner(renamed, allow(allowed, new ArrayList<>()), limits(8));
        return ((Plan.Invalid) p.plan("u", script(pipe(cmd("src"), cmd("recs"))))).message();
    }

    @Test
    void suggestsTheRenamedConverter() {
        assertThat(messageAfterRename(Set.of("src", "recs", "to-records")))
                .isEqualTo("'recs' needs records but gets text; insert 'to-records'");
    }

    @Test
    void theHostsOwnT2rDoesNotStandInForTheRenamedConverter() {
        assertThat(messageAfterRename(Set.of("src", "recs", "t2r")))
                .isEqualTo("'recs' needs records but gets text");
    }
}
