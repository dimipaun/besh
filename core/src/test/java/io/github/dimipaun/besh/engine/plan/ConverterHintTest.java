package io.github.dimipaun.besh.engine.plan;

import static io.github.dimipaun.besh.engine.plan.Fx.*;
import static io.github.dimipaun.besh.api.OutputKind.RECORDS;
import static io.github.dimipaun.besh.api.OutputKind.TEXT;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.InputKind;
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
}
