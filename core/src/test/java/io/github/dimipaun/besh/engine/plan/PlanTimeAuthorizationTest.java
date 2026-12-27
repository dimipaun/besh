package io.github.dimipaun.besh.engine.plan;

import static io.github.dimipaun.besh.engine.plan.Fx.*;
import static io.github.dimipaun.besh.api.InputKind.NONE;
import static io.github.dimipaun.besh.api.OutputKind.TEXT;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.spi.Authorizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlanTimeAuthorizationTest {
    @BeforeEach
    void resetPositions() { Fx.reset(); }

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

    private static Node.Word hidden() { return sub(cmd("secret")); }

    @Test
    void walksEveryNodeKindThatCanHoldACommand() {
        Node.Script body = script(cmd("ok"));
        java.util.List<Node.Word> one = java.util.List.of(hidden());
        assertThat(denied(script(new Node.Assignment("v", hidden(), pos()))).commands()).containsExactly("secret");
        assertThat(denied(script(new Node.Command("ok", java.util.List.of(),
                java.util.List.of(new Node.Redirect(Node.RedirectKind.OUT, false, hidden(), pos())), pos()))).commands())
                .containsExactly("secret");
        assertThat(denied(script(cmd("ok", word(new Node.Spread(new Node.CommandSubstitution(
                script(cmd("secret")), pos()), pos()))))).commands()).containsExactly("secret");
        assertThat(denied(script(cmd("ok", word(new Node.RecordLiteral(java.util.List.of(
                new Node.Entry(lit("k"), hidden(), pos())), pos()))))).commands()).containsExactly("secret");
        assertThat(denied(script(cmd("ok", word(new Node.RecordLiteral(java.util.List.of(
                new Node.Entry(hidden(), lit("v"), pos())), pos()))))).commands()).containsExactly("secret");
        assertThat(denied(script(cmd("ok", word(new Node.ListLiteral(one, pos()))))).commands())
                .containsExactly("secret");
        assertThat(denied(script(new Node.For("x", one, body, pos()))).commands()).containsExactly("secret");
        assertThat(denied(script(new Node.If(cmd("ok"), body, script(cmd("secret")), pos()))).commands())
                .containsExactly("secret");
        assertThat(denied(script(new Node.ListNode(cmd("ok"), Node.ListOp.AND, cmd("secret"), pos()))).commands())
                .containsExactly("secret");
        assertThat(denied(script(new Node.ListNode(cmd("secret"), Node.ListOp.OR, cmd("ok"), pos()))).commands())
                .containsExactly("secret");
    }

    @Test
    void readsTheRegistryOncePerNameAndUsesThatInfoThroughout() {
        java.util.Map<String, Integer> reads = new java.util.HashMap<>();
        io.github.dimipaun.besh.api.CommandRegistry base = registry(info("wipe", NONE, TEXT, "first?"));
        io.github.dimipaun.besh.api.CommandRegistry flaky = new io.github.dimipaun.besh.api.CommandRegistry() {
            public java.util.Collection<io.github.dimipaun.besh.api.CommandInfo> commands() { return base.commands(); }
            public java.util.Optional<io.github.dimipaun.besh.api.CommandInfo> find(String n) {
                // second and later reads see a different or absent info
                return reads.merge(n, 1, Integer::sum) == 1 ? base.find(n)
                        : java.util.Optional.of(info(n, InputKind.TEXT, TEXT, "second?"));
            }
            public io.github.dimipaun.besh.api.ShellCommand instantiate(String n, java.util.List<Object> a) {
                throw new UnsupportedOperationException();
            }
        };
        Planner flakyPlanner = new Planner(flaky, allow(Set.of("wipe"), new java.util.ArrayList<>()), limits(8));
        Plan.Ok ok = (Plan.Ok) flakyPlanner.plan("u", script(cmd("wipe"), cmd("wipe")));
        assertThat(ok.confirmations()).extracting(io.github.dimipaun.besh.api.ShellService.Item::prompt)
                .containsExactly("first?", "first?");
        assertThat(reads.get("wipe")).isEqualTo(1);
    }

    @Test
    void denialBeatsInputRedirectError() {
        Planner q = planner(Set.of("src"), info("src", NONE, TEXT, null), info("secret", NONE, TEXT, null));
        Node.Command in = new Node.Command("src", java.util.List.of(),
                java.util.List.of(new Node.Redirect(Node.RedirectKind.IN, false, lit("f"), pos())), pos());
        assertThat(q.plan("u", script(in, cmd("secret")))).isInstanceOf(Plan.Denied.class);
    }

    @Test
    void authorizerAllowedButUnregisteredIsDenied() {
        Planner q = planner(Set.of("ok", "nope"), info("ok", NONE, TEXT, null));
        Plan r = q.plan("u", script(cmd("nope")));
        assertThat(r).isInstanceOf(Plan.Denied.class);
        assertThat(((Plan.Denied) r).commands()).containsExactly("nope");
    }

    @Test
    void walksIfCondition() {
        assertThat(denied(script(new Node.If(cmd("secret"), script(cmd("ok")), null, pos()))).commands())
                .containsExactly("secret");
    }

    /** The commands {@code ok}, {@code txt} and {@code probe}, with {@code pb} as an alias of {@code probe}. */
    private static CommandRegistry aliased() {
        CommandRegistry base = registry(info("ok", NONE, TEXT, null), info("txt", InputKind.TEXT, TEXT, null),
                info("probe", NONE, OutputKind.NONE, "sure?"));
        return new CommandRegistry() {
            public Collection<CommandInfo> commands() { return base.commands(); }
            public Optional<CommandInfo> find(String n) { return base.find(n.equals("pb") ? "probe" : n); }
            public ShellCommand instantiate(String n, List<Object> a) { throw new UnsupportedOperationException(); }
        };
    }

    private static Node.Command readingFile(String name) {
        return new Node.Command(name, List.of(),
                List.of(new Node.Redirect(Node.RedirectKind.IN, false, lit("f"), pos())), pos());
    }

    @Test
    void anAliasIsAuthorizedAndConfirmedByItsCanonicalName() {
        List<String> asked = new ArrayList<>();
        Plan r = new Planner(aliased(), allow(Set.of("probe"), asked), limits(8)).plan("u", script(cmd("pb")));
        assertThat(asked).containsExactly("probe");
        assertThat(((Plan.Ok) r).confirmations()).containsExactly(new Item(Item.Kind.CONFIRM, "probe", "sure?"));
    }

    @Test
    void aDeniedAliasIsReportedAsTyped() {
        List<String> asked = new ArrayList<>();
        Plan r = new Planner(aliased(), allow(Set.of("pb"), asked), limits(8)).plan("u", script(cmd("pb")));
        assertThat(asked).containsExactly("probe");
        assertThat(r).isEqualTo(new Plan.Denied(List.of("pb")));
    }

    @Test
    void kindErrorsNameTheCanonicalCommand() {
        Planner q = new Planner(aliased(), allow(Set.of("ok", "txt", "probe"), new ArrayList<>()), limits(8));
        assertThat(((Plan.Invalid) q.plan("u", script(pipe(cmd("ok"), cmd("pb"))))).message())
                .isEqualTo("'probe' reads no input, so nothing can be piped into it");
        assertThat(((Plan.Invalid) q.plan("u", script(pipe(cmd("pb"), cmd("txt"))))).message())
                .isEqualTo("'probe' produces no output to pipe");
        assertThat(((Plan.Invalid) q.plan("u", script(readingFile("pb")))).message())
                .isEqualTo("'probe' reads no input, so it cannot take an input redirect");
    }

    @Test
    void aDeniedAliasLooksUnknownEvenWhenTheAuthorizerAllowsNamesItDoesNotKnow() {
        Authorizer denyList = new Authorizer() {
            public boolean mayRun(String user, String command) { return !command.equals("probe"); }
            public boolean mayRun(String user, String command, List<Object> args) { return true; }
        };
        Planner q = new Planner(aliased(), denyList, limits(8));
        for (String name : List.of("pb", "nope")) {
            for (Node.Script s : List.of(script(cmd(name)), script(pipe(cmd("ok"), cmd(name))),
                    script(pipe(cmd(name), cmd("txt"))), script(readingFile(name)))) {
                assertThat(q.plan("u", s)).isEqualTo(new Plan.Denied(List.of(name)));
            }
        }
    }

    @Test
    void theAuthorizerIsAskedAboutAnUnregisteredNameToo() {
        List<String> asked = new ArrayList<>();
        new Planner(aliased(), allow(Set.of(), asked), limits(8)).plan("u", script(cmd("nosuch")));
        assertThat(asked).containsExactly("nosuch");
    }
}
