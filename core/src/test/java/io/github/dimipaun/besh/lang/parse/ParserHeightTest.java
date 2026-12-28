package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.parse;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.engine.interp.Interpreter;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.FileStager;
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

    @Test
    void timeAddsOneLevelAndDoesNotHideItsBody() {
        assertThat(ScriptParser.height(parse("time echo a"))).isEqualTo(ScriptParser.height(parse("echo a")) + 1);
    }

    @Test
    void theCeilingIs256() {
        assertThat(ScriptParser.MAX_TREE_HEIGHT).isEqualTo(256);
    }

    @Test
    void oneAboveTheCeilingIsRejected() {
        // 31 levels with a 63-long chain each: inside every per-construct cap, far above the ceiling
        assertThat(fail(nest(31, 63)).getMessage()).contains("script nests too deeply");
        // the worst shape at exactly 257: the one at 256 plus one more && link
        int[] at = worstShapeAtCeiling();
        String src = worst(at[0], at[1] + 1);
        var e = org.junit.jupiter.api.Assertions.assertThrows(io.github.dimipaun.besh.lang.ParseException.class, () -> MAX.parse(src));
        assertThat(e.getMessage()).contains("script nests too deeply");
    }

    /** The costliest shape found for the stack: a double-quoted word with a substitution, nested {@code levels} deep. */
    private static String worst(int levels, int links) {
        String s = "a" + " && a".repeat(links);
        for (int i = 0; i < levels; i++) {
            s = "echo a\"b$(" + s + ")c\"d";
        }
        return s;
    }

    /** {levels, links} of a worst-shape script whose height is exactly the ceiling (most levels first). */
    private static int[] worstShapeAtCeiling() {
        for (int levels = 64; levels >= 1; levels--) {
            for (int links = 0; links < Ctx.MAX_CHAIN; links++) {
                try {
                    if (ScriptParser.height(MAX.parse(worst(levels, links))) == ScriptParser.MAX_TREE_HEIGHT) {
                        return new int[] {levels, links};
                    }
                } catch (io.github.dimipaun.besh.lang.ParseException e) {
                    // over the ceiling or a cap
                }
            }
        }
        throw new AssertionError("no worst-shape script of height " + ScriptParser.MAX_TREE_HEIGHT);
    }

    @Test
    void aScriptExactlyAtTheCeilingParsesAndPlansOnASmallStack() throws Exception {
        int[] at = worstShapeAtCeiling();
        assertThat(at[0]).as("mostly nesting, not chain").isGreaterThan(30);
        assertThat(planOnSmallStack(MAX.parse(worst(at[0], at[1])))).isNull();
    }

    @Test
    void theWorstShapeAtTheCeilingRunsThroughTheInterpreterOnASmallStack() throws Exception {
        int[] at = worstShapeAtCeiling();
        Node.Script s = MAX.parse(worst(at[0], at[1]));
        AtomicReference<Object> out = new AtomicReference<>();
        Thread t = new Thread(null, () -> {
            try {
                out.set(interpreter().run(s, new Interpreter.Request("u", java.util.Map.of(), java.util.Map.of(),
                        java.util.Set.of(), java.time.Instant.now().plus(java.time.Duration.ofMinutes(1)), () -> false),
                        new Output() {
                            public boolean emit(Record r) { return true; }
                            public boolean print(String l) { return true; }
                            public void err(String m) { }
                        }));
            } catch (Throwable e) {
                out.set(e);
            }
        }, "small-stack-interp", SMALL_STACK);
        t.start();
        t.join();
        assertThat(out.get()).isInstanceOf(Interpreter.Result.class);
        assertThat(((Interpreter.Result) out.get()).status()).isZero();
    }

    /** Every command exists and succeeds silently; the point is the recursion, not the work. */
    private static Interpreter interpreter() {
        CommandRegistry registry = new CommandRegistry() {
            public Collection<CommandInfo> commands() { return List.of(); }
            public Optional<CommandInfo> find(String n) {
                return Optional.of(new CommandInfo(n, List.of(), InputKind.ANY, OutputKind.ANY, Optional.empty()));
            }
            public ShellCommand instantiate(String n, List<Object> a) { return (in, o, ctx) -> 0; }
        };
        Executor exec = (stages, o, pipefail) -> {
            int st = 0;
            for (Executor.Stage g : stages) {
                st = g.command().run(null, o, g.context());
            }
            return st;
        };
        Authorizer all = new Authorizer() {
            public boolean mayRun(String u, String c) { return true; }
            public boolean mayRun(String u, String c, List<Object> a) { return true; }
        };
        Auditor auditor = new Auditor() {
            public void request(RequestEntry e) { }
            public void command(CommandEntry e) { }
        };
        FileStager stager = (FileStager) Proxy.newProxyInstance(FileStager.class.getClassLoader(),
                new Class<?>[] {FileStager.class}, (p, m, a) -> null);
        return new Interpreter(registry, exec, stager, all, auditor, DefaultLimits.defaults());
    }
}
