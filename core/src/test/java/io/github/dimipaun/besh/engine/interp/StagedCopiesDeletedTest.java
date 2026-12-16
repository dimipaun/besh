package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.lang.ast.Node.Script;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** Every {@code in-<uuid>} copy a request made is deleted when the request ends, however it ends. */
class StagedCopiesDeletedTest {
    private final Kit k = new Kit();
    private final AtomicBoolean cancel = new AtomicBoolean();
    private final List<String> seenDuringRun = new ArrayList<>();

    private List<String> inCopies() {
        return k.real.names("alice").stream().filter(n -> n.startsWith("in-")).toList();
    }

    private Interpreter.Result run(String handle, io.github.dimipaun.besh.lang.ast.Node stmt) {
        return k.interpreter().run(new Script(List.of(stmt), pos()),
                new Interpreter.Request("alice", Map.of(), Map.of("a", handle), Set.of(),
                        Instant.now().plus(Duration.ofMinutes(1)), cancel::get), k.out);
    }

    private void watch(String cmd, int status) {
        k.def(cmd, (in, out, ctx, a) -> { seenDuringRun.addAll(inCopies()); cancel.set(cmd.equals("stop")); return status; });
    }

    @Test
    void goneAfterSuccess() throws IOException {
        watch("seen", 0);
        run(k.upload("x"), pipe(cmd("seen", List.of(in("a", true)))));
        assertThat(seenDuringRun).as("the copy existed during the run").hasSize(1);
        assertThat(inCopies()).as("copy left after success").isEmpty();
    }

    @Test
    void goneAfterAFailingScript() throws IOException {
        watch("seen", 1);
        var r = run(k.upload("x"), pipe(cmd("seen", List.of(in("a", true)))));
        assertThat(r.status()).isNotZero();
        assertThat(seenDuringRun).hasSize(1);
        assertThat(inCopies()).as("copy left after failure").isEmpty();
    }

    @Test
    void goneAfterACancelledRun() throws IOException {
        watch("stop", 0);
        run(k.upload("x"), pipe(cmd("stop", List.of(in("a", true)))));
        assertThat(seenDuringRun).hasSize(1);
        assertThat(inCopies()).as("copy left after cancel").isEmpty();
    }

