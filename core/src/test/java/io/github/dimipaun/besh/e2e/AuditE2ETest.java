package io.github.dimipaun.besh.e2e;

import static io.github.dimipaun.besh.e2e.E2e.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Shell;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AuditE2ETest {
    private final Audit audit = new Audit();

    private Shell shell() {
        return builder().auditor(audit).build();
    }

    @Test
    void oneRequestEntryAndOneEntryPerCommandWithResolvedArguments() {
        AUDIT_LOG_CALLS.clear();
        Sink s = run(shell(), "audit-log ...$ids\nlist-users | head -n 1", Map.of("ids", List.of("a", "b")), Map.of(), Set.of());
        assertThat(s.status).isZero();
        assertThat(audit.requests).hasSize(1);
        assertThat(audit.requests.get(0).user()).isEqualTo(USER);
        assertThat(audit.requests.get(0).script()).startsWith("audit-log");
        assertThat(audit.requests.get(0).status()).isZero();
        assertThat(audit.requests.get(0).duration()).isNotNull();
        assertThat(audit.commands).extracting(c -> c.command()).containsExactly("audit-log", "list-users", "head");
        assertThat(audit.commands.get(0).args()).containsExactly("a", "b");
        assertThat(audit.commands.get(0).user()).isEqualTo(USER);
    }

    @Test
    void deniedRequestIsAuditedWithOneRequestEntryAndNoCommands() {
        Secret.RUNS.set(0);
        Shell shell = shell();
        shell.prepare(USER, "secret", Map.of(), Map.of(), Set.of(), false);
        assertThat(audit.requests).hasSize(1);
        assertThat(audit.requests.get(0).status()).isNotZero();
        assertThat(audit.commands).isEmpty();
        Sink s = run(shell, "secret");
        assertThat(audit.requests).hasSize(2);
        assertThat(audit.requests.get(1).status()).isNotZero();
        assertThat(audit.commands).isEmpty();
        assertThat(s.ends).isEqualTo(1);
    }

    @Test
    void invalidAndMissingRequestsAreAuditedToo() {
        Shell shell = shell();
        shell.prepare(USER, "echo {", Map.of(), Map.of(), Set.of(), false);
        shell.prepare(USER, "cat @./f", Map.of(), Map.of(), Set.of(), false);
        assertThat(audit.requests).hasSize(2).allSatisfy(r -> assertThat(r.status()).isNotZero());
    }

    @Test
    void readyPrepareIsNotAuditedButTheRunIs() {
        Shell shell = shell();
        shell.prepare(USER, "echo hi", Map.of(), Map.of(), Set.of(), false);
        assertThat(audit.requests).isEmpty();
        run(shell, "echo hi");
        assertThat(audit.requests).hasSize(1);
    }

    @Test
    void failedRunCarriesItsStatus() {
        Sink s = run(shell(), "list-users --nosuchoption");
        assertThat(s.status).isNotZero();
        assertThat(audit.requests).hasSize(1);
        assertThat(audit.requests.get(0).status()).isEqualTo(s.status);
    }
}
