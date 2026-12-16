package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.engine.plan.Plan;
import io.github.dimipaun.besh.engine.plan.Planner;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.Limits;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The tree height ceiling: what the parser lets through, the Planner must plan on a small stack. */
class ParserHeightTest {
    private static final ScriptParser MAX = new ScriptParser(ParseSupport.limits(64, 1 << 20));
    private static final long SMALL_STACK = 512 * 1024;

    /** One nesting level of the PoC: a 63-link elif chain whose last condition holds a 62-long && chain and the next level. */
    private static String level(String next) {
        return "if a; then b; " + "elif a; then b; ".repeat(62) + "elif c $(" + next + ") " + "&& a ".repeat(62) + "; then b; fi";
    }

    private static String poc(int levels) {
        String s = "x";
        for (int i = 0; i < levels; i++) {
            s = level(s);
        }
        return s;
    }

    private static Planner planner() {
        CommandRegistry registry = new CommandRegistry() {
            public Collection<CommandInfo> commands() { return List.of(); }
            public Optional<CommandInfo> find(String n) {
                return Optional.of(new CommandInfo(n, List.of(), InputKind.NONE, OutputKind.TEXT, Optional.empty()));
            }
            public ShellCommand instantiate(String n, List<Object> a) { throw new UnsupportedOperationException(); }
        };
        Authorizer all = new Authorizer() {
            public boolean mayRun(String u, String c) { return true; }
            public boolean mayRun(String u, String c, List<Object> a) { return true; }
        };
        Limits lim = (Limits) Proxy.newProxyInstance(Limits.class.getClassLoader(), new Class<?>[] {Limits.class},
                (p, m, a) -> m.getName().equals("maxPipelineDepth") ? (Object) 8 : null);
        return new Planner(registry, all, lim);
    }

    /** Plans on a thread with a small stack; returns the Throwable it died with, or null. */
    private static Throwable planOnSmallStack(Node.Script s) throws InterruptedException {
        AtomicReference<Throwable> out = new AtomicReference<>();
        Thread t = new Thread(null, () -> {
            try {
                assertThat(planner().plan("u", s)).isInstanceOf(Plan.Ok.class);
            } catch (Throwable e) {
                out.set(e);
            }
        }, "small-stack", SMALL_STACK);
        t.start();
        t.join();
        return out.get();
    }

    @Test
    void theDeepPocIsRejectedAtParseTimeAndNeverReachesThePlanner() {
        var e = fail(poc(16));
        assertThat(e.getMessage()).contains("script nests too deeply");
        assertThat(e.position().line()).isEqualTo(1);
    }

    @Test
    void aScriptAcceptedByTheParserPlansOnASmallStack() throws Exception {
        for (int levels = 1; levels <= 16; levels++) {
            Node.Script s;
            try {
                s = parse(poc(levels));
            } catch (io.github.dimipaun.besh.lang.ParseException e) {
                continue; // refused: the planner never sees it
            }
            assertThat(planOnSmallStack(s)).as("levels=" + levels).isNull();
        }
    }

    /** {@code levels} nested substitutions, each the leftmost link of a {@code chain}-long {@code &&} chain. */
    private static String nest(int levels, int chain) {
        String s = "a";
        for (int i = 0; i < levels; i++) {
            s = "echo $(" + s + ") " + "&& a ".repeat(chain);
        }
        return s;
    }

    private static Node.Script ofHeight(int height) {
        for (int levels = 1; levels <= 64; levels++) {
            for (int chain = 0; chain < Ctx.MAX_CHAIN; chain++) {
                try {
                    Node.Script s = MAX.parse(nest(levels, chain));
                    if (ScriptParser.height(s) == height) {
                        return s;
                    }
                } catch (io.github.dimipaun.besh.lang.ParseException e) {
                    // over the ceiling: not this shape
                }
            }
        }
        return null;
    }

    @Test
    void aScriptExactlyAtTheCeilingParsesAndPlansOnASmallStack() throws Exception {
        Node.Script at = ofHeight(ScriptParser.MAX_TREE_HEIGHT);
        assertThat(at).as("a script of height " + ScriptParser.MAX_TREE_HEIGHT).isNotNull();
        assertThat(planOnSmallStack(at)).isNull();
    }

    @Test
    void oneAboveTheCeilingIsRejected() {
        // 31 levels with a 63-long chain each: inside every per-construct cap, far above the ceiling
        assertThat(fail(nest(31, 63)).getMessage()).contains("script nests too deeply");
    }
}