    @Test
    void goneAfterAnExceptionFromTheExecutor() throws IOException {
        var it = new Interpreter(k.registry, (stages, o, pf) -> {
            seenDuringRun.addAll(inCopies());
            throw new IllegalStateException("boom");
        }, k.stager, k.authorizer, k.auditor, k.limits);
        k.def("x", (in, out, ctx, a) -> 0);
        it.run(new Script(List.of(pipe(cmd("x", List.of(in("a", true))))), pos()),
                new Interpreter.Request("alice", Map.of(), Map.of("a", k.upload("x")), Set.of(),
                        Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        assertThat(inCopies()).as("copy left after an executor exception").isEmpty();
    }

    @Test
    void goneAfterAnUploadRefusedForSize() throws IOException {
        // the upload takes 3 of the user's 5 bytes, so its 3-byte copy is refused by the quota
        k.real = new InMemoryFileStager(new byte[32], DefaultLimits.builder().maxStagedObjectBytes(5).maxStagedBytesPerUser(5).build(),
                "http://x", Duration.ofMinutes(5), Clock.systemUTC());
        watch("seen", 0);
        run(k.upload("abc"), pipe(cmd("seen", List.of(in("a", true)))));
        assertThat(k.errs).anyMatch(e -> e.contains("cannot read the upload"));
        assertThat(seenDuringRun).as("the copy never completed").isEmpty();
        assertThat(inCopies()).as("copy left after a refused upload").isEmpty();
    }

    @Test
    void outputsADownloadNeedsAreKept() throws IOException {
        watch("seen", 0);
        var r = run(k.upload("x"), pipe(cmd("echo", List.of(out("a", true)), lit("1"))));
        assertThat(r.downloads()).containsKey("a");
        assertThat(k.real.names("alice")).contains(r.downloads().get("a"));
    }

    @Test
    void aDeleteFailureNeverMasksTheResult() throws IOException {
        watch("seen", 0);
        FileStager throwing = new FileStager() {
            public Target mintUpload(String u) { return k.stager.mintUpload(u); }
            public Target mintDownload(String u, String n) { return k.stager.mintDownload(u, n); }
            public boolean validate(String u, Direction d, String h) { return k.stager.validate(u, d, h); }
            public InputStream openForReading(String u, String h) throws IOException { return k.stager.openForReading(u, h); }
            public OutputStream createForWriting(String u, String n) throws IOException { return k.stager.createForWriting(u, n); }
            public InputStream open(String u, String n) throws IOException { return k.stager.open(u, n); }
            public List<String> names(String u) { return k.stager.names(u); }
            public void storeUpload(String h, InputStream b) throws IOException { k.stager.storeUpload(h, b); }
            public InputStream openDownload(String h) throws IOException { return k.stager.openDownload(h); }
            public void delete(String u, String n) { throw new IllegalStateException("disk gone"); }
        };
        var r = new Interpreter(k.registry, k.executor, throwing, k.authorizer, k.auditor, k.limits).run(
                new Script(List.of(pipe(cmd("seen", List.of(in("a", true))))), pos()),
                new Interpreter.Request("alice", Map.of(), Map.of("a", k.upload("x")), Set.of(),
                        Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        assertThat(r.status()).isZero();
    }

    /** A stager whose openForReading waits on a latch and ignores interrupts, so an executor must abandon the stage. */
    private FileStager stubborn(java.util.concurrent.CountDownLatch release, java.util.concurrent.CountDownLatch deleted) {
        return new FileStager() {
            public Target mintUpload(String u) { return k.stager.mintUpload(u); }
            public Target mintDownload(String u, String n) { return k.stager.mintDownload(u, n); }
            public boolean validate(String u, Direction d, String h) { return k.stager.validate(u, d, h); }
            public InputStream openForReading(String u, String h) throws IOException {
                boolean interrupted = false;
                while (release.getCount() > 0) {
                    try { release.await(); } catch (InterruptedException e) { interrupted = true; }
                }
                if (interrupted) Thread.currentThread().interrupt();
                return k.real.openForReading(u, h);
            }
            public OutputStream createForWriting(String u, String n) throws IOException { return k.stager.createForWriting(u, n); }
            public InputStream open(String u, String n) throws IOException { return k.stager.open(u, n); }
            public List<String> names(String u) { return k.stager.names(u); }
            public void storeUpload(String h, InputStream b) throws IOException { k.stager.storeUpload(h, b); }
            public InputStream openDownload(String h) throws IOException { return k.stager.openDownload(h); }
            public void delete(String u, String n) { k.stager.delete(u, n); if (release.getCount() == 0) deleted.countDown(); } // only the late delete counts
        };
    }

    @Test
    void aCopyFinishedByAnAbandonedStageIsDeletedByThatStage() throws Exception {
        var release = new java.util.concurrent.CountDownLatch(1);
        var deleted = new java.util.concurrent.CountDownLatch(1);
        k.def("blk", (i, o, ctx, a) -> ctx.runBlock((io.github.dimipaun.besh.api.Block) a.get(0), Map.of(), o));
        var it = new Interpreter(k.registry, new io.github.dimipaun.besh.engine.exec.VirtualThreadExecutor(), stubborn(release, deleted),
                k.authorizer, k.auditor, k.limits);
        try {
            it.run(new Script(List.of(pipe(cmd("blk", block(pipe(cmd("cat", List.of(in("a", true)))))))), pos()),
                    new Interpreter.Request("alice", Map.of(), Map.of("a", k.upload("x")), Set.of(),
                            Instant.now().plus(Duration.ofMillis(300)), () -> false), k.out);
        } finally {
            release.countDown();
        }
        assertThat(deleted.await(10, java.util.concurrent.TimeUnit.SECONDS)).as("the late stage deleted its copy").isTrue();
        assertThat(inCopies()).as("copy left after the abandoned stage finished").isEmpty();
    }

    @Test
    void aCopyStartedAfterTheRequestEndedIsNeverCreated() throws Exception {
        Session s = new Session(k.interpreter(), new Interpreter.Request("alice", Map.of(), Map.of("a", k.upload("x")), Set.of(),
                Instant.now().plus(Duration.ofMinutes(1)), () -> false));
        s.deleteCopies();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> s.stageInput("a", pos()))
                .isInstanceOf(ScriptError.class).hasMessageContaining("cancelled");
        assertThat(inCopies()).isEmpty();
        assertThat(k.stagerCalls).as("nothing was opened or created").isEmpty();
    }

    @Test
    void aCopyThatFailsMidTransferIsStillDeleted() throws Exception {
        // the source dies after some bytes: the partial name was reserved, so it must be deleted (a stager may keep it)
        var deleted = new java.util.ArrayList<String>();
        FileStager f = new FileStager() {
            public Target mintUpload(String u) { return k.stager.mintUpload(u); }
            public Target mintDownload(String u, String n) { return k.stager.mintDownload(u, n); }
            public boolean validate(String u, Direction d, String h) { return k.stager.validate(u, d, h); }
            public InputStream openForReading(String u, String h) {
                return new InputStream() {
                    int n;
                    public int read() throws IOException { if (n++ < 2) return 'x'; throw new IOException("source died"); }
                };
            }
            public OutputStream createForWriting(String u, String n) throws IOException { return k.stager.createForWriting(u, n); }
            public InputStream open(String u, String n) throws IOException { return k.stager.open(u, n); }
            public List<String> names(String u) { return k.stager.names(u); }
            public void storeUpload(String h, InputStream b) throws IOException { k.stager.storeUpload(h, b); }
            public InputStream openDownload(String h) throws IOException { return k.stager.openDownload(h); }
            public void delete(String u, String n) { deleted.add(n); k.stager.delete(u, n); }
        };
        new Interpreter(k.registry, k.executor, f, k.authorizer, k.auditor, k.limits).run(
                new Script(List.of(pipe(cmd("true", List.of(in("a", true))))), pos()),
                new Interpreter.Request("alice", Map.of(), Map.of("a", k.upload("x")), Set.of(),
                        Instant.now().plus(Duration.ofMinutes(1)), () -> false), k.out);
        assertThat(k.errs).anyMatch(e -> e.contains("cannot read the upload"));
        assertThat(deleted).as("the failed copy's name was deleted").hasSize(1).allMatch(n -> n.startsWith("in-"));
    }

    @Test
    void aThrowingLogHandlerNeitherSkipsTheOtherDeletesNorChangesTheResult() throws Exception {
        var deleted = new java.util.ArrayList<String>();
        FileStager f = new FileStager() {
            public Target mintUpload(String u) { return k.stager.mintUpload(u); }
            public Target mintDownload(String u, String n) { return k.stager.mintDownload(u, n); }
            public boolean validate(String u, Direction d, String h) { return k.stager.validate(u, d, h); }
            public InputStream openForReading(String u, String h) throws IOException { return k.stager.openForReading(u, h); }
            public OutputStream createForWriting(String u, String n) throws IOException { return k.stager.createForWriting(u, n); }
            public InputStream open(String u, String n) throws IOException { return k.stager.open(u, n); }
            public List<String> names(String u) { return k.stager.names(u); }
            public void storeUpload(String h, InputStream b) throws IOException { k.stager.storeUpload(h, b); }
            public InputStream openDownload(String h) throws IOException { return k.stager.openDownload(h); }
            public void delete(String u, String n) { deleted.add(n); throw new IllegalStateException("disk gone"); }
        };
        var log = java.util.logging.Logger.getLogger("besh.staging");
        var h = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord r) { throw new IllegalStateException("logging broken"); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        log.addHandler(h);
        try {
            Session s = new Session(new Interpreter(k.registry, k.executor, f, k.authorizer, k.auditor, k.limits),
                    new Interpreter.Request("alice", Map.of(), Map.of("a", k.upload("x"), "b", k.upload("y")), Set.of(),
                            Instant.now().plus(Duration.ofMinutes(1)), () -> false));
            s.stageInput("a", pos());
            s.stageInput("b", pos());
            s.deleteCopies(); // must not throw
            assertThat(deleted).as("every copy's delete was tried").hasSize(2);
        } finally {
            log.removeHandler(h);
        }
    }
}
