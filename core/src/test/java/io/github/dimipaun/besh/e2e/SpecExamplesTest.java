package io.github.dimipaun.besh.e2e;

import static io.github.dimipaun.besh.e2e.E2e.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SpecExamplesTest {
    @Test
    void protocolSectionExample() throws Exception {
        Shell shell = shell();
        String handle = shell.stager().mintUpload(USER).handle();
        shell.stager().storeUpload(handle, bytes("name,role\nalice,admin\nbob,viewer\ndave,admin\n"));
        Sink s = run(shell, "cat @./users.csv | t2r --csv --header | grep --where 'role == $owner.role' | head -n $limit",
                Map.of("env", "staging", "limit", 50, "owner", Map.of("name", "alice", "role", "admin")),
                Map.of("./users.csv", handle, "./out.log", "/dev/null"), Set.of("errexit", "nounset"));
        assertThat(s.errors).isEmpty();
        assertThat(s.fields()).containsExactly(Map.of("name", "alice", "role", "admin"), Map.of("name", "dave", "role", "admin"));
        assertThat(s.status).isZero();
        assertThat(s.ends).isEqualTo(1);
        assertThat(s.vars).containsEntry("limit", 50).containsEntry("env", "staging");
    }

    @Test
    void textAndRecordLiterals() {
        assertThat(run(shell(), "echo 'hello'").fields()).containsExactly(Map.of("line", "hello"));
        assertThat(run(shell(), "echo {\"name\": \"alice\", \"age\": 31}").fields())
                .containsExactly(Map.of("name", "alice", "age", 31));
        assertThat(run(shell(), "echo '{\"name\": \"alice\"}'").fields())
                .containsExactly(Map.of("line", "{\"name\": \"alice\"}"));
    }

    @Test
    void literalPipes() {
        assertThat(run(shell(), "echo {\"name\": \"alice\", \"age\": 31} | select name").fields())
                .containsExactly(Map.of("name", "alice"));
        assertThat(run(shell(), "echo [{\"n\": 1}, {\"n\": 2}, {\"n\": 3}] | grep --where 'n > 1'").fields())
                .containsExactly(Map.of("n", 2), Map.of("n", 3));
    }

    @Test
    void variablesAndSubstitution() {
        Sink s = run(shell(), "user={\"name\": \"alice\", \"role\": \"admin\"}\necho {\"who\": $user.name, \"when\": $(date)}");
        assertThat(s.errors).isEmpty();
        assertThat(s.fields()).containsExactly(Map.of("who", "alice", "when", "2026-01-01"));
        assertThat(s.vars).containsKey("user");
    }

    @Test
    void forLoopOverHostCommand() {
        Sink s = run(shell(), "for u in $(list-users); do echo $u.name; done");
        assertThat(s.errors).isEmpty();
        assertThat(s.fields()).containsExactly(Map.of("line", "alice"), Map.of("line", "bob"));
    }

    @Test
    void spreadAndSplit() {
        AUDIT_LOG_CALLS.clear();
        Sink s = run(shell(), "audit-log ...$ids\naudit-log ...$(split ',' \"$csv\")",
                Map.of("ids", List.of("a", "b"), "csv", "x,y,z"), Map.of(), Set.of());
        assertThat(s.errors).isEmpty();
        assertThat(AUDIT_LOG_CALLS).containsExactly(List.of("a", "b"), List.of("x", "y", "z"));
    }

    @Test
    void syntaxErrorHasPosition() {
        Prepared p = shell().prepare(USER, "echo {\"name\": \"alice\", \"age\": }", Map.of(), Map.of(), Set.of(), false);
        assertThat(p).isInstanceOfSatisfying(Prepared.Invalid.class, i -> {
            assertThat(i.line()).isEqualTo(1);
            assertThat(i.column()).isEqualTo(31);
            assertThat(i.message()).doesNotContain(" at 1:");
        });
    }

    @Test
    void prepareReportsFilesThenVariablesAndExecutesNothing() {
        AUDIT_LOG_CALLS.clear();
        Prepared p = shell().prepare(USER, "audit-log\ncat @./users.csv | head -n $limit", Map.of(), Map.of(),
                Set.of("nounset"), false);
        assertThat(p).isEqualTo(new Prepared.Missing(List.of(new Item(Item.Kind.UPLOAD, "./users.csv", null),
                new Item(Item.Kind.VARIABLE, "limit", null))));
        assertThat(AUDIT_LOG_CALLS).isEmpty();
    }

    @Test
    void variablesAreOnlyMissingUnderNounset() {
        assertThat(shell().prepare(USER, "echo $limit", Map.of(), Map.of(), Set.of(), false)).isInstanceOf(Prepared.Ready.class);
        assertThat(shell().prepare(USER, "x=1\necho $x", Map.of(), Map.of(), Set.of("nounset"), false))
                .isInstanceOf(Prepared.Ready.class);
        assertThat(shell().prepare(USER, "echo $v", Map.of("v", 1), Map.of(), Set.of("nounset"), false))
                .isInstanceOf(Prepared.Ready.class);
    }

    @Test
    void downloadIsReportedBeforeEnd() throws Exception {
        Shell shell = shell();
        Sink s = run(shell, "echo {\"a\": 1} > @./out.json");
        assertThat(s.errors).isEmpty();
        assertThat(s.files).hasSize(1).first().asString().startsWith("./out.json=");
        assertThat(s.events).containsExactly("file", "end");
    }

    @Test
    void completesOnlyPermittedCommands() {
        assertThat(shell().complete(USER, "li", 2, Map.of()).candidates()).extracting(c -> c.text()).containsExactly("list-users");
        assertThat(shell().complete(USER, "sec", 3, Map.of()).candidates()).isEmpty();
        assertThat(shell().complete(USER, "cat @", 5, Map.of()).localFile()).isTrue();
    }

    @picocli.CommandLine.Command(name = "wipe")
    @io.github.dimipaun.besh.api.Accepts(io.github.dimipaun.besh.api.InputKind.NONE)
    @io.github.dimipaun.besh.api.Emits(io.github.dimipaun.besh.api.OutputKind.NONE)
    @io.github.dimipaun.besh.api.Confirm("Wipe everything?")
    public static class Wipe implements io.github.dimipaun.besh.api.ShellCommand {
        public int run(io.github.dimipaun.besh.api.Input in, io.github.dimipaun.besh.api.Output out,
                io.github.dimipaun.besh.api.Context ctx) {
            return 0;
        }
    }

    @Test
    void confirmItemsOnlyWhenNothingElseIsMissingAndNotConfirmed() {
        Shell shell = builder().command(Wipe.class)
                .authorizer(io.github.dimipaun.besh.security.AllowListAuthorizer.of("wipe", "cat")).build();
        Item confirm = new Item(Item.Kind.CONFIRM, "wipe", "Wipe everything?");
        assertThat(shell.prepare(USER, "wipe", Map.of(), Map.of(), Set.of(), false))
                .isEqualTo(new Prepared.Missing(List.of(confirm)));
        assertThat(shell.prepare(USER, "wipe", Map.of(), Map.of(), Set.of(), true)).isInstanceOf(Prepared.Ready.class);
        assertThat(shell.prepare(USER, "wipe; cat @./f", Map.of(), Map.of(), Set.of(), false))
                .isEqualTo(new Prepared.Missing(List.of(new Item(Item.Kind.UPLOAD, "./f", null))));
    }
}
