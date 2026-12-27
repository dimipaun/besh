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
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.e2e.E2e.Audit;
import io.github.dimipaun.besh.e2e.E2e.Sink;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.Authorizer;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Option-dependent confirmation and early argument errors through {@link Shell} (part 3 of the spec, D25 to D28). */
class ConfirmWhenE2ETest {
    private static final String GENERIC = "cmd: arguments are computed while running; it may need confirmation";
    private static final String OPTION = ": cmd: an argument computed while running must not start with '-'";
    /** What each {@code cmd} that ran did. */
    private static final List<String> RAN = new CopyOnWriteArrayList<>();
    private static volatile boolean armed;
    private static volatile CountDownLatch binding;

    /** A read, unless {@code --remove} or {@code --force} is given; {@code --confirm} counts as confirmed. */
    @Command(name = "cmd", aliases = "c")
    @Accepts(InputKind.ANY)
    public static class Cmd implements ShellCommand, ConfirmWhen {
        @Option(names = "--info") boolean info;
        @Option(names = "--remove") boolean remove;
        @Option(names = "--force") boolean force;
        @Option(names = "--late") boolean late;
        @Option(names = "--confirm") boolean confirm;
        @Option(names = "--limit") int limit;
        @Option(names = {"-o", "--opt"}, arity = "0..1") String opt;
        @Option(names = "--all", arity = "0..1", negatable = true) boolean all;
        @Option(names = "--skip", arity = "1..2") List<Integer> skip;
        @Option(names = "--company") String company;
        @Parameters List<String> ids = List.of();

        @Override
        public Optional<String> confirmPrompt() {
            boolean asks = (remove || force || late && armed) && !confirm;
            return asks ? Optional.of("Remove " + (company == null ? "" : company + " ") + (all ? "all " : "") + ids + "?")
                    : Optional.empty();
        }

        @Override
        public int run(Input in, Output out, Context ctx) {
            RAN.add((remove || force ? "removed " : "read ") + (company == null ? "" : company + " ") + ids);
            return 0;
        }
    }

    /** Prints its arguments, one a line. */
    @Command(name = "give")
    public static class Give implements ShellCommand {
        @Parameters List<String> lines = List.of();

        @Override
        public int run(Input in, Output out, Context ctx) {
            lines.forEach(out::print);
            return 0;
        }
    }

