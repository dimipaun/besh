package io.github.dimipaun.besh.engine.interp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.util.RawValue;
import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.engine.plan.Plan;
import io.github.dimipaun.besh.engine.plan.Planner;
import io.github.dimipaun.besh.engine.registry.DefaultCommandRegistry;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.parse.ScriptParser;
import java.time.Instant;
import java.util.*;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** The run-time write guard of a {@link ConfirmWhen} command (F65, F66, F73, F74), with the real parser and binder. */
class ConfirmGuardTest {
    @Command(name = "cmd", aliases = "c")
    static final class Cmd implements ShellCommand, ConfirmWhen {
        @Option(names = "--remove") boolean remove;
        @Option(names = "--remove-all") boolean removeAll;
        @Option(names = "-i") boolean info;
        @Option(names = "-r") boolean r;
        @Option(names = "--force") boolean force;
        @Option(names = "--limit") int limit;
        @Option(names = "--company") String company;
        @Parameters List<String> rest = List.of();

        @Override
        public Optional<String> confirmPrompt() {
            if ("throws".equals(company)) throw new IllegalStateException("secret-detail");
            if ("error".equals(company)) throw new AssertionError("secret-detail");
            if ("null".equals(company)) return null;
            if ("vm".equals(company)) throw VM_ERROR;
            return remove || removeAll || r || force ? Optional.of("Remove secret-detail?") : Optional.empty();
        }

        @Override
        public int run(Input in, Output out, Context ctx) {
            out.print("ran " + company + " " + rest);
            return 0;
        }
    }

    private static final InternalError VM_ERROR = new InternalError("boom"); // the one kind that breaks nothing
    private static final String OPTION = ": cmd: an argument computed while running must not start with '-'";
    private static final String CONFIRM = ": cmd: needs confirmation";

    private final Kit k = new Kit();
    private final DefaultCommandRegistry real = new DefaultCommandRegistry().register(Cmd.class);
    private final Map<String, Object> vars = new HashMap<>();
    private final Set<String> flags = new HashSet<>();
    private UnaryOperator<List<Object>> rewrite = a -> a;
    private boolean hidden;
    private int binds;
    private int given;

    private final CommandRegistry registry = new CommandRegistry() {
        public Collection<CommandInfo> commands() { return real.commands(); }
        public Optional<CommandInfo> find(String n) { return real.find(n).or(() -> k.registry.find(n)); }
        public List<Object> rewrite(String n, List<Object> args) { return n.equals("cmd") ? rewrite.apply(args) : args; }
        public ShellCommand instantiate(String n, List<Object> args) {
            if (!n.equals("cmd")) return k.registry.instantiate(n, args);
            binds++;
            ShellCommand bound = real.instantiate(n, args);
            return hidden ? (in, out, ctx) -> bound.run(in, out, ctx) : bound;
        }
        public boolean confirmsWhen(String n) { return real.confirmsWhen(n); }
    };

    ConfirmGuardTest() {
        k.def("give", (in, out, ctx, a) -> { given++; out.print((String) a.get(0)); return 0; });
        k.def("each", (in, out, ctx, a) -> ctx.runBlock((Block) a.get(0), Map.of(), out));
    }

    /** The position of the one-line script's node that starts where {@code text} first occurs. */
    private static Position at(String script, String text) {
        int i = script.indexOf(text);
        assertThat(i).isNotNegative();
        return new Position(i, 1, i + 1);
    }

    private int run(String script, Set<Position> asked, Set<Position> computed) {
        return new Interpreter(registry, k.executor, k.stager, k.authorizer, k.auditor, k.limits)
                .run(new ScriptParser(k.limits).parse(script), new Interpreter.Request("alice", vars, Map.of(), flags,
                        Instant.now().plusSeconds(60), () -> false, asked, computed), k.out).status();
    }

    /** Every prompt of the first {@code cmd} is announced, so only the option check can refuse. */
    private int runAsked(String script, String... words) {
        Set<Position> computed = new HashSet<>();
        for (String w : words) computed.add(at(script, w));
        return run(script, Set.of(at(script, "cmd")), computed);
    }

