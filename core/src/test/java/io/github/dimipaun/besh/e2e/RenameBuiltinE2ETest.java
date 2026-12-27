package io.github.dimipaun.besh.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.ShellBuilder;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.spi.Auditor.CommandEntry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/** The spec's acceptance test 4 through {@link Shell}: a host command and the renamed built-in side by side. */
class RenameBuiltinE2ETest {

    /** The host's own {@code group}: puts every record in a team. */
    @Command(name = "group", aliases = "sort")
    @Accepts(InputKind.RECORDS)
    @Emits(OutputKind.RECORDS)
    public static class HostGroup implements ShellCommand {
        @Parameters String team;

        @Override
        public int run(Input in, Output out, Context ctx) {
            for (Record r; (r = in.read()) != null;) {
                if (!out.emit(Record.of("name", r.fields().get("name"), "team", team))) break;
            }
            return 0;
        }
    }

    /** The host's own {@code t2r}, which has nothing to do with converting text. */
    @Command(name = "t2r")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.NONE)
    public static class HostT2r implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }

    private static final AllowListAuthorizer NAMES = AllowListAuthorizer.of("list-users", "date", "echo", "each",
            "group", "group-by", "sort-by", "t2r");

    private final E2e.Audit audit = new E2e.Audit();

    private ShellBuilder builder() {
        return Shell.builder().command(E2e.ListUsers.class).command(E2e.Date.class).command(HostGroup.class)
                .renameBuiltin("group", "group-by").renameBuiltin("sort", "sort-by")
                .authorizer(NAMES).auditor(audit);
    }

    @Test
    void theHostsGroupAndTheBuiltinRunInOnePipeline() {
        E2e.Sink sink = E2e.run(builder().build(), "list-users | group staff | group-by team");

        assertThat(sink.errors).isEmpty();
        assertThat(sink.status).isZero();
        assertThat(sink.fields()).singleElement().asString().isEqualTo("{team=staff, count=2}");
        assertThat(audit.commands).extracting(CommandEntry::command)
                .containsExactlyInAnyOrder("list-users", "group", "group-by");
    }

    @Test
    void bothWorkInsideABlockAndASubstitution() {
        E2e.Sink sink = E2e.run(builder().build(),
                "v=$(list-users | group staff | group-by team); echo $v; list-users | each { echo $it | group-by role }");

        assertThat(sink.errors).isEmpty();
        assertThat(sink.fields()).extracting(Object::toString)
                .containsExactly("{team=staff, count=2}", "{role=admin, count=1}", "{role=viewer, count=1}");
    }

    @Test
    void anAliasMayTakeTheNameOfARenamedBuiltin() {
        E2e.Sink sink = E2e.run(builder().build(), "list-users | sort staff");

        assertThat(sink.errors).isEmpty();
        assertThat(sink.fields()).hasSize(2).allSatisfy(r -> assertThat(r).containsEntry("team", "staff"));
        assertThat(audit.commands).extracting(CommandEntry::command).contains("group").doesNotContain("sort");
    }

    @Test
    void theBuiltinsErrorsAndCompletionUseTheNewName() {
        Shell shell = builder().renameBuiltin("grep", "search").authorizer(NAMES.allowing("search")).build();

        assertThat(E2e.run(shell, "list-users | search").errors)
                .containsExactly("search: give either a PATTERN or --where EXPR"); // the built-in's own text
        assertThat(E2e.run(shell, "list-users | group-by").errors).containsExactly("1:14: group-by: invalid arguments");
        assertThat(complete(shell, "list-users | gr")).containsExactly("group", "group-by");
        assertThat(complete(shell, "list-users | group-by --")).containsExactly("--sum");
    }

    @Test
    void theHintNamesTheRenamedConverterAndNeverTheHostsOwnCommand() {
        ShellBuilder renamed = builder().command(HostT2r.class).renameBuiltin("t2r", "to-records");

        assertThat(message(renamed.build())).isEqualTo("'group-by' needs records but gets text"); // may run only the host's t2r
        assertThat(message(renamed.authorizer(NAMES.allowing("to-records")).build()))
                .isEqualTo("'group-by' needs records but gets text; insert 'to-records'");
    }

    private static String message(Shell shell) {
        Prepared p = shell.prepare(E2e.USER, "date | group-by line", Map.of(), Map.of(), Set.of(), false);
        assertThat(p).isInstanceOf(Prepared.Invalid.class);
        return ((Prepared.Invalid) p).message();
    }

    private static List<String> complete(Shell shell, String line) {
        return shell.complete(E2e.USER, line, line.length(), Map.of()).candidates().stream().map(Candidate::text).toList();
    }
}