    @Command(name = "fail")
    public static class Fail implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            armed = true;
            return 1;
        }
    }

    /** Binding {@code --ms} takes that long, or until an interrupt. */
    @Command(name = "slow")
    public static class Slow implements ShellCommand {
        @Option(names = "--ms")
        void ms(long ms) {
            binding.countDown();
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                // the shell asks whether to stop before the next command
            }
        }

        @Override
        public int run(Input in, Output out, Context ctx) {
            RAN.add("slow");
            return 0;
        }
    }

    private static final Authorizer ALLOW =
            AllowListAuthorizer.of("cmd", "give", "fail", "slow", "echo", "each", "head", "list-users", "split");
    private final Audit audit = new Audit();
    private final Map<String, Object> vars = new HashMap<>();
    private Set<String> flags = Set.of();
    private Shell shell = shell(ALLOW);

    @BeforeEach
    void reset() {
        RAN.clear();
        armed = false;
        binding = new CountDownLatch(1);
    }

    private Shell shell(Authorizer authorizer) {
        return builder().command(Cmd.class).command(Give.class).command(Fail.class).command(Slow.class)
                .authorizer(authorizer).auditor(audit).build();
    }

    private Prepared prepare(String script) {
        return shell.prepare(USER, script, vars, Map.of(), flags, false);
    }

    private Sink run(String script, boolean confirmed) {
        Sink s = new Sink();
        shell.run(USER, script, vars, Map.of(), flags, confirmed, s);
        assertThat(s.ends).isEqualTo(1);
        return s;
    }

    private static Prepared asks(String... prompts) {
        return new Prepared.Missing(List.of(prompts).stream().map(p -> new Item(Item.Kind.CONFIRM, "cmd", p)).toList());
    }

    private static Prepared invalid(String message, int column) {
        return new Prepared.Invalid(message, 1, column);
    }

    private static final Prepared READY = new Prepared.Ready();

    // ---- acceptance test 5

    @Test
    void onlyTheDestructiveFormAsks() {
        assertThat(prepare("cmd --info x")).isEqualTo(READY);
        assertThat(prepare("cmd --remove x --confirm")).isEqualTo(READY);
        assertThat(prepare("cmd --remove x")).isEqualTo(asks("Remove [x]?"));
        assertThat(prepare("c --remove x")).as("an alias").isEqualTo(asks("Remove [x]?"));
        vars.put("id", "101");
        vars.put("opt", "--remove");
        assertThat(prepare("cmd $opt $id; cmd --info $id")).isEqualTo(asks("Remove [101]?"));

        Sink refused = run("cmd --info a; cmd --remove x", false);
        assertThat(refused.status).isEqualTo(Shell.MISSING_STATUS);
        assertThat(RAN).isEmpty();
        assertThat(run("cmd --info a; cmd --remove x", true).status).isZero();
        assertThat(RAN).containsExactly("read [a]", "removed [x]");
    }

    // ---- acceptance test 6

    @Test
    void aLoopAsksOnceAndSkipsAValueThatLooksLikeAnOption() {
        String script = "for u in ...$(give -- a --force b); do cmd --remove $u; done";
        assertThat(prepare(script)).isEqualTo(asks("Remove [<computed>]?"));
        Sink s = run(script, true);
        assertThat(RAN).containsExactly("removed [a]", "removed [b]");
        assertThat(s.errors).containsExactly("1:" + (script.indexOf("cmd") + 1) + OPTION);
    }

    /** The spread stands in as one value; with none or several the literal 101 lands elsewhere, so no text is shown. */
    @Test
    void aSpreadGivesTheGenericItemWhateverItHolds() {
        String script = "cmd --remove --company ...$l 101";
        Map<List<String>, String> runs = Map.of(List.of(), "removed 101 []", List.of("a"), "removed a [101]",
                List.of("a", "b"), "removed a [b, 101]");
        runs.forEach((list, ran) -> {
            RAN.clear();
            vars.put("l", list);
            assertThat(prepare(script)).isEqualTo(asks(GENERIC));
            assertThat(run(script, true).status).isZero();
            assertThat(RAN).containsExactly(ran);
            assertThat(prepare("cmd --info --company ...$l 101")).as("a read").isEqualTo(READY);
        });
    }

    /** The user must not read {@code Remove [<computed>, 101]?} when the value may be an option's own. */
    @Test
    void aComputedWordThatAnOptionMayTakeGivesTheGenericItem() {
        assertThat(prepare("x=$(give true); cmd --remove --no-all $x")).isEqualTo(asks(GENERIC));
        assertThat(prepare("x=$(give 7); cmd --remove --skip 1 $x 101")).isEqualTo(asks(GENERIC));
        assertThat(prepare("x=$(give 7); cmd --remove --skip 1 --company=$x 101")).isEqualTo(asks("Remove <computed> [101]?"));
        assertThat(prepare("x=$(give 7); cmd --skip 1 $x 101")).as("a read").isEqualTo(READY);
    }

    // ---- acceptance test 7

    @Test
    void aComputedOptionNeverReachesRun() {
        String script = "x=$(give -- --remove); cmd $x";
        assertThat(prepare(script)).as("the placeholder is a plain argument").isEqualTo(READY);
        for (boolean confirmed : new boolean[] {false, true}) {
            Sink s = run(script, confirmed);
            assertThat(s.status).isEqualTo(125);
            assertThat(s.errors).containsExactly("1:" + (script.indexOf("cmd") + 1) + OPTION);
        }
        assertThat(RAN).isEmpty();
        assertThat(audit.commands).extracting(Auditor.CommandEntry::command).containsOnly("give");
    }

    /**
     * Wherever the script binds {@code x}, planning must not trust the request's value of it. The run is the
     * reference: in some of these places the binding reaches {@code cmd}, in the others it reads the request's value.
     */
    @ParameterizedTest
    @CsvSource(delimiterString = "=>", quoteCharacter = '`', value = {
        "x=--force; cmd $x => refused",
        "x=$(give -- --force); cmd ${x} => refused",
        "for x in --force; do cmd $x; done => refused",
        "for x in --force; do echo a; done; cmd $x => refused",
        "if x=--force; then cmd $x; fi => refused",
        "if echo a; then x=--force; fi; cmd \"$x\" => refused",
        "if fail; then echo a; else x=--force; fi; cmd $x => refused",
        "fail || x=--force; cmd $x => refused",
        "for i in 1; do for x in --force; do echo a; done; done; cmd $x => refused",
        "echo $(x=--force; cmd $x) => refused",
        "echo \"a $(for x in --force; do cmd $x; done)\" => refused",
        "give [$(x=--force; cmd $x)] => refused",
        "y=$(x=--force; cmd $x) => refused",
        "list-users | head -n 1 | each { x=--force; cmd $x } => refused",
        "list-users | head -n 1 | each { echo $(x=--force; cmd $x) } => refused",
        "list-users | head -n 1 | each { list-users | head -n 1 | each { x=--force; cmd $x } } => refused",
        "echo $(list-users | head -n 1 | each { x=--force; cmd $x }) => refused",
        "echo $(x=--force); cmd $x => read [req]",
        "list-users | each { x=--force }; cmd $x => read [req]",
        "cmd $x; x=--force => read [req]",
    })
    void aNameTheScriptBindsAnywhereIsNotTheRequestsValue(String script, String expected) {
        vars.put("x", "req");
        assertThat(prepare(script)).isEqualTo(READY);
        Sink s = run(script, false);
        if (expected.equals("refused")) {
            assertThat(s.errors).singleElement().asString().endsWith(OPTION);
            assertThat(RAN).isEmpty();
        } else {
            assertThat(s.errors).isEmpty();
            assertThat(RAN).containsExactly(expected);
        }
    }

    /** {@code each} binds {@code it}, and a host's block command may bind any name: no assignment shows it. */
    @ParameterizedTest
    @ValueSource(strings = {
        "[{\"o\": \"--force\"}] | each { cmd $it.o }",
        "[{\"o\": \"--force\"}] | each { cmd ${it.o} }",
        "[{\"o\": \"--force\"}] | each { echo $(cmd $it.o) }",
        "[{\"o\": \"--force\"}] | each { echo \"a $(echo $(cmd $it.o))\" }",
        "[{\"o\": \"--force\"}] | each { if echo a; then cmd $it.o; fi }",
        "[{\"o\": \"--force\"}] | each { for i in 1; do echo a | cmd $it.o; done }",
        "[{\"o\": \"--force\"}] | each { y=$(cmd $it.o) }",
        "echo $([{\"o\": \"--force\"}] | each { echo $(cmd $it.o) })",
    })
    void aNameABlockBindsIsNotTheRequestsValue(String script) {
        vars.put("it", Map.of("o", "req"));
        assertThat(prepare(script)).isEqualTo(READY);
        assertThat(run(script, false).errors).singleElement().asString().endsWith(OPTION);
        assertThat(RAN).isEmpty();
    }

    /** picocli would parse the value of an option whose value is optional once more, so it could be another option. */
    @ParameterizedTest
    @ValueSource(strings = {"--opt=$x", "-o=$x", "--opt=\"$x\"", "\"--opt=$x\"", "--opt='--force'", "--opt=--force"})
    void anAttachedValueNeverBecomesAnotherOption(String word) {
        for (String value : List.of("--force", "--")) {
            RAN.clear();
            String script = "x=$(give -- " + value + "); cmd --remove " + word.replace("--force", value) + " 101";
            Prepared p = prepare(script);
            Sink s = run(script, true);
            assertThat(s.errors).singleElement().asString().endsWith(": cmd: invalid arguments");
            if (word.contains("$x")) {
                assertThat(p).isEqualTo(asks("Remove [101]?"));
                assertThat(s.status).isEqualTo(1);
            } else {
                assertThat(p).isInstanceOf(Prepared.Invalid.class);
                assertThat(s.status).isEqualTo(Shell.INVALID_STATUS);
            }
            assertThat(RAN).isEmpty();
        }
    }

    @Test
    void anAttachedNegativeNumberAndAFixedArityValueStayAllowed() {
        assertThat(run("x=$(give -- -5); cmd --opt=$x a; cmd --opt=-5 b", false).status).isZero();
        assertThat(run("x=$(give -- -acme); cmd --company=$x c", false).status).isZero();
        assertThat(RAN).containsExactly("read [a]", "read [b]", "read -acme [c]");
    }

    /** The rule reads {@code --opt=...} as a value, so nothing may bind {@code --force} from it. */
    @Test
    void anAuthorizerThatReadsAttachedValuesIsNotBypassed() {
        List<List<Object>> allowed = new CopyOnWriteArrayList<>();
        shell = shell(new Authorizer() {
            @Override public boolean mayRun(String user, String command) { return true; }
            @Override public boolean mayRun(String user, String command, List<Object> args) {
                boolean may = args.stream().noneMatch(a -> a.equals("--force"));
                if (may && command.equals("cmd")) allowed.add(args);
                return may;
            }
        });
        assertThat(run("cmd --force 101", true).status).isEqualTo(127);
        assertThat(run("cmd --opt=--force 101", true).status).isEqualTo(Shell.INVALID_STATUS);
        assertThat(allowed).as("the rule let it pass").contains(List.of("--opt=--force", "101"));
        assertThat(RAN).isEmpty();
    }

    // ---- acceptance test 8

    @Test
    void aBadArgumentIsFoundBeforeAnythingRuns() {
        for (String script : List.of("give a; cmd --bogus", "if fail; then cmd --bogus; fi", "cmd --bogus || echo no",
                "echo $(cmd --bogus)", "list-users | each { cmd --bogus }", "give a; head --bogus", "c --bogus")) {
            Prepared p = prepare(script);
            assertThat(p).as(script).isInstanceOf(Prepared.Invalid.class);
            assertThat(((Prepared.Invalid) p).message()).as(script).endsWith("invalid arguments").doesNotContain("bogus");
            int column = script.startsWith("c ") ? 1 : script.indexOf(script.contains("head") ? "head" : "cmd") + 1;
            assertThat(((Prepared.Invalid) p).column()).as(script).isEqualTo(column);
            Sink s = run(script, true);
            assertThat(s.status).isEqualTo(Shell.INVALID_STATUS);
            assertThat(s.records).isEmpty();
        }
        assertThat(audit.commands).isEmpty();
        assertThat(RAN).isEmpty();
    }

    @Test
    void aDeniedCommandIsDeniedWhateverItsArguments() {
        shell = shell(AllowListAuthorizer.of("give"));
        assertThat(prepare("give a; cmd --bogus")).isEqualTo(new Prepared.Denied(List.of("cmd")));
        assertThat(prepare("give --bogus; cmd")).isEqualTo(new Prepared.Denied(List.of("cmd")));
    }

    // ---- nounset (F68)

    @ParameterizedTest
    @ValueSource(strings = {"$n", "${n}", "$n.f", "${n.f}", "\"${n.f}\""})
    void underNounsetAMissingVariableIsAskedForAndIsNoError(String word) {
        String script = "cmd --info --limit " + word;
        flags = Set.of("nounset");
        assertThat(prepare(script)).isEqualTo(new Prepared.Missing(List.of(new Item(Item.Kind.VARIABLE, "n", null))));
        vars.put("n", word.contains(".f") ? Map.of("f", "x") : "x");
        assertThat(prepare(script)).isEqualTo(invalid("cmd: invalid arguments", 1));
        vars.put("n", word.contains(".f") ? Map.of("f", 5) : 5);
        assertThat(prepare(script)).isEqualTo(READY);
        assertThat(run(script, false).status).isZero();
    }

    /** The status of the last command, and a name that the {@code Var} header does not take. */
    @ParameterizedTest
    @ValueSource(strings = {"$?", "${?}", "\"a $?\"", "\"a ${?}\"", "[$?]"})
    void underNounsetNoClientIsAskedForTheLastStatus(String word) {
        flags = Set.of("nounset");
        assertThat(prepare("echo a; cmd " + word)).isEqualTo(READY);
        assertThat(run("echo a; cmd " + word, false).status).isZero();
        assertThat(RAN).hasSize(1);
    }

    @Test
    void underNounsetNoClientIsAskedForANameItCannotSend() {
        flags = Set.of("nounset");
        assertThat(prepare("cmd $\u00e9")).isEqualTo(READY);
        assertThat(run("cmd $\u00e9", false).errors).singleElement().asString().endsWith("unbound variable $\u00e9");
        assertThat(RAN).isEmpty();
    }

    @Test
    void withoutNounsetAMissingVariableIsTheEmptyString() {
        assertThat(prepare("cmd --limit $n")).isEqualTo(invalid("cmd: invalid arguments", 1));
        assertThat(prepare("cmd --remove $n")).isEqualTo(asks("Remove []?"));
    }

    // ---- the plan of a run is its own, and the run checks again

    @Test
    void anAuthorizerThatRefusesAtPlanningAndAllowsLaterStillAsks() {
        boolean[] allow = {false};
        shell = shell(new Authorizer() {
            @Override public boolean mayRun(String user, String command) { return ALLOW.mayRun(user, command); }
            @Override public boolean mayRun(String user, String command, List<Object> args) { return allow[0]; }
        });
        assertThat(prepare("cmd --remove 5")).isEqualTo(asks("cmd: it may need confirmation"));
        assertThat(run("cmd --remove 5", true).status).isEqualTo(127);
        assertThat(RAN).isEmpty();
        allow[0] = true;
        assertThat(run("cmd --remove 5", true).status).isZero();
        assertThat(RAN).containsExactly("removed [5]");
    }

    @Test
    void aPromptThatAppearsOnlyWhileRunningIsRefusedEvenWhenConfirmed() {
        String script = "cmd --remove a; fail; cmd --late b"; // `fail` arms --late, so no plan could announce it
        assertThat(prepare(script)).isEqualTo(asks("Remove [a]?"));
        Sink s = run(script, true);
        assertThat(s.status).isEqualTo(125);
        assertThat(s.errors).containsExactly("1:" + (script.indexOf("cmd --late") + 1) + ": cmd: needs confirmation");
        assertThat(RAN).containsExactly("removed [a]");
    }

    @Test
    void aValueThatDoesNotBindAsTextStillAsksOnlyForTheDestructiveForm() {
        assertThat(prepare("n=$(give 5); cmd --limit $n x")).isEqualTo(READY);
        assertThat(prepare("n=$(give 5); cmd --limit $n --remove x")).isEqualTo(asks(GENERIC));
        assertThat(run("n=$(give 5); cmd --limit $n --remove x", true).status).isZero();
        assertThat(RAN).containsExactly("removed [x]");
    }

    @Test
    void planningIsNotARun() {
        vars.put("x", "a");
        assertThat(prepare("cmd --company=$x {\"k\": $x} [$x]; list-users | each { cmd b } > report")).isEqualTo(READY);
        assertThat(shell.stager().names(USER)).isEmpty();
        assertThat(audit.requests).isEmpty();
        assertThat(audit.commands).isEmpty();
        assertThat(RAN).isEmpty();
        run("cmd $x", false);
        assertThat(audit.requests).hasSize(1);
        assertThat(audit.commands).hasSize(1);
        assertThat(RAN).containsExactly("read [a]");
    }

    // ---- detached requests (F77)

    @Test
    void aDetachedScriptAsksTheSameWay() {
        flags = Set.of(ShellService.DETACH);
        assertThat(prepare("cmd --info x")).isEqualTo(READY);
        assertThat(prepare("cmd --remove x")).isEqualTo(asks("Remove [x]?"));
        assertThat(shell.prepare(USER, "cmd --remove x", vars, Map.of(), flags, true)).isEqualTo(READY);
    }

    @Test
    void anArgumentErrorComesBeforeTheDetachedPathAndThatBeforeAnyItem() {
        flags = Set.of(ShellService.DETACH, "nounset");
        assertThat(prepare("cmd --info @./f; cmd --bogus")).isEqualTo(invalid("cmd: invalid arguments", 18));
        assertThat(prepare("cmd --remove $n; cmd --info @./f"))
                .isEqualTo(invalid("a detached script cannot use @path", 29));
    }

    // ---- when planning stops (F70)

    @Test
    void aLongPlanningRunStopsAtTheLimit() {
        shell = builder().command(Slow.class).authorizer(ALLOW).auditor(audit)
                .limits(DefaultLimits.builder().maxExecutionTime(Duration.ofMillis(200)).build()).build();
        Prepared stopped = invalid("planning exceeds the time limit", 16);
        assertThat(prepare("slow --ms 400; echo a")).isEqualTo(stopped);
        Sink s = run("slow --ms 400; echo a", false);
        assertThat(s.status).isEqualTo(Shell.INVALID_STATUS);
        assertThat(s.errors).containsExactly("1:16: planning exceeds the time limit");
        assertThat(RAN).isEmpty();
    }

    @Test
    @Timeout(60)
    void anInterruptOfTheCallerStopsPlanning() throws Exception {
        for (boolean running : new boolean[] {false, true}) {
            binding = new CountDownLatch(1);
            Object[] got = new Object[2];
            Thread caller = new Thread(() -> {
                got[0] = running ? run("slow --ms 50000; echo a", false).errors : prepare("slow --ms 50000; echo a");
                got[1] = Thread.currentThread().isInterrupted();
            });
            caller.start();
            assertThat(binding.await(20, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            caller.join(20_000);
            assertThat(got).containsExactly(running ? List.of("1:18: planning exceeds the time limit")
                    : invalid("planning exceeds the time limit", 18), true);
        }
        assertThat(RAN).isEmpty();
    }
}