    private void assertRefused(int status, String script, String message) {
        assertThat(status).isEqualTo(125);
        assertThat(k.errs).containsExactly(at(script, "cmd") + message);
        assertThat(k.lines).isEmpty();
        assertThat(k.audit).noneMatch(e -> e.command().equals("cmd"));
        assertThat(k.stagerCalls).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "$x           | --remove",
        "${x}         | --remove",
        "\"$x\"       | --remove",
        "--remove$x   | -all",
        "'--remove'$x | -all",
        "\"--remove$x\" | -all",
        "-$x          | -remove-all",
        "-i$x         | r",
        "$x=$req      | --force",
        "$x=true      | --force",
        "\"$x\"=true  | --force",
        "\"$x=\"$req  | --force",
        "$x           | --",
        "$(give $x)   | --remove",
    })
    void aComputedWordThatBecomesAnOptionIsRefusedBeforeBinding(String word, String x) {
        vars.putAll(Map.of("x", x, "req", "true"));
        String script = "cmd " + word;
        assertRefused(runAsked(script, word), script, OPTION);
        assertThat(binds).isZero();
    }

    @Test
    void aNumberCountsAsTheTextTheBinderGets() {
        for (Object n : List.of(-5, -5L, -0.5, new java.math.BigInteger("-99999999999999999999"))) {
            k.errs.clear();
            vars.put("x", n);
            assertRefused(runAsked("cmd $x", "$x"), "cmd $x", OPTION);
        }
        vars.put("x", 5);
        assertThat(runAsked("cmd $x", "$x")).isZero();
    }

    @Test
    void everyElementOfASpreadIsChecked() {
        for (Object last : List.of("--remove", -5, "--")) {
            k.errs.clear();
            vars.put("l", List.of("a", last));
            assertRefused(runAsked("cmd ...$l", "...$l"), "cmd ...$l", OPTION);
        }
        assertThat(binds).isZero();
        vars.put("l", List.of());
        assertThat(runAsked("cmd ...$l", "...$l")).isZero();
        vars.put("l", Arrays.asList("a", null, Map.of("-k", "-v")));
        assertThat(runAsked("cmd ...$l", "...$l")).isZero();
        assertThat(k.lines).containsExactly("ran null []", "ran null [a, null, {\"-k\":\"-v\"}]");
    }

    @Test
    void aLargeListIsNeitherRefusedNorChargedByTheCheck() {
        vars.put("x", Collections.nCopies(6, "y".repeat(100_000)));
        assertThat(runAsked("cmd $x", "$x")).isZero();
        assertThat(k.errs).isEmpty();
        assertThat(k.lines).hasSize(1);
    }

    @Test
    void aVirtualMachineErrorFromThePromptIsNotSwallowed() {
        assertThatThrownBy(() -> run("cmd --company vm; echo next", Set.of(), Set.of())).isSameAs(VM_ERROR);
        assertThat(k.errs).isEmpty();
        assertThat(k.lines).isEmpty();
    }

    /** A wrapper that hides the interface, as a host's registry may add: whether it asks is unknown, so it is refused. */
    @Test
    void aCommandThatHidesItsPromptIsRefusedUnlessAnnounced() {
        hidden = true;
        String script = "cmd --company a";
        assertRefused(run(script, Set.of(), Set.of()), script, CONFIRM);
        k.errs.clear();
        assertThat(run(script, Set.of(at(script, "cmd")), Set.of())).isZero();
        assertThat(k.lines).containsExactly("ran a []");
    }

    @Test
    void aRenamedBuiltinAsksUnderItsNewName() {
        CommandRegistry renamed = new DefaultCommandRegistry()
                .registerBuiltins(List.of(Cmd.class), List.of(Map.entry("cmd", "zap")));
        assertThat(renamed.confirmsWhen("zap")).isTrue();
        assertThat(renamed.confirmsWhen("cmd")).isFalse();
        Interpreter in = new Interpreter(renamed, k.executor, k.stager, k.authorizer, k.auditor, k.limits);
        var script = new ScriptParser(k.limits).parse("zap --company a; zap --remove");
        var request = new Interpreter.Request("alice", vars, Map.of(), flags, Instant.now().plusSeconds(60), () -> false);

        Plan plan = new Planner(renamed, k.authorizer, k.limits)
                .plan("alice", script, ArgumentPlans.of(in, request, Set.of(), Set.of()));
        assertThat(plan).isEqualTo(new Plan.Ok(List.of(new Item(Item.Kind.CONFIRM, "zap", "Remove secret-detail?")),
                Set.of(new Position(17, 1, 18)), Set.of()));

        assertThat(in.run(script, request, k.out).status()).isEqualTo(125);
        assertThat(k.lines).containsExactly("ran a []");
        assertThat(k.errs).containsExactly("1:18: zap: needs confirmation");
    }

    @Test
    void anErrorFromThePromptRefusesOnlyThatCommand() {
        assertThat(run("cmd --company error; echo next", Set.of(), Set.of())).isZero();
        assertThat(k.errs).containsExactly("1:1" + CONFIRM);
        assertThat(k.lines).containsExactly("next");
    }

    /** Jackson writes a {@code RawValue} as it stands, so it would bind as the option. */
    @Test
    void aHostObjectThatIsNoJsonValueIsRefused() {
        for (Object o : List.of(new RawValue("--remove"), new RawValue("a"), new StringBuilder("--remove"), 'c')) {
            k.errs.clear();
            vars.put("x", o);
            assertRefused(runAsked("cmd $x", "$x"), "cmd $x", OPTION);
            k.errs.clear();
            vars.put("l", List.of("a", o));
            assertRefused(runAsked("cmd ...$l", "...$l"), "cmd ...$l", OPTION);
        }
        assertThat(binds).isZero();
        vars.put("l", Arrays.asList(null, true, Map.of("a", 1), List.of(1), Record.of("a", 1)));
        assertThat(runAsked("cmd ...$l", "...$l")).isZero();
    }

    @Test
    void theWordsAfterASpreadKeepTheirOwnValues() {
        vars.putAll(Map.of("l", List.of("a", "b", "c"), "req", "-i", "x", "--remove"));
        assertThat(runAsked("cmd ...$l $req", "...$l")).isZero(); // -i is a known word, not an element of the spread
        assertRefusedAfterOneRun("cmd ...$l $x");
    }

    private void assertRefusedAfterOneRun(String script) {
        k.lines.clear();
        k.audit.clear();
        assertRefused(runAsked(script, "...$l", "$x"), script, OPTION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"--company=$x", "\"--company=$x\"", "'--company='$x", "--comp\"any=$x\"", "--company=a$x"})
    void aValueAfterALiteralEqualsSignIsAllowed(String word) {
        vars.put("x", "-acme"); // picocli itself refuses the exact name of an option here
        assertThat(runAsked("cmd " + word, word)).isZero();
        assertThat(k.lines).singleElement().asString().contains("-acme []");
        assertThat(k.errs).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"--", "'--'", "\"--\"", "-'-'"})
    void aWordAfterALiteralDoubleDashIsAllowed(String dashes) {
        vars.put("x", "--remove");
        assertThat(runAsked("cmd " + dashes + " $x", "$x")).isZero();
        assertThat(k.lines).containsExactly("ran null [--remove]");
    }

    @Test
    void onlyAnEarlierLiteralDoubleDashEndsTheCheck() {
        vars.putAll(Map.of("x", "--remove", "req", "--"));
        for (String script : List.of("cmd $x -- a", "cmd $req $x")) { // $req is known, yet not literal text
            k.errs.clear();
            assertRefused(runAsked(script, "$x"), script, OPTION);
        }
    }

    @Test
    void aWordThePlanKnewIsNotChecked() {
        vars.put("req", "--remove");
        assertThat(runAsked("cmd $req")).isZero();
        assertThat(k.lines).hasSize(1);
    }

    @Test
    void aSubstitutionRunsOnce() {
        assertThat(runAsked("cmd $(give a) b", "$(give")).isZero();
        assertThat(given).isEqualTo(1);
        assertThat(k.lines).containsExactly("ran null [a, b]");
    }

    @Test
    void theCheckReadsTheWordsAsTheyWereBeforeTheRewrite() {
        rewrite = a -> { a.replaceAll(v -> "changed"); return a; }; // breaks its contract: edits the list it got
        vars.put("x", "--remove");
        assertRefused(runAsked("cmd $x", "$x"), "cmd $x", OPTION);
    }

    @Test
    void theTotalSizeOfTheWordsStaysBounded() {
        vars.put("x", "y".repeat((int) (k.limits.maxVariableBytes() / 3)));
        assertThat(runAsked("cmd $x $x $x $x", "$x")).isEqualTo(1);
        assertThat(k.errs).singleElement().asString().endsWith("variable exceeds the size limit");
        assertThat(k.lines).isEmpty();
    }

    @Test
    void aDeniedCommandIs127WhateverItsArguments() {
        k.denied.add("cmd");
        vars.put("x", "--remove");
        assertThat(runAsked("cmd $x", "$x")).isEqualTo(127);
        assertThat(run("cmd --remove", Set.of(), Set.of())).isEqualTo(127);
        assertThat(k.errs).containsExactly("1:1: not available: cmd", "1:1: not available: cmd");
        assertThat(binds).isZero();
    }

    @Test
    void aBindErrorIsReportedAsToday() {
        assertThat(run("cmd --limit x --remove", Set.of(), Set.of())).isEqualTo(1);
        assertThat(k.errs).containsExactly("1:1: cmd: invalid arguments");
    }

    @ParameterizedTest
    @ValueSource(strings = {"--remove", "--company throws", "--company error", "--company null"})
    void aPromptThePlanDidNotAnnounceIsRefused(String args) {
        String script = "cmd " + args + " > report";
        assertRefused(run(script, Set.of(), Set.of()), script, CONFIRM);
        k.errs.clear();
        assertThat(run(script, Set.of(at(script, "cmd")), Set.of())).isZero(); // announced: it runs
        assertThat(k.errs).isEmpty();
        assertThat(k.audit).hasSize(1);
        assertThat(k.stagerCalls).isNotEmpty();
    }

    @Test
    void aCommandThatDoesNotAskRunsUnannounced() {
        assertThat(run("cmd --company a", Set.of(), Set.of())).isZero();
        assertThat(k.lines).containsExactly("ran a []");
    }

    @Test
    void anAnnouncementCoversItsOwnPositionOnly() {
        String script = "cmd --remove a; c --remove b";
        assertThat(run(script, Set.of(at(script, "cmd")), Set.of())).isEqualTo(125);
        assertThat(k.lines).containsExactly("ran null [a]");
        assertThat(k.errs).containsExactly(at(script, "c --") + CONFIRM); // the canonical name, though an alias was typed
    }

    @Test
    void aRequestWithoutTheTwoSetsRefusesEveryPrompt() {
        var r = new Interpreter.Request("alice", vars, Map.of(), flags, Instant.now().plusSeconds(60), () -> false);
        int status = new Interpreter(registry, k.executor, k.stager, k.authorizer, k.auditor, k.limits)
                .run(new ScriptParser(k.limits).parse("cmd --remove"), r, k.out).status();
        assertRefused(status, "cmd --remove", CONFIRM);
    }

    @Test
    void theGuardHoldsInsideABlockASubstitutionAndALoop() {
        vars.putAll(Map.of("x", "--remove", "l", List.of("a", "b")));
        for (String around : List.of("each { % }", "echo $(%)", "for i in $l; do %; done")) {
            for (String inner : List.of("cmd $x", "cmd --remove")) {
                k.errs.clear();
                String script = around.replace("%", inner);
                Set<Position> computed = inner.contains("$x") ? Set.of(at(script, "$x")) : Set.of();
                run(script, Set.of(), computed);
                assertThat(k.errs).as(script).isNotEmpty().containsOnly(
                        at(script, "cmd") + (computed.isEmpty() ? CONFIRM : OPTION));
            }
        }
        assertThat(k.errs).hasSize(2); // the loop went on after the first refusal
        assertThat(k.audit).noneMatch(e -> e.command().equals("cmd"));
    }

    @Test
    void aRefusalFollowsTheScriptLikeAny127() {
        for (String c : List.of("cmd $x", "cmd --remove")) {
            vars.put("x", "--remove");
            String[] word = c.contains("$x") ? new String[] {"$x"} : new String[0];
            assertThat(runGuarded("if " + c + "; then echo yes; else echo no; fi", word)).isZero();
            assertThat(runGuarded(c + " || echo or", word)).isZero();
            assertThat(runGuarded(c + "; echo next", word)).isZero();
            assertThat(runGuarded("echo first | " + c + " | echo last", word)).isEqualTo(125);
            assertThat(k.lines).containsExactly("no", "or", "next");
            flags.addAll(Set.of("errexit", "pipefail"));
            assertThat(runGuarded(c + "; echo next", word)).isEqualTo(125);
            assertThat(runGuarded(c + " | cat; echo next", word)).isEqualTo(125);
            assertThat(runGuarded(c + " || echo or", word)).isZero();
            assertThat(k.lines).containsExactly("no", "or", "next", "or");
            flags.clear();
            k.lines.clear();
        }
    }

    private int runGuarded(String script, String... words) {
        Set<Position> computed = new HashSet<>();
        for (String w : words) computed.add(at(script, w));
        return run(script, Set.of(), computed);
    }
}
