package io.github.dimipaun.besh.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.ShellBuilder;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Confirm;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.spi.Auditor.CommandEntry;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.ParsePolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * The spec's acceptance tests 1 to 3 through {@link Shell}. A failing row asserts its text and a non-zero status only:
 * whether planning or the run reports an argument error is not this test's business.
 */
class ParsePolicyE2ETest {
    enum Type { INFO, WARN }

    /** Emits what was bound and what {@code rawArgs()} holds. */
    @Command(name = "probe", aliases = "pb")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.RECORDS)
    public static class Probe implements ShellCommand {
        @Option(names = "-t") Type type;
        @Option(names = "--name") String name;
        @Option(names = "--dry-run") boolean dryRun;
        @Option(names = "--new") String renamed;
        @Parameters(arity = "0..*") List<String> rest = List.of();

        @Override
        public int run(Input in, Output out, Context ctx) {
            out.emit(Record.of("bound", "t=" + type + " name=" + name + " dry=" + dryRun + " new=" + renamed
                    + " rest=" + rest, "raw", ctx.rawArgs()));
            return 0;
        }
    }

    @Command(name = "wipe", aliases = "zap")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.NONE)
    @Confirm("Wipe everything?")
    public static class Wipe implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }

    /** What a host with old habits would write. */
    private static class Lenient implements ParsePolicy {
        private static final Map<String, String> OLD_NAMES = Map.of("-dry-run", "--dry-run", "--old", "--new");

        @Override
        public void configure(CommandLine cl) {
            cl.setCaseInsensitiveEnumValuesAllowed(true).setOverwrittenOptionsAllowed(true);
        }

        @Override
        public List<Object> rewrite(CommandSpec spec, List<Object> args) {
            List<Object> result = new ArrayList<>(args);
            for (int i = 0; i < result.size() && !"--".equals(result.get(i)); i++) {
                if (result.get(i) instanceof String s) {
                    result.set(i, OLD_NAMES.getOrDefault(s, s));
                }
            }
            return result;
        }

        @Override
        public String describe(CommandLine.ParameterException e) {
            return e instanceof CommandLine.UnmatchedArgumentException u ? "unknown: " + u.getUnmatched().get(0) : null;
        }
    }

    /** Allows everything but one command and one argument (null for none); records what it is asked. */
    private static final class Rules implements Authorizer {
        final List<String> names = new CopyOnWriteArrayList<>();
        final List<List<Object>> args = new CopyOnWriteArrayList<>();
        final String deniedCommand;
        final String deniedArgument;

        Rules(String deniedCommand, String deniedArgument) {
            this.deniedCommand = deniedCommand;
            this.deniedArgument = deniedArgument;
        }

        @Override
        public boolean mayRun(String user, String command) {
            names.add(command);
            return !command.equals(deniedCommand);
        }

        @Override
        public boolean mayRun(String user, String command, List<Object> arguments) {
            names.add(command);
            args.add(arguments);
            return !arguments.contains(deniedArgument);
        }
    }

    private final E2e.Audit audit = new E2e.Audit();

    private ShellBuilder builder(ParsePolicy policy) {
        ShellBuilder b = Shell.builder().command(Probe.class).command(Wipe.class).authorizer(new Rules(null, null)).auditor(audit);
        return policy == null ? b : b.parsePolicy(policy);
    }

    /** An empty cell means the row fails, with the text in the next column. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            probe -t info           | false |                                             | invalid arguments
            probe --name a --name b | false |                                             | invalid arguments
            probe -dry-run          | false |                                             | invalid arguments
            probe --bogus           | false |                                             | invalid arguments
            pb x                    | false | t=null name=null dry=false new=null rest=[x] |
            probe -t info           | true  | t=INFO name=null dry=false new=null rest=[]  |
            probe --name a --name b | true  | t=null name=b dry=false new=null rest=[]     |
            probe -dry-run          | true  | t=null name=null dry=true new=null rest=[]   |
            probe --bogus           | true  |                                             | unknown: --bogus
            pb x                    | true  | t=null name=null dry=false new=null rest=[x] |
            pb -t info -dry-run     | true  | t=INFO name=null dry=true new=null rest=[]   |
            probe -- -dry-run       | true  | t=null name=null dry=false new=null rest=[-dry-run] |
            probe --name=-dry-run   | true  | t=null name=-dry-run dry=false new=null rest=[] |
            pb --bogus              | true  |                                             | unknown: --bogus
            """)
    void everyRowOfTheTableWithAndWithoutAPolicy(String script, boolean policy, String bound, String error) {
        E2e.Sink sink = E2e.run(builder(policy ? new Lenient() : null).build(), script);

        if (bound == null) {
            assertThat(sink.errors).containsExactly("1:1: probe: " + error); // the canonical name, also for pb
            assertThat(sink.status).isNotZero();
            assertThat(sink.records).isEmpty();
        } else {
            assertThat(sink.errors).isEmpty();
            assertThat(sink.status).isZero();
            assertThat(sink.fields()).singleElement().satisfies(r -> assertThat(r).containsEntry("bound", bound));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"probe --new x", "probe --old x", "pb --old x",
            "echo {\"a\": 1} | each { probe --old x }", "v=$(probe --old x)", "if echo; then pb --old x; fi"})
    void aRuleThatRefusesTheNewNameAlsoRefusesTheOldOne(String script) {
        Rules rules = new Rules(null, "--new");
        E2e.Sink sink = E2e.run(builder(new Lenient()).authorizer(rules).build(), script);

        assertThat(sink.errors).singleElement().asString()
                .contains("not available: " + (script.contains("pb") ? "pb" : "probe")); // as typed
        assertThat(rules.args).contains(List.of("--new", "x")).allSatisfy(a -> assertThat(a).doesNotContain("--old"));
        assertThat(rules.names).contains("probe").doesNotContain("pb");
        assertThat(audit.commands).extracting(CommandEntry::command).doesNotContain("probe", "pb");
    }

    @ParameterizedTest
    @ValueSource(strings = {"probe --old x", "pb --old x", "echo {\"a\": 1} | each { pb --old x }",
            "v=$(pb --old x); echo $v", "o=--old; pb $o x"})
    void theCommandTheAuditAndRawArgsGetTheRewrittenArguments(String script) {
        E2e.Sink sink = E2e.run(builder(new Lenient()).build(), script);

        assertThat(sink.errors).isEmpty();
        assertThat(sink.status).isZero();
        assertThat(sink.fields()).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("bound", "t=null name=null dry=false new=x rest=[]")
                .containsEntry("raw", List.of("--new", "x")));
        assertThat(audit.commands).filteredOn(e -> !Set.of("echo", "each").contains(e.command()))
                .singleElement().satisfies(e -> {
                    assertThat(e.command()).isEqualTo("probe");
                    assertThat(e.args()).isEqualTo(List.of("--new", "x"));
                });
    }

    @Test
    void aPolicyCannotMakePicocliReadAFile(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("args"), "--name from-the-file");
        Shell shell = builder(new ParsePolicy() {
            @Override
            public void configure(CommandLine cl) {
                cl.setExpandAtFiles(true);
            }
        }).build();

        E2e.Sink sink = E2e.run(shell, "probe '@" + file + "'");

        assertThat(sink.errors).isEmpty();
        assertThat(sink.fields()).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("bound", "t=null name=null dry=false new=null rest=[@" + file + "]"));
    }

    @Test
    void builtinsIgnoreThePolicyAlsoWhenRenamed() {
        Shell shell = builder(new Lenient()).renameBuiltin("tail", "last").build();

        for (String name : List.of("head", "last")) {
            for (String args : List.of(" -n 1 -n 2", " --bogus")) { // refused by the strict parser, not described
                E2e.Sink sink = E2e.run(shell, "echo a | " + name + args);
                assertThat(sink.errors).containsExactly("1:10: " + name + ": invalid arguments");
                assertThat(sink.status).isNotZero();
            }
        }
        assertThat(E2e.run(shell, "echo '--old' | head -n 1").fields()).containsExactly(Map.of("line", "--old"));
        E2e.run(shell, "echo --old -dry-run");
        assertThat(audit.commands.get(audit.commands.size() - 1).args()).isEqualTo(List.of("--old", "-dry-run"));
    }

    @Test
    void planningKnowsAnAliasByItsCanonicalName() {
        Rules rules = new Rules(null, null);
        Shell shell = builder(null).authorizer(rules).build();

        assertThat(prepare(shell, "zap")).isInstanceOfSatisfying(Prepared.Missing.class, m -> assertThat(m.items())
                .singleElement().satisfies(i -> {
                    assertThat(i.name()).isEqualTo("wipe");
                    assertThat(i.prompt()).isEqualTo("Wipe everything?");
                }));
        assertThat(prepare(shell, "echo a | pb")).isInstanceOfSatisfying(Prepared.Invalid.class,
                i -> assertThat(i.message()).startsWith("'probe' reads no input"));
        assertThat(rules.names).contains("wipe", "probe").doesNotContain("zap", "pb");
    }

    @Test
    void aDeniedAliasLooksLikeAnUnknownCommand() {
        Shell shell = builder(new Lenient()).authorizer(new Rules("probe", null)).build();

        assertThat(prepare(shell, "pb x")).isEqualTo(new Prepared.Denied(List.of("pb")));
        assertThat(prepare(shell, "nosuch x")).isEqualTo(new Prepared.Denied(List.of("nosuch")));
        assertThat(complete(shell, "pb --")).isEmpty();
    }

    @Test
    void completionOffersCanonicalNamesAndTheOptionsOfAnAlias() {
        Shell shell = builder(new Lenient()).build();

        assertThat(complete(shell, "p")).containsExactly("probe");
        assertThat(complete(shell, "pb --n")).containsExactly("--name", "--new");
        assertThat(complete(shell, "pb -t ")).containsExactly("INFO", "WARN");
    }

    private static Prepared prepare(Shell shell, String script) {
        return shell.prepare(E2e.USER, script, Map.of(), Map.of(), Set.of(), false);
    }

    private static List<String> complete(Shell shell, String line) {
        return shell.complete(E2e.USER, line, line.length(), Map.of()).candidates().stream().map(Candidate::text).toList();
    }
}
