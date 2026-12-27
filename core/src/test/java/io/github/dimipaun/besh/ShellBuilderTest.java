package io.github.dimipaun.besh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import picocli.CommandLine.Command;

class ShellBuilderTest {
    /** A host command whose name is a built-in's. */
    @Command(name = "group")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.TEXT)
    public static class HostGroup implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            out.print("host group");
            out.err("group: from the host");
            return 0;
        }
    }

    /** A host command whose alias is a built-in's name. */
    @Command(name = "order", aliases = "sort")
    public static class HostSort extends HostGroup {
    }

    private static final AllowListAuthorizer ALL = AllowListAuthorizer.of("group", "group-by", "first", "head", "echo");

    @Test
    void renameResolvesAClashInEitherOrder() {
        for (Shell shell : List.of(
                Shell.builder().authorizer(ALL).renameBuiltin("group", "group-by").command(HostGroup.class).build(),
                Shell.builder().authorizer(ALL).command(HostGroup.class).renameBuiltin("group", "group-by").build())) {
            assertThat(shell.complete("alice", "gro", 3, Map.of()).candidates()).extracting(Candidate::text)
                    .containsExactly("group", "group-by");
            Sink host = run(shell, "group");
            assertThat(host.lines).containsExactly("host group");
            assertThat(host.errors).containsExactly("group: from the host"); // the host's own text is left alone
            assertThat(run(shell, "echo {\"r\": \"a\"} | group-by r").lines).containsExactly("{r=a, count=1}");
        }
    }

    @Test
    void anUnresolvedClashFailsBuildAndMentionsTheRename() {
        ShellBuilder builder = Shell.builder().command(HostGroup.class);
        assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(HostGroup.class.getName()).hasMessageContaining("built-in 'group'")
                .hasMessageContaining("renameBuiltin");
    }

    @Test
    void anAliasThatEqualsABuiltinFailsBuildUntilTheBuiltinIsRenamed() {
        ShellBuilder builder = Shell.builder().command(HostSort.class);
        assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(HostSort.class.getName()).hasMessageContaining("built-in 'sort'")
                .hasMessageContaining("renameBuiltin");
        assertThat(builder.renameBuiltin("sort", "sort-by").build()).isNotNull();
    }

    @Test
    void aBadRenameFailsBuildNotTheSetter() {
        ShellBuilder builder = Shell.builder().renameBuiltin("each", "for-each");
        assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'each'").hasMessageContaining("'for-each'");
    }

    @Test
    void aRenamedBuiltinReportsErrorsUnderItsNewName() {
        Shell shell = Shell.builder().authorizer(ALL).renameBuiltin("head", "first").build();
        assertThat(run(shell, "echo a | first -n -1").errors).containsExactly("first: -n must not be negative");
        assertThat(run(shell, "echo a | head").errors).singleElement().asString().contains("not available: head");
    }

    @Test
    void oneBuilderBuildsTwiceAndABuiltShellDoesNotChange() {
        ShellBuilder builder = Shell.builder().authorizer(ALL).renameBuiltin("group", "group-by");
        Shell first = builder.build();
        Shell second = builder.command(HostGroup.class).build();
        assertThat(first.complete("alice", "gro", 3, Map.of()).candidates()).extracting(Candidate::text)
                .containsExactly("group-by");
        assertThat(run(second, "group").lines).containsExactly("host group");
        assertThat(run(builder.build(), "group").lines).containsExactly("host group");
    }

    private static Sink run(Shell shell, String script) {
        Sink sink = new Sink();
        shell.run("alice", script, Map.of(), Map.of(), Set.of(), false, sink);
        return sink;
    }

    private static final class Sink implements ResultSink {
        final List<String> lines = new ArrayList<>();
        final List<String> errors = new ArrayList<>();

        @Override public boolean record(Record r) {
            return lines.add(r.isText() ? r.line() : r.fields().toString());
        }

        @Override public void error(String message) {
            errors.add(message);
        }

        @Override public void file(String name, String url) {
        }

        @Override public void end(int status, Map<String, Object> vars) {
        }
    }
}
