package io.github.dimipaun.besh.e2e;

import static io.github.dimipaun.besh.e2e.E2e.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.spi.Auditor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.Test;

class FacadeFollowUpsTest {
    /** Throws the given throwable from the named sink method; everything else records. */
    private static final class Throwing extends Sink {
        final String where;
        final Throwable t;

        Throwing(String where, Throwable t) {
            this.where = where;
            this.t = t;
        }

        private void maybe(String w) {
            if (w.equals(where)) E2eSneaky.<RuntimeException>sneak(t);
        }

        @Override public boolean record(Record r) { maybe("record"); return super.record(r); }
        @Override public void error(String m) { super.error(m); maybe("error"); }
        @Override public void end(int st, Map<String, Object> v) { super.end(st, v); maybe("end"); }
    }

    static final class E2eSneaky {
        @SuppressWarnings("unchecked")
        static <E extends Throwable> void sneak(Throwable t) throws E { throw (E) t; }
    }

    private static final class Failing implements Auditor {
        final Throwable t;

        Failing(Throwable t) { this.t = t; }

        @Override public void request(RequestEntry e) { E2eSneaky.<RuntimeException>sneak(t); }
        @Override public void command(CommandEntry e) { }
    }

    @Test
    void sneakyCheckedThrowableFromEndPropagates() {
        IOException io = new IOException("boom");
        Throwing sink = new Throwing("end", io);
        assertThatThrownBy(() -> shell().run(USER, "echo a", Map.of(), Map.of(), Set.of(), false, sink)).isSameAs(io);
    }

    @Test
    void refusalAuditsDeniedEvenWhenSinkErrorThrows() {
        Audit audit = new Audit();
        Shell shell = builder().auditor(audit).build();
        Throwing sink = new Throwing("error", new IllegalStateException("x"));
        assertThatThrownBy(() -> shell.run(USER, "secret", Map.of(), Map.of(), Set.of(), false, sink))
                .isInstanceOf(IllegalStateException.class);
        assertThat(audit.requests).singleElement().satisfies(e -> assertThat(e.status()).isEqualTo(Shell.DENIED_STATUS));
    }

    @Test
    void refusalAuditsDeniedWhenSinkEndThrows() {
        Audit audit = new Audit();
        Shell shell = builder().auditor(audit).build();
        Throwing sink = new Throwing("end", new IllegalStateException("x"));
        shell.run(USER, "secret", Map.of(), Map.of(), Set.of(), false, sink);
        assertThat(audit.requests).singleElement().satisfies(e -> assertThat(e.status()).isEqualTo(Shell.DENIED_STATUS));
    }

    @Test
    void refusalAuditsDeniedWhenSinkErrorThrowsOnce() {
        Audit audit = new Audit();
        Shell shell = builder().auditor(audit).build();
        boolean[] thrown = {false};
        Sink sink = new Sink() {
            @Override public void error(String m) {
                super.error(m);
                if (!thrown[0]) {
                    thrown[0] = true;
                    throw new IllegalStateException("x");
                }
            }
        };
        shell.run(USER, "secret", Map.of(), Map.of(), Set.of(), false, sink);
        assertThat(audit.requests).singleElement().satisfies(e -> assertThat(e.status()).isEqualTo(Shell.DENIED_STATUS));
    }

    @Test
    void sameThrowableFromSinkAndAuditorStillPropagates() {
        IOException same = new IOException("same");
        Shell shell = builder().auditor(new Failing(same)).build();
        Throwing sink = new Throwing("end", same);
        assertThatThrownBy(() -> shell.run(USER, "echo a", Map.of(), Map.of(), Set.of(), false, sink)).isSameAs(same);
    }

    @Test
    void noErrorAfterAFailedEnd() {
        Throwing sink = new Throwing("end", new IllegalStateException("x"));
        shell().run(USER, "echo a", Map.of(), Map.of(), Set.of(), false, sink);
        assertThat(sink.errors).isEmpty();
        assertThat(sink.ends).isEqualTo(1);
    }

    @Test
    void auditorFailureIsSuppressedOnTheOriginalThrowable() {
        IllegalStateException auditFailure = new IllegalStateException("audit");
        IOException original = new IOException("sink");
        Shell shell = builder().auditor(new Failing(auditFailure)).build();
        Throwing sink = new Throwing("end", original);
        assertThatThrownBy(() -> shell.run(USER, "echo a", Map.of(), Map.of(), Set.of(), false, sink)).isSameAs(original);
        assertThat(original.getSuppressed()).containsExactly(auditFailure);
    }

