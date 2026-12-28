package io.github.dimipaun.besh.e2e;

import static io.github.dimipaun.besh.e2e.E2e.USER;
import static io.github.dimipaun.besh.e2e.E2e.builder;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.e2e.E2e.Audit;
import io.github.dimipaun.besh.e2e.E2e.Sink;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** The {@code time} keyword through {@link Shell}. No test compares a duration. */
class TimeE2ETest {
    private static final String REAL = "real [0-9]+\\.[0-9]{3}s";
    private static final List<String> RAN = new CopyOnWriteArrayList<>();

    /** Asks only with {@code --force}. */
    @Command(name = "cmd")
    @Accepts(InputKind.ANY)
    public static class Cmd implements ShellCommand, ConfirmWhen {
        @Option(names = "--force") boolean force;
        @Parameters List<String> ids = List.of();

        @Override
        public Optional<String> confirmPrompt() {
            return force ? Optional.of("Remove " + ids + "?") : Optional.empty();
        }

        @Override
        public int run(Input in, Output out, Context ctx) {
            RAN.add((force ? "removed " : "read ") + ids);
            return 0;
        }
    }

    @Command(name = "fail")
    public static class Fail implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            return 3;
        }
    }

    /** Runs until the time limit. */
    @Command(name = "hang")
    public static class Hang implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            while (!ctx.isCancelled()) {
                Thread.onSpinWait();
            }
            return 0;
        }
    }

    /** A host's own command named like the keyword. */
    @Command(name = "time")
    public static class HostTime implements ShellCommand {
        @Parameters List<String> words = List.of();

        @Override
        public int run(Input in, Output out, Context ctx) {
            out.print("host " + words);
            return 0;
        }
    }

    private final Audit audit = new Audit();
    private final Shell shell = shell(Duration.ofSeconds(30));

    private Shell shell(Duration limit) {
        return builder().command(Cmd.class).command(Fail.class).command(Hang.class)
                .authorizer(AllowListAuthorizer.of("cmd", "fail", "hang", "echo", "cat", "head", "count", "each", "list-users"))
                .auditor(audit).limits(DefaultLimits.builder().maxExecutionTime(limit).build()).build();
    }

    @BeforeEach
    void reset() {
        RAN.clear();
        E2e.Secret.RUNS.set(0);
    }

    private Prepared prepare(String script, String... flags) {
        return shell.prepare(USER, script, Map.of(), Map.of(), Set.of(flags), false);
    }

    private Sink run(String script, String... flags) {
        return E2e.run(shell, script, Map.of(), Map.of(), Set.of(flags));
    }

    private Sink confirmed(String script) {
        Sink s = new Sink();
        shell.run(USER, script, Map.of(), Map.of(), Set.of(), true, s);
        return s;
    }

    private static List<String> lines(Sink s) {
        return s.records.stream().map(Record::line).toList();
    }

    private static void timedOnce(Sink s) {
        assertThat(s.errors).singleElement().asString().matches(REAL);
    }

    // ---- the message

    @Test
    void reportsAfterThePipelineOnTheErrorChannel() {
        Sink s = run("time echo a");
        assertThat(lines(s)).containsExactly("a");
        timedOnce(s);
        assertThat(s.events).containsExactly("record", "error", "end");
        assertThat(s.status).isZero();
        assertThat(audit.commands).extracting(e -> e.command()).as("time itself is not audited").containsExactly("echo");
    }

    @Test
    void theDecimalSeparatorIsADotInEveryLocale() {
        Locale before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"));
            timedOnce(run("time echo a"));
            Locale.setDefault(Locale.GERMANY);
            timedOnce(run("time echo a"));
        } finally {
            Locale.setDefault(before);
        }
    }

    @Test
    void aFailureKeepsItsStatusAndIsTimed() {
        Sink s = run("time fail");
        assertThat(s.status).isEqualTo(3);
        timedOnce(s);
    }

    @Test
    void theMessageFollowsThePipelinesOwnMessages() {
        Sink s = run("time head < missing", "pipefail");
        assertThat(s.status).isEqualTo(1);
        assertThat(s.errors).hasSize(2);
        assertThat(s.errors.get(0)).endsWith("cannot read the input");
        assertThat(s.errors.get(1)).matches(REAL);
    }

    @Test
    @Timeout(30)
    void theTimeLimitIsTimedToo() {
        Sink s = E2e.run(shell(Duration.ofMillis(500)), "time hang", Map.of(), Map.of(), Set.of());
        assertThat(s.status).isEqualTo(124);
        assertThat(s.errors).hasSize(2);
        // which of the two the executor says depends on whether it or the command sees the deadline first
        assertThat(s.errors.get(0)).isIn("execution time limit exceeded", "cancelled");
        assertThat(s.errors.get(1)).as("in seconds: the test ends within 30").matches("real [0-9]{1,2}\\.[0-9]{3}s");
    }

    // ---- what is timed, and where the message does not go

    @Test
    void timesAWholePipelineAndStaysOutOfThePipe() {
        Sink s = run("time echo a | count");
        assertThat(s.fields()).isEqualTo(run("echo a | count").fields());
        timedOnce(s);
    }

    @Test
    void staysOutOfARedirect() {
        Sink s = run("time echo a > report; head < report");
        assertThat(lines(s)).containsExactly("a");
        timedOnce(s);
    }

    @Test
    void staysOutOfASubstitution() {
        Sink s = run("x=$(time echo a); echo \"[$x]\"");
        assertThat(lines(s)).containsExactly("[a]");
        timedOnce(s);
    }

    @Test
    void timesOnlyTheFirstPipelineOfAList() {
        Sink s = run("time echo a && echo b");
        assertThat(lines(s)).containsExactly("a", "b");
        assertThat(s.events).containsExactly("record", "error", "record", "end");
        timedOnce(s);
        assertThat(run("time fail && echo b").records).isEmpty();
        assertThat(lines(run("echo a && time echo b"))).containsExactly("a", "b");
    }

    @Test
    void timesACompound() {
        Sink s = run("time if echo a; then echo b; fi");
        assertThat(lines(s)).containsExactly("a", "b");
        assertThat(s.events).containsExactly("record", "record", "error", "end");
        timedOnce(s);
    }

    @Test
    void worksWhereverAPipelineMayStart() {
        Sink s = run("if time fail; then echo no; else time echo a; fi; list-users | each { time echo b }");
        assertThat(lines(s)).containsExactly("a", "b", "b");
        assertThat(s.errors).hasSize(4).allSatisfy(e -> assertThat(e).matches(REAL));
    }

    // ---- flags

    @Test
    void errexitActsOnThePipelinesStatus() {
        Sink s = run("time fail; echo b", "errexit");
        assertThat(s.status).isEqualTo(3);
        assertThat(s.records).isEmpty();
        timedOnce(s);
        assertThat(lines(run("time fail || echo b", "errexit"))).as("a checked failure").containsExactly("b");
        assertThat(lines(run("if time fail; then echo a; fi; echo b", "errexit"))).containsExactly("b");
        assertThat(lines(run("time fail; echo b"))).as("without errexit").containsExactly("b");
    }

    @Test
    void pipefailActsInsideThePipeline() {
        Sink s = run("time fail | count", "pipefail");
        assertThat(s.status).isEqualTo(3);
        timedOnce(s);
        assertThat(run("time fail | count").status).isZero();
    }

    // ---- parse errors, at the word

    @ParameterizedTest
    @ValueSource(strings = {"time", "time; echo a", "time\necho a", "time && echo a", "time | count", "time # a", "time > f"})
    void timeNeedsACommand(String script) {
        assertThat(prepare(script)).isEqualTo(new Prepared.Invalid("expected a command after 'time'", 1, 1));
    }

    @Test
    void timeCannotBeRepeated() {
        assertThat(prepare("time time echo a")).isEqualTo(new Prepared.Invalid("'time' cannot be repeated", 1, 6));
    }

    @Test
    void timeCannotStandInsideAPipeline() {
        Prepared refused = new Prepared.Invalid("'time' goes before the whole pipeline", 1, 10);
        assertThat(prepare("echo a | time count")).isEqualTo(refused);
        assertThat(prepare("echo a | time")).isEqualTo(refused);
    }

    // ---- the checks see the commands behind it

    @Test
    void aDeniedCommandIsDenied() {
        for (String script : List.of("time secret", "time echo a | secret", "echo $(time secret)",
                "time if echo a; then secret; fi", "list-users | each { time secret }")) {
            assertThat(prepare(script)).as(script).isEqualTo(new Prepared.Denied(List.of("secret")));
            Sink s = run(script);
            assertThat(s.status).as(script).isEqualTo(Shell.DENIED_STATUS);
            assertThat(s.errors).as(script).containsExactly("not available: secret");
        }
        assertThat(E2e.Secret.RUNS).hasValue(0);
    }

    @Test
    void aCommandThatAsksIsConfirmed() {
        assertThat(prepare("time cmd --force x")).isEqualTo(asks("Remove [x]?"));
        assertThat(run("time cmd --force x").status).isEqualTo(Shell.MISSING_STATUS);
        assertThat(RAN).isEmpty();
        Sink s = confirmed("time cmd --force x");
        assertThat(s.status).isZero();
        assertThat(RAN).containsExactly("removed [x]");
        timedOnce(s);
    }

    @Test
    void aComputedOptionInABlockIsRefusedWhileRunning() {
        String script = "[{\"o\": \"--force\"}] | each { time cmd $it.o }";
        Map<String, Object> vars = Map.of("it", Map.of("o", "req")); // not the value the block uses
        assertThat(shell.prepare(USER, script, vars, Map.of(), Set.of(), false)).isEqualTo(new Prepared.Ready());
        Sink s = E2e.run(shell, script, vars, Map.of(), Set.of());
        assertThat(RAN).isEmpty();
        assertThat(s.errors).hasSize(2);
        assertThat(s.errors.get(0)).isEqualTo("1:" + (script.indexOf("cmd") + 1)
                + ": cmd: an argument computed while running must not start with '-'");
        assertThat(s.errors.get(1)).matches(REAL);
    }

    @Test
    void anInputPathIsAskedFor() {
        assertThat(prepare("time cat @./f"))
                .isEqualTo(new Prepared.Missing(List.of(new Item(Item.Kind.UPLOAD, "./f", null))));
    }

    @Test
    void aMissingVariableIsAskedForUnderNounset() {
        assertThat(prepare("time echo $x", "nounset"))
                .isEqualTo(new Prepared.Missing(List.of(new Item(Item.Kind.VARIABLE, "x", null))));
        assertThat(prepare("list-users | each { time echo $it.name }", "nounset")).isEqualTo(new Prepared.Ready());
    }

    private static Prepared asks(String prompt) {
        return new Prepared.Missing(List.of(new Item(Item.Kind.CONFIRM, "cmd", prompt)));
    }

    // ---- a host's own command

    @Test
    void aQuotedTimeIsTheHostsCommand() {
        Shell own = builder().command(HostTime.class).authorizer(AllowListAuthorizer.of("time", "head")).build();
        Sink s = E2e.run(own, "'time' a; 'time' b | head; time 'time' c");
        assertThat(lines(s)).containsExactly("host [a]", "host [b]", "host [c]");
        timedOnce(s);
    }
}
