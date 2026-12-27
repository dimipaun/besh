package io.github.dimipaun.besh.e2e;

import static io.github.dimipaun.besh.e2e.E2e.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Confirm;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.Authorizer;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine.Command;

/** {@code prepare} with the {@link ShellService#DETACH} flag (F77, F79). */
class DetachPlanTest {
    private static final Set<String> DETACH = Set.of(ShellService.DETACH);
    private final Audit audit = new Audit();
    private final Shell shell = builder().auditor(audit).build();

    @Command(name = "wipe")
    @Confirm("Wipe?")
    public static class Wipe implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }

    private Prepared prepare(String script, Map<String, String> files, Set<String> flags) {
        return shell.prepare(USER, script, Map.of(), files, flags, false);
    }

    private static Prepared refusedAt(int line, int column) {
        return new Prepared.Invalid("a detached script cannot use @path", line, column);
    }

    /** Each script holds {@code @./first}; the refusal must point at it, also when an {@code @./other} is visited before it. */
    @ParameterizedTest
    @ValueSource(strings = {
        "echo x > @./first",
        "head < @./first",
        "cat @./first",
        "echo hi\necho x > @./first",
        "echo x > @./first @./other",
        "echo @./first > @./other",
        "head < @./first > @./other",
        "head > @./first < @./other",
        "list-users | each { echo x > @./first }",
        "list-users | each { cat @./first } > @./other",
        "echo $(cat @./first) @./other",
        "echo \"a $(echo x > @./first)\"",
        "x=$(head < @./first)",
        "echo {\"a\": \"$(cat @./first)\"}",
        "echo [\"$(cat @./first)\"]",
        "for f in @./first @./other; do echo $f; done",
        "for f in a; do echo $f > @./first; done",
        "if cat @./first; then echo a > @./other; fi",
        "if date; then echo a; else echo b > @./first; fi",
        "while cat @./first; do echo a; done",
        "echo a && echo b > @./first || cat @./other",
    })
    void theFirstPathInScriptOrderIsRefused(String script) {
        String before = script.substring(0, script.indexOf("@./first"));
        int line = (int) before.chars().filter(c -> c == '\n').count() + 1;
        Prepared refused = refusedAt(line, before.length() - before.lastIndexOf('\n'));
        assertThat(prepare(script, Map.of(), DETACH)).isEqualTo(refused);
        assertThat(audit.requests).extracting(Auditor.RequestEntry::status).containsExactly(Shell.INVALID_STATUS);
    }

    @Test
    void aSuppliedOrDiscardedPathIsRefusedToo() {
        assertThat(prepare("cat @./f", Map.of("./f", "handle"), DETACH)).isEqualTo(refusedAt(1, 5));
        assertThat(prepare("echo x > @./f", Map.of("./f", "/dev/null"), DETACH)).isEqualTo(refusedAt(1, 10));
    }

    @ParameterizedTest
    @ValueSource(strings = {"echo hi", "echo x > name", "echo x > /dev/null", "echo '@./f' \"@./f\" a@b"})
    void aScriptWithoutPathsIsReadyAndAuditedOnce(String script) {
        assertThat(prepare(script, Map.of(), DETACH)).isEqualTo(new Prepared.Ready());
        assertThat(audit.requests).singleElement().satisfies(r -> {
            assertThat(r.status()).isZero();
            assertThat(r.user()).isEqualTo(USER);
            assertThat(r.script()).isEqualTo(script);
        });
        assertThat(audit.commands).isEmpty();
    }

    @Test
    void withoutTheFlagNothingChanges() {
        assertThat(prepare("echo x > @./f", Map.of(), Set.of("errexit"))).isEqualTo(new Prepared.Ready());
        assertThat(audit.requests).isEmpty();
        assertThat(prepare("cat @./f", Map.of(), Set.of()))
                .isEqualTo(new Prepared.Missing(List.of(new Item(Item.Kind.UPLOAD, "./f", null))));
    }

    @Test
    void aDenialAndAPlanErrorComeFirst() {
        assertThat(prepare("cat @./f; secret", Map.of(), DETACH)).isEqualTo(new Prepared.Denied(List.of("secret")));
        assertThat(prepare("cat @./f; nosuch", Map.of(), DETACH)).isEqualTo(new Prepared.Denied(List.of("nosuch")));
        assertThat(prepare("cat @./f; audit-log a | head", Map.of(), DETACH))
                .isInstanceOf(Prepared.Invalid.class).isEqualTo(prepare("cat @./f; audit-log a | head", Map.of(), Set.of()))
                .isNotEqualTo(refusedAt(1, 5));
        assertThat(prepare("cat @./f; echo {", Map.of(), DETACH)).isEqualTo(prepare("cat @./f; echo {", Map.of(), Set.of()));
    }

    @Test
    void itComesBeforeAnyMissingItem() {
        Shell s = builder().command(Wipe.class).authorizer(AllowListAuthorizer.of("wipe", "echo")).auditor(audit).build();
        Set<String> flags = Set.of(ShellService.DETACH, "nounset");
        assertThat(s.prepare(USER, "wipe; echo $x > @./f", Map.of(), Map.of(), flags, false)).isEqualTo(refusedAt(1, 17));
        assertThat(s.prepare(USER, "wipe; echo $x", Map.of(), Map.of(), flags, false))
                .isEqualTo(new Prepared.Missing(List.of(new Item(Item.Kind.VARIABLE, "x", null))));
        assertThat(s.prepare(USER, "wipe", Map.of(), Map.of(), flags, false))
                .isEqualTo(new Prepared.Missing(List.of(new Item(Item.Kind.CONFIRM, "wipe", "Wipe?"))));
        assertThat(s.prepare(USER, "wipe", Map.of(), Map.of(), flags, true)).isEqualTo(new Prepared.Ready());
        assertThat(audit.requests).extracting(Auditor.RequestEntry::status)
                .containsExactly(Shell.INVALID_STATUS, Shell.MISSING_STATUS, Shell.MISSING_STATUS, 0);
    }

    @Test
    void aThrowingAuditorSurfacesAsForARefusal() {
        Shell s = builder().auditor(new Auditor() {
            @Override public void request(RequestEntry e) { throw new IllegalStateException("audit down"); }
            @Override public void command(CommandEntry e) { }
        }).build();
        for (String script : List.of("echo hi", "secret")) {
            assertThatThrownBy(() -> s.prepare(USER, script, Map.of(), Map.of(), DETACH, false))
                    .isInstanceOf(IllegalStateException.class).hasMessage("audit down");
        }
    }

    @Test
    void nullFlagsThrowAndAreAuditedAsAFailure() {
        assertThatThrownBy(() -> prepare("echo hi", Map.of(), null)).isInstanceOf(NullPointerException.class);
        assertThat(audit.requests).extracting(Auditor.RequestEntry::status).containsExactly(Shell.MISSING_STATUS);
    }

    @Test
    void aFailureWhilePlanningIsRethrownAndAuditedOnce() {
        InternalError boom = new InternalError("boom"); // the shell turns any lesser throwable of an authorizer into a denial
        Shell s = builder().auditor(audit).authorizer(new Authorizer() {
            @Override public boolean mayRun(String user, String command) { throw boom; }
            @Override public boolean mayRun(String user, String command, List<Object> args) { throw boom; }
        }).build();
        assertThatThrownBy(() -> s.prepare(USER, "echo hi", Map.of(), Map.of(), DETACH, false)).isSameAs(boom);
        assertThat(audit.requests).extracting(Auditor.RequestEntry::status).containsExactly(Shell.MISSING_STATUS);
    }

    @Test
    void anInterruptedCallerStopsPlanningAndKeepsItsInterrupt() {
        Shell s = builder().auditor(audit).authorizer(new Authorizer() { // planning is still busy when the interrupt arrives
            @Override
            public boolean mayRun(String user, String command) {
                try {
                    Thread.sleep(20_000);
                } catch (InterruptedException e) {
                    return true;
                }
                return false;
            }

            @Override public boolean mayRun(String user, String command, List<Object> args) { return true; }
        }).build();
        Prepared p;
        boolean interrupted;
        Thread.currentThread().interrupt();
        try {
            p = s.prepare(USER, "echo hi", Map.of(), Map.of(), DETACH, false);
        } finally {
            interrupted = Thread.interrupted(); // cleared here, so it cannot reach another test
        }
        assertThat(p).isEqualTo(new Prepared.Invalid("planning exceeds the time limit", 1, 1)); // F70
        assertThat(interrupted).isTrue();
        assertThat(audit.requests).extracting(Auditor.RequestEntry::status).containsExactly(Shell.INVALID_STATUS);
    }

    @Test
    void runIgnoresTheFlag() {
        Sink s = run(shell, "echo x > @./f; echo hi", Map.of(), Map.of(), DETACH);
        assertThat(s.status).isZero();
        assertThat(s.errors).isEmpty();
        assertThat(s.files).hasSize(1);
        assertThat(s.fields()).containsExactly(Map.of("line", "hi"));
        assertThat(s.vars).isEmpty();
        assertThat(audit.requests).hasSize(1);
    }
}
