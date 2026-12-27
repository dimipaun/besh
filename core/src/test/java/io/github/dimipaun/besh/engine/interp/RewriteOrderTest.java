package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.spi.Authorizer;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

/** The run-time order: expand, find, rewrite, authorize, bind. The fake registry knows {@code probe}, alias {@code pb}. */
class RewriteOrderTest {
    private final Kit k = new Kit();
    private final List<String> calls = new ArrayList<>(); // every step in order
    private final List<List<Object>> lists = new ArrayList<>(); // the list each consumer got
    private boolean refuseNew;
    private RuntimeException rewriteFails;
    private RuntimeException bindFails;
    private RuntimeException findFails;
    private RuntimeException explained;

    private final CommandRegistry registry = new CommandRegistry() {
        public Collection<CommandInfo> commands() { return List.of(); }
        public Optional<CommandInfo> find(String n) {
            calls.add("find " + n);
            if (findFails != null) throw findFails;
            return k.registry.find(n.equals("pb") ? "probe" : n);
        }
        public List<Object> rewrite(String n, List<Object> args) {
            calls.add("rewrite " + n + " " + args);
            if (rewriteFails != null) throw rewriteFails;
            List<Object> out = new ArrayList<>(args);
            out.replaceAll(a -> "--old".equals(a) ? "--new" : a);
            return out;
        }
        public String explain(String n, RuntimeException e) {
            explained = e;
            return "explained for " + n;
        }
        public ShellCommand instantiate(String n, List<Object> args) {
            calls.add("bind " + n + " " + args);
            lists.add(args);
            if (bindFails != null) throw bindFails;
            return k.registry.instantiate(n, args);
        }
    };

    private final Authorizer authorizer = new Authorizer() {
        public boolean mayRun(String user, String c) { return k.authorizer.mayRun(user, c); }
        public boolean mayRun(String user, String c, List<Object> args) {
            calls.add("authorize " + c + " " + args);
            lists.add(args);
            return k.authorizer.mayRun(user, c, args) && !(refuseNew && args.contains("--new"));
        }
    };

    RewriteOrderTest() {
        k.def("probe", (in, out, ctx, a) -> { lists.add(ctx.rawArgs()); return 0; });
    }

    private int run(Map<String, Object> vars, Node... statements) {
        return new Interpreter(registry, k.executor, k.stager, authorizer, k.auditor, k.limits).run(script(statements),
                new Interpreter.Request("alice", vars, Map.of(), Set.of(), Instant.now().plusSeconds(60), () -> false), k.out).status();
    }

    @Test
    void theOrderIsFindRewriteAuthorizeBindUnderTheCanonicalName() {
        assertThat(run(Map.of("v", "--old"), p("pb", var("v")))).isZero();
        assertThat(calls).containsExactly("find pb", "rewrite probe [--old]", "authorize probe [--new]", "bind probe [--new]");
        assertThat(k.audit).singleElement().satisfies(e -> {
            assertThat(e.command()).isEqualTo("probe");
            assertThat(e.args()).isEqualTo(List.of("--new"));
        });
    }

    @Test
    void theAuthorizerTheBinderAndRawArgsGetTheSameValues() {
        run(Map.of(), p("probe", lit("--old"), block(p("echo"))));
        assertThat(lists).hasSize(3).allSatisfy(l -> {
            assertThat(l.get(0)).isEqualTo("--new");
            assertThat(l.get(1)).isSameAs(lists.get(0).get(1)); // the block
        });
        assertThat(lists.get(1)).isSameAs(lists.get(0));
        assertThat(k.audit.get(0).args()).isSameAs(lists.get(0));
    }

    @Test
    void anAuthorizerThatRefusesTheNewSpellingRefusesTheOldOneToo() {
        refuseNew = true;
        assertThat(run(Map.of(), p("probe", lit("--new")))).isEqualTo(127);
        assertThat(run(Map.of(), p("probe", lit("--old")))).isEqualTo(127);
        assertThat(calls).noneMatch(c -> c.startsWith("bind"));
        assertThat(k.audit).isEmpty();
    }

    @Test
    void aFailingRewriteAsksNobodyAndShowsOnlyTheExplanation() {
        rewriteFails = new IllegalStateException("secret-arg");
        var c = cmd("pb", lit("secret-arg"));
        assertThat(run(Map.of(), pipe(c))).isEqualTo(1);
        assertThat(calls).containsExactly("find pb", "rewrite probe [secret-arg]");
        assertThat(k.errs).containsExactly(c.position() + ": probe: explained for probe");
        assertThat(explained).isSameAs(rewriteFails);
        assertThat(k.audit).isEmpty();
    }

    @Test
    void aBindErrorShowsOnlyTheExplanation() {
        bindFails = new IllegalArgumentException("secret-arg");
        var c = cmd("pb", lit("secret-arg"));
        assertThat(run(Map.of(), pipe(c))).isEqualTo(1);
        assertThat(k.errs).containsExactly(c.position() + ": probe: explained for probe");
        assertThat(explained).isSameAs(bindFails);
    }

    @Test
    void aDenialShowsTheNameAsTyped() {
        k.denied.add("probe");
        var c = cmd("pb");
        assertThat(run(Map.of(), pipe(c))).isEqualTo(127);
        assertThat(k.errs).containsExactly(c.position() + ": not available: pb");
    }

    @Test
    void anUnknownCommandIsNotRewrittenButStillAsksTheAuthorizer() {
        var c = cmd("nosuch", lit("--old"));
        assertThat(run(Map.of(), pipe(c))).isEqualTo(127);
        assertThat(calls).containsExactly("find nosuch", "authorize nosuch [--old]");
        assertThat(k.errs).containsExactly(c.position() + ": not available: nosuch");
    }

    @Test
    void aLookupThatThrowsLooksLikeAnUnknownCommand() {
        findFails = new IllegalStateException("secret-detail");
        var c = cmd("probe");
        assertThat(run(Map.of(), pipe(c))).isEqualTo(127);
        assertThat(calls).containsExactly("find probe", "authorize probe []");
        assertThat(k.errs).containsExactly(c.position() + ": not available: probe");
    }
}
