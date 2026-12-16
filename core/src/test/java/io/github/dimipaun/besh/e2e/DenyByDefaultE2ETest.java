package io.github.dimipaun.besh.e2e;

import static io.github.dimipaun.besh.e2e.E2e.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DenyByDefaultE2ETest {
    private static Shell noAuthorizer() {
        return Shell.builder().command(Secret.class).command(Date.class).build();
    }

    @Test
    void defaultAuthorizerDeniesEverythingAtPlanTime() {
        Secret.RUNS.set(0);
        Shell shell = noAuthorizer();
        assertThat(shell.prepare(USER, "secret", Map.of(), Map.of(), Set.of(), false))
                .isEqualTo(new Prepared.Denied(List.of("secret")));
        Sink s = run(shell, "secret");
        assertThat(Secret.RUNS).hasValue(0);
        assertThat(s.ends).isEqualTo(1);
        assertThat(s.status).isNotZero();
    }

    @Test
    void deniedCommandInsideBlockOrSubstitutionRunsNothing() {
        Secret.RUNS.set(0);
        Shell shell = builder().build();
        assertThat(shell.prepare(USER, "echo $(secret)", Map.of(), Map.of(), Set.of(), false))
                .isEqualTo(new Prepared.Denied(List.of("secret")));
        assertThat(shell.prepare(USER, "list-users | each { secret }", Map.of(), Map.of(), Set.of(), false))
                .isEqualTo(new Prepared.Denied(List.of("secret")));
        run(shell, "echo before; secret");
        assertThat(Secret.RUNS).hasValue(0);
    }

    @Test
    void unknownAndDeniedLookTheSame() {
        Shell shell = builder().build();
        assertThat(shell.prepare(USER, "nosuch", Map.of(), Map.of(), Set.of(), false))
                .isEqualTo(new Prepared.Denied(List.of("nosuch")));
        assertThat(shell.prepare(USER, "secret", Map.of(), Map.of(), Set.of(), false))
                .isEqualTo(new Prepared.Denied(List.of("secret")));
    }

    @Test
    void runTimeCheckAlsoGuards() {
        // plan-time passes (name allowed) but the run-time check refuses these arguments
        Secret.RUNS.set(0);
        AUDIT_LOG_CALLS.clear();
        Shell shell = Shell.builder().command(AuditLog.class)
                .authorizer(io.github.dimipaun.besh.security.AllowListAuthorizer.of()
                        .allowing("audit-log", args -> !args.contains("bad"))).build();
        Sink s = run(shell, "audit-log bad");
        assertThat(AUDIT_LOG_CALLS).isEmpty();
        assertThat(s.errors).isNotEmpty();
        assertThat(s.status).isNotZero();
        run(shell, "audit-log good");
        assertThat(AUDIT_LOG_CALLS).hasSize(1);
    }

    @Test
    void authorizerThatThrowsDeniesInsteadOfFailing() {
        Secret.RUNS.set(0);
        Shell shell = Shell.builder().command(Secret.class)
                .authorizer(new io.github.dimipaun.besh.spi.Authorizer() {
                    public boolean mayRun(String u, String c) { throw new IllegalStateException("boom"); }
                    public boolean mayRun(String u, String c, List<Object> a) { throw new IllegalStateException("boom"); }
                }).build();
        assertThat(shell.prepare(USER, "secret", Map.of(), Map.of(), Set.of(), false))
                .isEqualTo(new Prepared.Denied(List.of("secret")));
        run(shell, "secret");
        assertThat(Secret.RUNS).hasValue(0);
    }

    @Test
    void missingItemsNeverLeakADeniedScript() {
        // a denied command wins over a missing file (403 before 428, F50)
        Prepared p = builder().build().prepare(USER, "secret @./x", Map.of(), Map.of(), Set.of("nounset"), false);
        assertThat(p).isInstanceOf(Prepared.Denied.class);
    }

    @Test
    void runTimeCheckThatThrowsDenies() {
        Secret.RUNS.set(0);
        Shell shell = Shell.builder().command(Secret.class)
                .authorizer(new io.github.dimipaun.besh.spi.Authorizer() {
                    public boolean mayRun(String u, String c) { return true; }
                    public boolean mayRun(String u, String c, List<Object> a) { throw new IllegalStateException("boom"); }
                }).build();
        Sink s = run(shell, "secret");
        assertThat(Secret.RUNS).hasValue(0);
        assertThat(s.status).isNotZero();
        assertThat(s.ends).isEqualTo(1);
    }
}
