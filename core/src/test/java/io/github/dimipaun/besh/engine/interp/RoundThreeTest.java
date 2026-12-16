package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Round-3 findings. Limits are small so a regression fails a named assertion instead of exhausting the test JVM:
 * the peak hook reports the most bytes any capture held live (package-private, {@link Interpreter#peakCapture}).
 */
@Timeout(60)
class RoundThreeTest {
    static final long VAR = 64 * 1024;
    Kit k = new Kit();

    private void limits(long var) {
        k.limits = DefaultLimits.builder().maxVariableBytes(var).build();
    }

    private static Word cap() {
        return subst(pipe(cmd("cat", List.of(in("f", true)))));
    }

    /** Runs with {@code @f} = {@code lines} empty lines; the kit's interpreter keeps the peak hook. */
    private Interpreter.Result run(int lines, Node... st) throws Exception {
        String h = k.upload("\n".repeat(lines));
        return k.run(Map.of(), Map.of("f", h), Set.of(), st);
    }

    private Interpreter hold;

    private Interpreter.Result runKeep(int lines, Node... st) throws Exception {
        hold = k.interpreter();
        String h = k.upload("\n".repeat(lines));
        return hold.run(new Script(List.of(st), pos()), new Interpreter.Request("alice", Map.of(), Map.of("f", h), Set.of(),
                Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
    }

    private void refused(Interpreter.Result r, long var) {
        assertThat(r.status()).as("the doomed capture is refused").isNotZero();
        assertThat(k.errs).as("a size error").anyMatch(e -> e.contains("size limit") || e.contains("capture limit"));
        assertThat(hold.peakCapture.get()).as("peak live captured bytes within the budget").isLessThanOrEqualTo(var);
    }

    @Test
    void oneCaptureOfEmptyLinesIsRefusedBeforeItIsBuilt() throws Exception {
        limits(VAR);
        refused(runKeep(100_000, set("x", cap())), VAR);
    }

    @Test
    void theMegabytePocAtDefaultLimitsIsRefused() throws Exception { // the others above are the same at small limits
        refused(runKeep(1_000_000, set("x", cap()), p("true", cap(), cap())), DefaultLimits.defaults().maxVariableBytes());
    }

    @Test
    void twoCapturesInOneWordListShareTheBudget() throws Exception {
        limits(VAR);
        refused(runKeep(500, p("true", cap(), cap())), VAR); // 500 lines fit once, not twice
        assertThat(k.ran).as("true never ran").noneMatch(r -> r.startsWith("true"));
    }

    @Test
    void aCaptureStopsAtWhatTheStoreHasLeft() throws Exception {
        limits(VAR);
        refused(runKeep(400, set("x", cap()), p("true", cap())), VAR);
    }

    @Test
    void nestedCapturesFourDeepAreRefused() throws Exception {
        limits(VAR);
        Word w = cap();
        for (int i = 0; i < 4; i++) {
            w = subst(p("echo", w));
        }
        refused(runKeep(100_000, set("x", w)), VAR);
    }

    @Test
    void splitOverALongCommaStringIsRefused() {
        limits(4 * VAR);
        k.def("split", (in, out, ctx, a) -> {
            for (String s : String.valueOf(a.get(0)).split(",", -1)) {
                if (!out.emit(Record.text(s))) {
                    break;
                }
            }
            return 0;
        });
        List<Node> st = new ArrayList<>();
        st.add(set("s", lit(",")));
        for (int i = 0; i < 17; i++) {
            st.add(set("s", dq(v("s"), v("s"))));
        }
        hold = k.interpreter();
        st.add(set("x", subst(p("split", var("s")))));
        var r = hold.run(new Script(st, pos()), new Interpreter.Request("alice", Map.of(), Map.of(), Set.of(),
                Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        refused(r, 4 * VAR);
    }

    @Test
    void anOutOfMemoryErrorEndsTheRunWithAFixedStatus() {
        k.def("oom", (in, out, ctx, a) -> { throw new OutOfMemoryError("secret-detail"); });
        var r = k.run(set("x", lit("kept")), p("oom"));
        assertThat(r.status()).isEqualTo(1);
        assertThat(k.errs).anyMatch(e -> e.contains("out of resources")).noneMatch(e -> e.contains("secret-detail"));
        assertThat(r.variables()).isEmpty();
    }

    @Test
    void concatStopsInsideTheLoop() {
        limits(VAR);
        List<Node> st = new ArrayList<>(List.of(set("a", lit("x"))));
        for (int i = 0; i < 14; i++) {
            st.add(set("a", dq(v("a"), v("a")))); // 16 KB
        }
        WordPart[] ps = new WordPart[200]; // 3.2 MB if the loop did not stop
        Arrays.fill(ps, v("a"));
        st.add(set("b", word(ps)));
        hold = k.interpreter();
        var r = hold.run(new Script(st, pos()), new Interpreter.Request("alice", Map.of(), Map.of(), Set.of(),
                Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).anyMatch(e -> e.contains("size limit"));
        assertThat(hold.peakConcat.get()).as("longest concatenation ever built").isLessThanOrEqualTo(VAR + 16 * 1024 + 8);
    }

    @Test
    void nestedLoopsShareOneRunWideBudget() {
        k.limits = DefaultLimits.builder().maxLoopIterations(100).build();
        Word items = word(new ListLiteral(java.util.stream.IntStream.range(0, 30).mapToObj(i -> lit("i" + i)).toList(), pos()));
        var inner = new For("j", List.of(items), script(p("true")), pos());
        var r = k.run(new For("i", List.of(items), script(inner), pos()));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).anyMatch(e -> e.contains("iteration limit"));
    }

    @Test
    void eachElementsCountAgainstTheSameBudget() {
        k.limits = DefaultLimits.builder().maxLoopIterations(50).build();
        k.def("each", (in, out, ctx, a) -> {
            int st = 0;
            for (Record r = in.read(); r != null; r = in.read()) {
                st |= ctx.runBlock((Block) a.get(0), Map.of("it", r.line()), out);
            }
            return st;
        });
        List<Node> src = new ArrayList<>();
        var r = k.run(pipe(cmd("echo", lit("a"), lit("b"), lit("c")), cmd("each", block(p("true")))),
                pipe(cmd("echo", lit("a")), cmd("each", block(p("true")))));
        assertThat(r.status()).isZero(); // 4 elements are under 50
        Word[] many = new Word[60];
        Arrays.fill(many, lit("z"));
        k.errs.clear();
        r = k.run(pipe(cmd("echo", many), cmd("each", block(p("true")))));
        assertThat(k.errs).anyMatch(e -> e.contains("iteration limit"));
    }

    @Test
    void eachMeasuresAVariableOnceNotPerItem() {
        k.def("each", (in, out, ctx, a) -> {
            int st = 0;
            for (Record r = in.read(); r != null; r = in.read()) {
                st |= ctx.runBlock((Block) a.get(0), Map.of("it", r.line()), out);
            }
            return st;
        });
        Word[] items = new Word[3000];
        Arrays.fill(items, lit("v"));
        Word[] feed = new Word[2000];
        Arrays.fill(feed, lit("z"));
        java.util.concurrent.atomic.AtomicLong walks = new java.util.concurrent.atomic.AtomicLong();
        io.github.dimipaun.besh.record.RecordSize.walkHook = walks::addAndGet;
        try {
            var r = k.run(set("big", word(new ListLiteral(List.of(items), pos()))),
                    pipe(cmd("echo", feed), cmd("each", block(p("true", var("big"))))));
            assertThat(r.status()).isZero();
        } finally {
            io.github.dimipaun.besh.record.RecordSize.walkHook = null;
        }
        assertThat(walks.get()).as("nodes walked").isLessThan(200_000);
    }

    @Test
    void aWaiterOnASharedUploadStopsWhenCancelled() throws Exception {
        String h = k.upload("x");
        k.gate = new java.util.concurrent.CountDownLatch(1);
        boolean[] cancel = {false};
        Session s = new Session(k.interpreter(), new Interpreter.Request("alice", Map.of(), Map.of("f", h), Set.of(),
                Instant.now().plus(Duration.ofMinutes(1)), () -> cancel[0]));
        Thread owner = new Thread(() -> s.stageInput("f", pos()));
        owner.start();
        while (!k.stagerCalls.contains("openForReading")) {
            Thread.sleep(10);
        }
        cancel[0] = true;
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertThatCode(() -> s.stageInput("f", pos()))
                    .isInstanceOf(ScriptError.class).hasMessageContaining("cancelled"));
        } finally {
            k.gate.countDown();
            owner.join();
        }
    }
}
