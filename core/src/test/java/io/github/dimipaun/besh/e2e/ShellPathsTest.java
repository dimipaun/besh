package io.github.dimipaun.besh.e2e;

import static io.github.dimipaun.besh.e2e.E2e.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Confirm;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.spi.Authorizer;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import picocli.CommandLine.Command;

/** One end and one request audit entry on every path of {@code run}, and a fail-closed authorizer wrapper. */
class ShellPathsTest {
    private final Audit audit = new Audit();

    @Command(name = "danger")
    @Confirm("Really?")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.NONE)
    public static class Danger implements ShellCommand {
        static final AtomicInteger RUNS = new AtomicInteger();

        @Override
        public int run(Input in, Output out, Context ctx) {
            RUNS.incrementAndGet();
            return 0;
        }
    }

    /** Allows at plan time; throws {@code toThrow} once armed (the run-time check). */
    static final class Flaky implements Authorizer {
        final Throwable toThrow;
        volatile boolean armed;
        volatile boolean armedPlan;

        Flaky(Throwable toThrow) {
            this.toThrow = toThrow;
        }

        @Override public boolean mayRun(String user, String command) {
            if (armedPlan) sneak(toThrow);
            return true;
        }

        @Override
        public boolean mayRun(String user, String command, List<Object> args) {
            if (armed) sneak(toThrow);
            return true;
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> void sneak(Throwable t) throws T {
            throw (T) t;
        }
    }

    private static Authorizer throwingEverywhere(Throwable t) {
        Flaky f = new Flaky(t);
        f.armed = true;
        return new Authorizer() {
            @Override public boolean mayRun(String user, String command) { return f.mayRun(user, command) && fail(); }
            @Override public boolean mayRun(String user, String command, List<Object> args) { return fail(); }

            private boolean fail() {
                Flaky.sneak(t);
                return false;
            }
        };
    }

    private Shell shell(Authorizer a) {
        return builder().command(Danger.class).auditor(audit).authorizer(a).build();
    }

    private static final class EndThrows implements io.github.dimipaun.besh.api.ResultSink {
        final Throwable toThrow;
        int endCalls;

        EndThrows(Throwable toThrow) {
            this.toThrow = toThrow;
        }

        @Override public boolean record(io.github.dimipaun.besh.api.Record r) { return true; }
        @Override public void error(String m) { }
        @Override public void file(String n, String u) { }

        @Override
        public void end(int status, Map<String, Object> vars) {
            endCalls++;
            Flaky.sneak(toThrow);
        }
    }

    @Test
    void endThatThrowsIsCalledOnceAndTheRequestIsAuditedOnce() {
        EndThrows sink = new EndThrows(new IllegalStateException("socket closed"));
        shell(io.github.dimipaun.besh.security.AllowListAuthorizer.of("echo"))
                .run(USER, "echo hi", Map.of(), Map.of(), Set.of(), false, sink);
        assertThat(sink.endCalls).as("end calls").isEqualTo(1);
        assertThat(audit.requests).hasSize(1);
    }

    @Test
    void anErrorEscapingEndStillAuditsTheRequestOnce() {
        EndThrows sink = new EndThrows(new InternalError("vm"));
        assertThatThrownBy(() -> shell(io.github.dimipaun.besh.security.AllowListAuthorizer.of("echo"))
                .run(USER, "echo hi", Map.of(), Map.of(), Set.of(), false, sink)).isInstanceOf(InternalError.class);
        assertThat(sink.endCalls).isEqualTo(1);
        assertThat(audit.requests).hasSize(1);
    }

    @Test
    void anErrorEscapingTheRunTimeAuthorizerStillAuditsTheRequestOnce() {
        Flaky a = new Flaky(new InternalError("vm"));
        Shell shell = shell(a);
        a.armed = true;
        Sink s = new Sink();
        assertThatThrownBy(() -> shell.run(USER, "echo hi", Map.of(), Map.of(), Set.of(), false, s))
                .isInstanceOf(InternalError.class);
        assertThat(audit.requests).hasSize(1);
    }

    @Test
    void anAssertionErrorFromTheAuthorizerAtPlanTimeDeniesAndAuditsOnce() {
        Shell shell = shell(throwingEverywhere(new AssertionError("boom")));
        Prepared p = shell.prepare(USER, "echo hi", Map.of(), Map.of(), Set.of(), false);
        assertThat(p).isInstanceOf(Prepared.Denied.class);
        assertThat(audit.requests).hasSize(1);
        assertThat(audit.requests.get(0).status()).isEqualTo(Shell.DENIED_STATUS);
    }

    @Test
    void aVirtualMachineErrorFromTheAuthorizerPropagatesButPrepareStillAuditsOnce() {
        Shell shell = shell(throwingEverywhere(new InternalError("vm")));
        assertThatThrownBy(() -> shell.prepare(USER, "echo hi", Map.of(), Map.of(), Set.of(), false))
                .isInstanceOf(InternalError.class);
        assertThat(audit.requests).hasSize(1);
    }

    @Test
    void anAssertionErrorFromTheAuthorizerAtRunTimeDeniesWithOneEndAndOneAudit() {
        Flaky a = new Flaky(new AssertionError("boom"));
        Shell shell = shell(a);
        a.armed = true;
        Sink s = new Sink();
        shell.run(USER, "echo hi", Map.of(), Map.of(), Set.of(), false, s);
        assertThat(s.ends).isEqualTo(1);
        assertThat(s.status).isNotZero();
        assertThat(s.errors).anyMatch(e -> e.contains("not available: echo")); // the protocol's wording
        assertThat(audit.requests).hasSize(1);
        assertThat(audit.requests.get(0).status()).isNotZero();
    }

    @Test
    void anAssertionErrorFromTheAuthorizerWhenTheRunReplansRefusesWithTheProtocolWordingAndOneEnd() {
        Flaky a = new Flaky(new AssertionError("boom"));
        Shell shell = shell(a);
        a.armedPlan = true; // authorization changed between prepare and run
        Sink s = new Sink();
        shell.run(USER, "echo hi", Map.of(), Map.of(), Set.of(), false, s);
        assertThat(s.errors).containsExactly("not available: echo");
        assertThat(s.ends).isEqualTo(1);
        assertThat(s.status).isEqualTo(Shell.DENIED_STATUS);
        assertThat(audit.requests).hasSize(1);
    }

    @Test
    void runWithoutConfirmationDoesNotRunTheCommandAndEndsOnceWithStatusOne() {
        Danger.RUNS.set(0);
        Sink s = new Sink();
        shell(io.github.dimipaun.besh.security.AllowListAuthorizer.of("danger"))
                .run(USER, "danger", Map.of(), Map.of(), Set.of(), false, s);
        assertThat(Danger.RUNS).hasValue(0);
        assertThat(s.status).isEqualTo(1);
        assertThat(s.ends).isEqualTo(1);
        assertThat(audit.requests).hasSize(1);
        assertThat(audit.requests.get(0).status()).isEqualTo(1);
        assertThat(audit.commands).isEmpty();
    }

    @Test
    void runWithAMissingUploadDoesNotRunAndEndsOnceWithStatusOne() {
        Sink s = new Sink();
        shell(io.github.dimipaun.besh.security.AllowListAuthorizer.of("cat")).run(USER, "cat @./nope.csv", Map.of(), Map.of(),
                Set.of(), false, s);
        assertThat(s.records).isEmpty();
        assertThat(s.status).isEqualTo(1);
        assertThat(s.ends).isEqualTo(1);
        assertThat(audit.requests).hasSize(1);
        assertThat(audit.commands).isEmpty();
    }
}
