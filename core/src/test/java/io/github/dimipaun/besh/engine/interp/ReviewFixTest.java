package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class ReviewFixTest {
    Kit k = new Kit();

    private static Word many(int n, WordPart one) {
        List<WordPart> ps = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ps.add(one);
        }
        return word(ps.toArray(new WordPart[0]));
    }

    private static Word listOf(int n, String var) {
        List<Word> items = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            items.add(var(var));
        }
        return word(new ListLiteral(items, pos()));
    }

    private Interpreter.Request req(Map<String, String> files, java.util.function.BooleanSupplier cancelled) {
        return new Interpreter.Request("alice", Map.of(), files, Set.of(), Instant.now().plus(Duration.ofMinutes(1)), cancelled);
    }

    // ---- 1: value building is bounded while it is built ----
    @Test
    void concatStopsAtTheLimit() {
        k.limits = DefaultLimits.builder().maxVariableBytes(1000).build();
        var r = k.run(set("a", lit("x".repeat(100))), p("echo", many(500, v("a"))));
        assertThat(r.status()).isNotZero();
        assertThat(k.lines).isEmpty();
        assertThat(k.errs).anyMatch(e -> e.contains("size limit"));
    }

    @Test
    void doublingThenFanOutIsFatalNotOutOfMemory() {
        k.limits = DefaultLimits.builder().maxVariableBytes(1 << 16).build();
        var r = k.run(set("a", lit("x")), set("a", word(v("a"), v("a"))), set("a", word(v("a"), v("a"))),
                set("a", word(v("a"), v("a"))), set("a", word(v("a"), v("a"))), set("b", many(5000, v("a"))), p("echo", lit("after")));
        assertThat(r.variables()).doesNotContainKey("b");
        assertThat(k.lines).isEmpty(); // fatal: nothing after runs
        assertThat(k.errs).anyMatch(e -> e.contains("size limit"));
    }

    @Test
    void listOfRefsIsBoundedAsAnArgument() {
        k.limits = DefaultLimits.builder().maxVariableBytes(1000).build();
        var r = k.run(set("a", lit("x".repeat(100))), p("rec", listOf(500, "a")));
        assertThat(r.status()).isNotZero();
        assertThat(k.ran).isEmpty();
        assertThat(k.errs).anyMatch(e -> e.contains("size limit"));
    }

    @Test
    void totalOfAllArgumentsIsBounded() {
        k.limits = DefaultLimits.builder().maxVariableBytes(1000).build();
        List<Word> args = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            args.add(var("a"));
        }
        var r = k.run(set("a", lit("x".repeat(100))), p("echo", args.toArray(new Word[0])));
        assertThat(r.status()).isNotZero();
        assertThat(k.ran).isEmpty();
        assertThat(k.authChecks).isEmpty();
    }

    @Test
    void sharedStructureDoesNotHideItsLogicalSize() {
        k.limits = DefaultLimits.builder().maxVariableBytes(1000).build();
        Word dbl = word(new ListLiteral(List.of(var("a"), var("a")), pos()));
        List<Node> st = new ArrayList<>(List.of(set("a", lit("x".repeat(50)))));
        for (int i = 0; i < 40; i++) { // 2^40 logical elements, a few references in memory
            st.add(set("a", dbl));
        }
        var r = k.run(st.toArray(new Node[0]));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).anyMatch(e -> e.contains("size limit"));
    }

    // ---- 2: capture bound counts the NDJSON newline ----
    @Test
    void emptyLinesCountTowardsTheCaptureLimit() {
        k.limits = DefaultLimits.builder().maxCaptureBytes(10).build();
        AtomicInteger emitted = new AtomicInteger();
        k.def("blank", (in, out, ctx, a) -> {
            for (int i = 0; i < 200_000 && out.print(""); i++) {
                emitted.incrementAndGet();
            }
            return 0;
        });
        var r = k.run(set("x", subst(p("blank"))));
        assertThat(r.status()).isNotZero();
        assertThat(emitted.get()).isLessThanOrEqualTo(10);
        assertThat(k.errs).anyMatch(e -> e.contains("capture limit"));
    }

    // ---- 3: a failed close is a failure, not a silent loss ----
    @Test
    void quotaEnforcedAtCloseFailsTheCommand() {
        k.limits = DefaultLimits.builder().maxStagedObjectBytes(20).maxStagedBytesPerUser(20).build();
        k.real = new InMemoryFileStager(new byte[32], k.limits, "http://x", Duration.ofMinutes(5), Clock.systemUTC());
        var r = k.run(Map.of(), Set.of("errexit"), cmd("echo", List.of(out("x", true)), lit("aaaaaaaaaaaa")), // plain lines: 13 bytes each, over the 20-byte user quota together
                cmd("echo", List.of(out("y", true)), lit("bbbbbbbbbbbb")), p("echo", lit("after")));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).anyMatch(e -> e.contains("cannot write the redirect target"));
        assertThat(k.lines).doesNotContain("after");
        assertThat(r.downloads()).containsKey("x").doesNotContainKey("y");
    }

    // ---- 4: the session is thread safe ----
    @Test
    void sessionSurvivesConcurrentStagingAndDownloads() throws Exception {
        String h = k.upload("{\"line\":\"hi\"}\n");
        Session s = new Session(k.interpreter(), req(Map.of("a", h), () -> false));
        int n = 32;
        ExecutorService ex = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int id = i;
            fs.add(ex.submit(() -> {
                go.await();
                String name = s.stageInput("a", pos());
                s.outputTarget("o" + (id % 4), pos()).close();
                return name;
            }));
        }
        go.countDown();
        Set<String> names = new HashSet<>();
        for (Future<String> f : fs) {
            names.add(f.get());
        }
        ex.shutdown();
        assertThat(names).hasSize(1);
        assertThat(s.downloads()).hasSize(4);
    }

    @Test
    void twoConcurrentBlocksStageAndWriteTheSameNames() throws Exception {
        String h = k.upload("{\"line\":\"hi\"}\n");
        k.def("par", (in, out, ctx, a) -> {
            ExecutorService ex = Executors.newFixedThreadPool(2);
            try {
                List<Future<Integer>> fs = new ArrayList<>();
                for (Object b : a) {
                    fs.add(ex.submit(() -> ctx.runBlock((Block) b, Map.of(), out)));
                }
                int st = 0;
                for (Future<Integer> f : fs) {
                    st |= f.get();
                }
                return st;
            } catch (Exception e) {
                return 99;
            } finally {
                ex.shutdown();
            }
        });
        Word blk = block(cmd("cat", List.of(in("a", true), out("b", true))));
        var r = k.run(Map.of(), Map.of("a", h), Set.of(), p("par", blk, blk));
        assertThat(r.status()).isZero();
        assertThat(r.downloads()).containsOnlyKeys("b");
        assertThat(k.stagerCalls.stream().filter(c -> c.startsWith("create:in-")).count()).isEqualTo(1);
    }

    // ---- 5: depth units match the parser ----
    private static Node chain(int terms, boolean and) {
        Node cur = p("true");
        for (int i = 1; i < terms; i++) {
            cur = and ? and(cur, p("true")) : or(p("false"), cur);
        }
        return cur;
    }

    @Test
    void longListChainsAndElifChainsRun() {
        var r = k.run(chain(64, true), chain(64, false));
        assertThat(r.status()).isZero();
        assertThat(k.errs).isEmpty();
        If cur = new If(p("true"), script(p("echo", lit("deep"))), null, pos());
        for (int i = 1; i < 64; i++) {
            cur = new If(p("false"), script(p("true")), script(cur), pos());
        }
        assertThat(k.run(cur).status()).isZero();
        assertThat(k.lines).containsExactly("deep");
    }

    @Test
    void literalNestingAtTheParsersMaximumRuns() {
        int max = k.limits.maxLiteralNestingDepth();
        Word w = lit("x");
        for (int i = 0; i < max; i++) {
            w = word(new ListLiteral(List.of(w), pos()));
        }
        var r = k.run(p("rec", w));
        assertThat(r.status()).isZero();
        assertThat(k.errs).isEmpty();
    }

    @Test
    void aHostCommandThatOverflowsTheStackIsTheFixedNestedTooDeeplyRefusal() {
        k.def("so", (in, out, ctx, a) -> { throw new StackOverflowError(); });
        var r = k.run(p("so"));
        assertThat(r.status()).isEqualTo(1);
        assertThat(k.errs).hasSize(1).allMatch(e -> e.endsWith(": so: nested too deeply"));
        assertThat(k.audit).hasSize(1);
        assertThat(k.audit.get(0).status()).isEqualTo(1);
    }

    @Test
    void veryDeepListChainStopsCleanly() {
        Node cur = p("true");
        for (int i = 0; i < 20_000; i++) {
            cur = and(cur, p("true"));
        }
        var r = k.run(cur);
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).as(k.errs.toString()).isNotEmpty();
        assertThat(k.errs.get(0)).as(k.errs.toString()).contains("nested too deeply");
    }

    @Test
    void aHostCommandThatEmbedsABlockInARecordIsDepthBounded() {
        k.def("loop", (in, out, ctx, a) -> ctx.runBlock((Block) a.get(0), Map.of("b", a.get(0)), out));
        var r = k.run(set("b", block(p("loop", var("b")))), p("loop", var("b")));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).as(k.errs.toString()).anyMatch(e -> e.contains("nested too deeply"));
    }

    // ---- 6: robustness ----
    @Test
    void aThrowingAuthorizerIsADeny() {
        var i = new Interpreter(k.registry, k.executor, k.stager, new Authorizer() {
            public boolean mayRun(String u, String c) { throw new IllegalStateException("secret"); }
            public boolean mayRun(String u, String c, List<Object> a) { throw new IllegalStateException("secret"); }
        }, k.auditor, k.limits);
        var r = i.run(script(p("echo", lit("a"))), req(Map.of(), () -> false), k.out);
        assertThat(r.status()).isEqualTo(127);
        assertThat(k.errs).singleElement().asString().contains("not available").doesNotContain("secret");
        assertThat(k.ran).isEmpty();
    }

    @Test
    void cancelBetweenStatementsIs124() {
        AtomicInteger n = new AtomicInteger();
        var r = k.interpreter().run(script(p("true"), p("true"), p("echo", lit("no"))), req(Map.of(), () -> n.incrementAndGet() > 2), k.out);
        assertThat(r.status()).isEqualTo(124);
        assertThat(k.lines).isEmpty();
    }

    @Test
    void bindFailureDoesNotOpenTheRedirectTarget() {
        var i = new Interpreter(new CommandRegistry() {
            public Collection<CommandInfo> commands() { return List.of(); }
            public Optional<CommandInfo> find(String n) { return k.registry.find("echo"); }
            public ShellCommand instantiate(String n, List<Object> a) { throw new IllegalArgumentException("bad"); }
        }, k.executor, k.stager, k.authorizer, k.auditor, k.limits);
        var res = i.run(script(cmd("echo", List.of(out("keep", false)), lit("v")), cmd("echo", List.of(out("o", true)), lit("v"))),
                req(Map.of(), () -> false), k.out);
        assertThat(k.stagerCalls).noneMatch(c -> c.startsWith("create:"));
        assertThat(res.downloads()).isEmpty();
    }

    @Test
    void aSecondOutputRedirectIsRejected() {
        var r = k.run(cmd("echo", List.of(out("a", false), out("b", false)), lit("v")));
        assertThat(r.status()).isNotZero();
        assertThat(k.stagerCalls).noneMatch(c -> c.startsWith("create:"));
    }
}
