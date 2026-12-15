package io.github.dimipaun.besh.engine.plan;

import static io.github.dimipaun.besh.engine.plan.Fx.*;
import static io.github.dimipaun.besh.api.InputKind.*;
import static io.github.dimipaun.besh.api.OutputKind.RECORDS;
import static io.github.dimipaun.besh.api.OutputKind.TEXT;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.lang.ast.Node.Command;
import java.util.Set;
import org.junit.jupiter.api.Test;

class KindCheckTest {
    private final Planner p = planner(Set.of("src", "sink", "recs", "txt", "any", "gen"),
            info("src", NONE, TEXT, null), info("sink", NONE, OutputKind.NONE, null),
            info("recs", InputKind.RECORDS, RECORDS, null), info("txt", InputKind.TEXT, TEXT, null),
            info("any", ANY, OutputKind.ANY, null), info("gen", NONE, RECORDS, null));

    @Test
    void pipingIntoNoInputCommandIsRejected() {
        Command into = cmd("sink");
        Plan r = p.plan("u", script(pipe(cmd("src"), into)));
        assertThat(r).isInstanceOf(Plan.Invalid.class);
        Plan.Invalid i = (Plan.Invalid) r;
        assertThat(i.position()).isEqualTo(into.position());
        assertThat(i.message()).contains("sink");
    }

    @Test
    void pipingFromNoOutputCommandIsRejected() {
        assertThat(p.plan("u", script(pipe(cmd("sink"), cmd("txt"))))).isInstanceOf(Plan.Invalid.class);
    }

    @Test
    void recordsIntoTextIsTheCompactJsonFallback() {
        assertThat(p.plan("u", script(pipe(cmd("gen"), cmd("txt"))))).isInstanceOf(Plan.Ok.class);
        assertThat(p.plan("u", script(pipe(recordLiteral(), cmd("txt"))))).isInstanceOf(Plan.Ok.class);
    }

    @Test
    void anyFitsEitherSide() {
        assertThat(p.plan("u", script(pipe(cmd("src"), cmd("any"), cmd("recs"))))).isInstanceOf(Plan.Ok.class);
    }

    @Test
    void nestedPipelinesAreChecked() {
        assertThat(p.plan("u", script(cmd("txt", sub(pipe(cmd("src"), cmd("recs")))))))
                .isInstanceOf(Plan.Invalid.class);
    }

    @Test
    void pipelineDepthIsBoundedByLimits() {
        Planner shallow = new Planner(registry(info("txt", InputKind.TEXT, TEXT, null)),
                allow(Set.of("txt"), new java.util.ArrayList<>()), limits(2));
        assertThat(shallow.plan("u", script(pipe(cmd("txt"), cmd("txt"), cmd("txt"))))).isInstanceOf(Plan.Invalid.class);
        assertThat(shallow.plan("u", script(pipe(cmd("txt"), cmd("txt"))))).isInstanceOf(Plan.Ok.class);
    }
}