    @Test
    void auditorFailureStillSurfacesWhenNothingElseFailed() {
        IllegalStateException auditFailure = new IllegalStateException("audit");
        Shell shell = builder().auditor(new Failing(auditFailure)).build();
        assertThatThrownBy(() -> run(shell, "echo a")).isSameAs(auditFailure);
    }

    @Test
    void authorizerThatThrowsDeniesAndWarns() {
        java.util.logging.Logger log = java.util.logging.Logger.getLogger("besh.authorizer");
        List<LogRecord> seen = new ArrayList<>();
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) { seen.add(r); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        log.addHandler(h);
        try {
            Shell shell = Shell.builder().authorizer(new io.github.dimipaun.besh.spi.Authorizer() {
                @Override public boolean mayRun(String u, String c) { throw new IllegalStateException("hidden-secret"); }
                @Override public boolean mayRun(String u, String c, List<Object> a) { throw new IllegalStateException("hidden-secret"); }
            }).build();
            Sink s = run(shell, "echo a");
            assertThat(s.errors).singleElement().asString().contains("not available");
            assertThat(seen).isNotEmpty().allSatisfy(r -> {
                assertThat(r.getLevel()).isEqualTo(Level.WARNING);
                assertThat(r.getMessage()).contains("IllegalStateException").doesNotContain("hidden-secret");
            });
        } finally {
            log.removeHandler(h);
        }
    }

    @Test
    void auditorFailureIsNotSuppressedTwiceOnARethrownSingleton() {
        IllegalStateException auditFailure = new IllegalStateException("audit");
        IOException original = new IOException("sink");
        Shell shell = builder().auditor(new Failing(auditFailure)).build();
        for (int i = 0; i < 3; i++) {
            Throwing sink = new Throwing("end", original);
            assertThatThrownBy(() -> shell.run(USER, "echo a", Map.of(), Map.of(), Set.of(), false, sink)).isSameAs(original);
        }
        assertThat(original.getSuppressed()).containsExactly(auditFailure);
    }

    @Test
    void refusalThroughPrepareWithAThrowingAuditorSurfacesTheAuditorFailure() {
        IllegalStateException auditFailure = new IllegalStateException("audit");
        Shell shell = builder().auditor(new Failing(auditFailure)).build();
        assertThatThrownBy(() -> shell.prepare(USER, "secret", Map.of(), Map.of(), Set.of(), false)).isSameAs(auditFailure);
    }

    @Test
    void aThrowingLogHandlerDoesNotChangeADenialsAuditStatus() {
        java.util.logging.Logger log = java.util.logging.Logger.getLogger("besh.authorizer");
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) { throw new IllegalStateException("logging broken"); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        log.addHandler(h);
        try {
            Audit audit = new Audit();
            Shell shell = Shell.builder().auditor(audit).authorizer(new io.github.dimipaun.besh.spi.Authorizer() {
                @Override public boolean mayRun(String u, String c) { throw new IllegalStateException("x"); }
                @Override public boolean mayRun(String u, String c, List<Object> a) { throw new IllegalStateException("x"); }
            }).build();
            shell.prepare(USER, "echo a", Map.of(), Map.of(), Set.of(), false);
            assertThat(audit.requests).singleElement().satisfies(e -> assertThat(e.status()).isEqualTo(Shell.DENIED_STATUS));
        } finally {
            log.removeHandler(h);
        }
    }

    /** The interpreter contains command and sink throws itself; a throwing download mint is what reaches the facade. */
    @Test
    void throwFromTheFacadeBodyBecomesInternalErrorStatusOne() {
        io.github.dimipaun.besh.spi.FileStager real = builder().build().stager();
        for (Throwable t : new Throwable[] {new IllegalStateException("hidden-secret"), new StackOverflowError()}) {
            io.github.dimipaun.besh.spi.FileStager bad = (io.github.dimipaun.besh.spi.FileStager) java.lang.reflect.Proxy
                    .newProxyInstance(getClass().getClassLoader(), new Class<?>[] {io.github.dimipaun.besh.spi.FileStager.class},
                            (proxy, m, args) -> {
                                if (m.getName().equals("mintDownload")) E2eSneaky.<RuntimeException>sneak(t);
                                try {
                                    return m.invoke(real, args);
                                } catch (java.lang.reflect.InvocationTargetException e) {
                                    throw e.getCause();
                                }
                            });
            Sink s = run(builder().stager(bad).build(), "echo a > @out.log");
            assertThat(s.errors).containsExactly("internal error");
            assertThat(s.status).isEqualTo(1);
            assertThat(s.ends).isEqualTo(1);
        }
    }
}
