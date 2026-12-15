package io.github.dimipaun.besh.engine.plan;

import static io.github.dimipaun.besh.engine.plan.Fx.*;
import static io.github.dimipaun.besh.api.InputKind.NONE;
import static io.github.dimipaun.besh.api.OutputKind.TEXT;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.lang.ast.Node;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PlanTimeAuthorizationTest {
    private final Planner p = planner(Set.of("ok", "txt"), info("ok", NONE, TEXT, null),
            info("txt", InputKind.TEXT, TEXT, null), info("secret", NONE, TEXT, null),
            info("drop", NONE, TEXT, null));

    private Plan.Denied denied(Node.Script s) {
        Plan r = p.plan("u", s);
        assertThat(r).isInstanceOf(Plan.Denied.class);
        return (Plan.Denied) r;
    }

    @Test
    void allowedScriptPlans() {
        assertThat(p.plan("u", script(pipe(cmd("ok"), cmd("txt"))))).isInstanceOf(Plan.Ok.class);
    }

    @Test
    void listsEveryDeniedCommandInSourceOrderOnce() {
        assertThat(denied(script(cmd("secret"), cmd("ok"), cmd("drop"), cmd("secret"))).commands())
                .containsExactly("secret", "drop");
    }

    @Test
    void walksIntoEachBlocksAndSubstitutions() {
        assertThat(denied(script(cmd("ok", block(cmd("secret"))))).commands()).containsExactly("secret");
        assertThat(denied(script(cmd("ok", word(new Node.DoubleQuoted(java.util.List.of(
                new Node.CommandSubstitution(script(cmd("drop")), pos())), pos()))))).commands())
                .containsExactly("drop");
    }

    @Test
    void walksControlFlow() {
        Node.Script body = script(cmd("secret"));
        assertThat(denied(script(new Node.If(cmd("ok"), body, null, pos()))).commands()).containsExactly("secret");
        assertThat(denied(script(new Node.For("x", java.util.List.of(), body, pos()))).commands())
                .containsExactly("secret");
        assertThat(denied(script(new Node.While(cmd("drop"), script(cmd("ok")), pos()))).commands())
                .containsExactly("drop");
    }

    @Test
    void unknownLooksExactlyLikeDenied() {
        assertThat(denied(script(cmd("nope"))).commands()).containsExactly("nope");
        assertThat(denied(script(cmd("secret"))).commands()).containsExactly("secret");
    }

    @Test
    void denialBeatsKindAndDepthErrors() {
        // a bad pipe whose second stage is hidden: Denied, not Invalid (F50)
        assertThat(p.plan("u", script(pipe(cmd("ok"), cmd("secret"))))).isInstanceOf(Plan.Denied.class);
        Planner shallow = new Planner(registry(info("ok", NONE, TEXT, null)),
                allow(Set.of(), new java.util.ArrayList<>()), limits(1));
        assertThat(shallow.plan("u", script(pipe(cmd("ok"), cmd("ok"))))).isInstanceOf(Plan.Denied.class);
    }

    @Test
    void invalidNeverNamesAHiddenCommand() {
        // ok -> ok is a kind error among allowed commands; a hidden command elsewhere would make it Denied instead
        Plan r = p.plan("u", script(pipe(cmd("ok"), cmd("ok"))));
        assertThat(r).isInstanceOf(Plan.Invalid.class);
        assertThat(((Plan.Invalid) r).message()).doesNotContain("secret", "drop");
    }
}
