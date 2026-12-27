package io.github.dimipaun.besh.engine.plan;

import static io.github.dimipaun.besh.api.InputKind.NONE;
import static io.github.dimipaun.besh.api.InputKind.RECORDS;
import static io.github.dimipaun.besh.api.OutputKind.TEXT;
import static io.github.dimipaun.besh.engine.plan.Fx.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Authorizer;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EarlyBindingTest {
    private static final String GENERIC = "co: arguments are computed while running; it may need confirmation";
    private static final String REFUSED = "co: it may need confirmation";

    @BeforeEach
    void resetPositions() { Fx.reset(); }

    /** Every list bound, and every list the argument check saw, in order. */
    private final List<List<Object>> bound = new ArrayList<>();
    private final List<List<Object>> checked = new ArrayList<>();
    private final Set<String> confirmsWhen = new HashSet<>(Set.of("co"));
    private final List<CommandInfo> infos = new ArrayList<>(List.of(
            info("co", NONE, TEXT, null), info("both", NONE, TEXT, "Really?"),
            info("wipe", NONE, TEXT, "Wipe everything?"), info("ok", NONE, TEXT, null), info("recs", RECORDS, TEXT, null)));
    private BiPredicate<String, List<Object>> may = (name, args) -> true;
    private UnaryOperator<List<Object>> rewrite = a -> a;
    /** What binding refuses. */
    private Predicate<List<Object>> binds = a -> true;
    private Function<List<Object>, Optional<String>> prompt =
            a -> a.contains("--remove") ? Optional.of("Remove " + a.getLast() + "?") : Optional.empty();
    private Function<RuntimeException, String> explain = e -> "invalid arguments";
    private long maxOutputBytes = 1000;

    private Plan plan(PlanArguments args, Node... statements) {
        CommandRegistry names = registry(infos.toArray(CommandInfo[]::new));
        CommandRegistry reg = new CommandRegistry() {
            public Collection<CommandInfo> commands() { return names.commands(); }
            public Optional<CommandInfo> find(String name) { return names.find(name.equals("alias") ? "co" : name); }
            @Override public boolean confirmsWhen(String name) { return confirmsWhen.contains(name); }
            @Override public String explain(String name, RuntimeException e) { return explain.apply(e); }
            @Override public List<Object> rewrite(String name, List<Object> a) { return rewrite.apply(a); }
            public ShellCommand instantiate(String name, List<Object> a) {
                bound.add(a);
                if (!binds.test(a)) throw new IllegalArgumentException("secret " + a);
                return confirmsWhen.contains(name) ? new Asking(() -> prompt.apply(a)) : (in, out, ctx) -> 0;
            }
        };
        Authorizer auth = new Authorizer() {
            public boolean mayRun(String user, String command) { return !command.equals("hidden"); }
            public boolean mayRun(String user, String command, List<Object> a) {
                checked.add(new ArrayList<>(a));
                return may.test(command, a);
            }
        };
        return new Planner(reg, auth, DefaultLimits.builder().maxOutputBytes(maxOutputBytes).build())
                .plan("u", script(statements), args);
    }

    private record Asking(Supplier<Optional<String>> prompt) implements ShellCommand, ConfirmWhen {
        public int run(Input in, Output out, Context ctx) { throw new AssertionError("planning never runs a command"); }
        public Optional<String> confirmPrompt() { return prompt.get(); }
    }

    /** Literals and quotes are themselves, {@code $big} is large, {@code $null} is null, any other variable is computed. */
    private static class Args implements PlanArguments {
        public Optional<List<Object>> known(Command c) {
            return computed(c).isEmpty() ? standIn(c, "") : Optional.empty();
        }
        public Optional<List<Object>> standIn(Command c, String text) {
            List<Object> l = new ArrayList<>();
            for (Word w : c.args()) {
                l.add(text(w.parts(), text));
            }
            return Optional.of(l);
        }
        private static Object text(List<WordPart> parts, String text) {
            StringBuilder b = new StringBuilder();
            for (WordPart p : parts) {
                switch (p) {
                    case Literal l -> b.append(l.text());
                    case DoubleQuoted d -> b.append(text(d.parts(), text));
                    case Spread s -> b.append(text(List.of(s.operand()), text));
                    case Variable v when v.name().equals("null") -> { return null; }
                    case Variable v when v.name().equals("big") -> b.append("é".repeat(300));
                    default -> b.append(text);
                }
            }
            return b.toString();
        }
        public List<Word> computed(Command c) {
            return c.args().stream().filter(w -> w.parts().stream().anyMatch(Args::computed)).toList();
        }
        private static boolean computed(WordPart p) {
            return switch (p) {
                case Variable v -> !Set.of("big", "null").contains(v.name());
                case DoubleQuoted d -> d.parts().stream().anyMatch(Args::computed);
                case Spread s -> computed(s.operand());
                default -> false;
            };
        }
        public boolean expired() { return false; }
    }

    /** Every expansion fails, and no word is computed. */
    static PlanArguments unexpandable() {
        return new Args() {
            @Override public Optional<List<Object>> known(Command c) { return Optional.empty(); }
            @Override public Optional<List<Object>> standIn(Command c, String text) {
                throw new AssertionError("nothing is computed, so there is nothing to stand in for");
            }
            @Override public List<Word> computed(Command c) { return List.of(); }
        };
    }

    private static Variable var(String name) { return new Variable(name, List.of(), pos()); }

    private static DoubleQuoted quoted(WordPart... parts) { return new DoubleQuoted(List.of(parts), pos()); }

    private static Plan ok(Command c, String prompt, Word... computed) {
        Set<Position> words = new HashSet<>();
        for (Word w : computed) words.add(w.position());
        return prompt == null ? new Plan.Ok(List.of(), Set.of(), words)
                : new Plan.Ok(List.of(new Item(Item.Kind.CONFIRM, c.name(), prompt)), Set.of(c.position()), words);
    }

    @Test
    void knownArgumentsDecideWhetherTheCommandAsks() {
        Command read = cmd("co", lit("--info"), lit("7"));
        Command remove = cmd("co", lit("--remove"), lit("7"));
        assertThat(plan(new Args(), read, remove)).isEqualTo(ok(remove, "Remove 7?"));
        assertThat(checked).isEqualTo(bound).containsExactly(List.of("--info", "7"), List.of("--remove", "7"));
    }

    @Test
    void theItemAndTheMessageUseTheCanonicalName() {
        Command c = cmd("alias", lit("--remove"), lit("7"));
        assertThat(((Plan.Ok) plan(new Args(), c)).confirmations())
                .containsExactly(new Item(Item.Kind.CONFIRM, "co", "Remove 7?"));
        binds = a -> false;
        assertThat(plan(new Args(), c)).isEqualTo(new Plan.Invalid("co: invalid arguments", c.position()));
    }

    @Test
    void theRewrittenListIsCheckedAndBound() {
        rewrite = a -> a.stream().map(x -> x.equals("--old") ? "--remove" : x).toList();
        Command c = cmd("co", lit("--old"), lit("7"));
        assertThat(plan(new Args(), c)).isEqualTo(ok(c, "Remove 7?"));
        assertThat(checked).isEqualTo(bound).containsExactly(List.of("--remove", "7"));
    }

    @Test
    void aRefusedOrThrowingArgumentCheckBindsNothingButAsksAllTheSame() {
        binds = a -> { throw new AssertionError("nothing may be bound"); };
        prompt = a -> { throw new AssertionError("confirmPrompt() may not be asked"); };
        for (boolean throwing : new boolean[] {false, true}) {
            may = (n, a) -> {
                if (throwing) throw new IllegalStateException("secret");
                return false;
            };
            Command refused = cmd("alias", lit("--remove"), lit("7"));
            Command other = cmd("ok", lit("7"));
            Command after = cmd("wipe");
            assertThat(plan(new Args(), refused, other, after)).isEqualTo(new Plan.Ok(
                    List.of(new Item(Item.Kind.CONFIRM, "co", REFUSED), new Item(Item.Kind.CONFIRM, "wipe", "Wipe everything?")),
                    Set.of(refused.position(), after.position()), Set.of()));
            assertThat(bound).isEmpty();
        }
    }

    /** The confirmed request is planned afresh, so a command the authorizer allows only then must have been shown (D28). */
    @Test
    void aCommandRefusedAtFirstAndAllowedOnTheConfirmedRequestIsShownBothTimes() {
        Command company = cmd("co", lit("--remove"), lit("5"));
        Command wipe = cmd("wipe");
        for (boolean allowed : new boolean[] {false, true}) {
            may = (n, a) -> allowed || !n.equals("co");
            Plan.Ok ok = (Plan.Ok) plan(new Args(), company, wipe);
            assertThat(ok.confirmations()).extracting(Item::prompt)
                    .containsExactly(allowed ? "Remove 5?" : REFUSED, "Wipe everything?");
            assertThat(ok.asked()).containsExactlyInAnyOrder(company.position(), wipe.position());
        }
    }

    @Test
    void aRefusedCommandKeepsItsTextPastTheOutputLimitAndCountsTowardIt() {
        maxOutputBytes = REFUSED.length();
        may = (n, a) -> !a.contains("no");
        Plan.Ok ok = (Plan.Ok) plan(new Args(), cmd("co", lit("no")), cmd("co", lit("--remove"), lit("7")), cmd("co", lit("no")));
        assertThat(ok.confirmations()).extracting(Item::prompt).containsExactly(REFUSED, GENERIC, REFUSED);
    }

    @Test
    void anAuthorizerThatEditsItsListChangesNothingAndNullIsAValue() {
        may = (n, a) -> { a.clear(); return true; };
        Command c = cmd("co", lit("--remove"), word(var("null")));
        assertThat(plan(new Args(), c)).isEqualTo(ok(c, "Remove null?"));
        assertThat(bound).containsExactly(Arrays.asList("--remove", null));
    }

    @Test
    void aBindErrorOfAnyCommandIsInvalidWithOnlyTheExplainedText() {
        binds = a -> !a.contains("--bogus");
        explain = e -> e instanceof IllegalArgumentException ? "unknown option" : "?";
        Command bad = cmd("ok", lit("--bogus"));
        assertThat(plan(new Args(), cmd("ok"), bad)).isEqualTo(new Plan.Invalid("ok: unknown option", bad.position()));
    }

    @Test
    void aFailedRewriteIsInvalidAndNothingIsCheckedOrBound() {
        List<UnaryOperator<List<Object>>> failing = List.of(a -> null, a -> { throw new IllegalStateException("secret"); });
        for (UnaryOperator<List<Object>> r : failing) {
            rewrite = r;
            Command c = cmd("ok");
            assertThat(plan(new Args(), c)).isEqualTo(new Plan.Invalid("ok: invalid arguments", c.position()));
        }
        assertThat(checked).isEmpty();
        assertThat(bound).isEmpty();
    }

    @Test
    void explainThatThrowsOrGivesNullMeansInvalidArguments() {
        binds = a -> false;
        List<Function<RuntimeException, String>> broken = List.of(e -> null, e -> { throw e; });
        for (Function<RuntimeException, String> x : broken) {
            explain = x;
            Command c = cmd("ok");
            assertThat(plan(new Args(), c)).isEqualTo(new Plan.Invalid("ok: invalid arguments", c.position()));
        }
    }

    @Test
    void aBindErrorComesAfterTheDenialAndThePipelineChecks() {
        binds = a -> false;
        assertThat(plan(new Args(), cmd("ok", lit("--bogus")), cmd("hidden"))).isEqualTo(new Plan.Denied(List.of("hidden")));
        assertThat(((Plan.Invalid) plan(new Args(), cmd("ok", lit("--bogus")), pipe(cmd("ok"), cmd("recs")))).message())
                .contains("needs records");
        assertThat(checked).isEmpty();
        assertThat(bound).isEmpty();
    }

    @Test
    void aComputedArgumentShowsAsAPlaceholderAndIsNeverAuthorized() {
        Word x = word(new Literal("--id=", pos()), var("x"));
        Command c = cmd("co", lit("--remove"), x);
        assertThat(plan(new Args(), c)).isEqualTo(ok(c, "Remove --id=<computed>?", x));
        assertThat(checked).isEmpty();
    }

    @Test
    void aCommandThatDoesNotConfirmIsLeftToTheRunWhenAnArgumentIsComputed() {
        binds = a -> false;
        assertThat(plan(new Args(), cmd("ok", word(var("x"))))).isEqualTo(new Plan.Ok(List.of()));
        assertThat(plan(unexpandable(), cmd("ok", word(var("x"))))).isEqualTo(new Plan.Ok(List.of()));
        assertThat(bound).isEmpty();
    }

    @Test
    void anIntegerOptionIsRetriedWithZero() {
        binds = a -> !a.contains("<computed>");
        Word x = word(var("x"));
        Command read = cmd("co", lit("--info"), x);
        assertThat(plan(new Args(), read)).isEqualTo(ok(read, null, x));
        Command remove = cmd("co", lit("--remove"), x);
        assertThat(plan(new Args(), remove)).isEqualTo(ok(remove, GENERIC, x));
    }

    /** It stands in as one value, but may give none or several, which moves the words after it to other parameters. */
    @Test
    void aComputedSpreadNeverShowsTheCommandsOwnText() {
        Word l = word(new Spread(var("l"), pos()));
        Command read = cmd("co", lit("--info"), l, lit("7"));
        assertThat(plan(new Args(), read)).isEqualTo(ok(read, null, l));
        Command remove = cmd("co", lit("--remove"), l, lit("7"));
        assertThat(plan(new Args(), remove)).isEqualTo(ok(remove, GENERIC, l));
        infos.add(info("co", NONE, TEXT, "Really?"));
        assertThat(plan(new Args(), remove)).as("with @Confirm too").isEqualTo(ok(remove, "Really?", l));
    }

    @Test
    void aKnownSpreadKeepsTheOwnText() {
        Word known = word(new Spread(var("big"), pos()));
        Command c = cmd("co", lit("--remove"), known, lit("7"));
        assertThat(plan(new Args(), c)).isEqualTo(ok(c, "Remove 7?"));
        Word x = word(var("x"));
        Command mixed = cmd("co", lit("--remove"), known, x);
        assertThat(plan(new Args(), mixed)).isEqualTo(ok(mixed, "Remove <computed>?", x));
    }

    /** A computed value may be a flag's value or one more value of the option before it: only then the question moves. */
    @Test
    void aQuestionThatChangesWithTheStandInIsGeneric() {
        Word x = word(var("x"));
        Command c = cmd("co", lit("--remove"), x);
        for (String moved : List.of("0", "true")) {
            prompt = a -> Optional.of(a.contains(moved) ? "Remove all?" : "Remove " + a.getLast() + "?");
            assertThat(plan(new Args(), c)).as(moved).isEqualTo(ok(c, GENERIC, x));
            prompt = a -> a.contains(moved) ? Optional.of("Remove " + moved + "?") : Optional.empty();
            assertThat(plan(new Args(), c)).as("asks only with " + moved).isEqualTo(ok(c, GENERIC, x));
            prompt = a -> a.contains(moved) ? Optional.empty() : Optional.of("Remove " + a.getLast() + "?");
            assertThat(plan(new Args(), c)).as("asks not with " + moved).isEqualTo(ok(c, GENERIC, x));
        }
    }

    @Test
    void aQuestionThatOnlyRepeatsTheValueStaysTheCommandsOwn() {
        Word x = word(new Literal("--id=", pos()), var("x"));
        prompt = a -> Optional.of("Remove 0 of 10, true or not: " + a.getLast() + " " + a.getLast() + "?");
        Command c = cmd("co", lit("--remove"), x);
        assertThat(plan(new Args(), c)).isEqualTo(ok(c, "Remove 0 of 10, true or not: --id=<computed> --id=<computed>?", x));
        binds = a -> !a.contains("--id=0") && !a.contains("--id=true"); // says nothing about the question
        assertThat(plan(new Args(), c)).isEqualTo(ok(c, "Remove 0 of 10, true or not: --id=<computed> --id=<computed>?", x));
    }

    @Test
    void aRewriteThatRefusesThePlaceholderIsRetriedToo() {
        rewrite = a -> { if (a.contains("<computed>")) throw new IllegalStateException(); return a; };
        Word x = word(var("x"));
        Command read = cmd("co", lit("--info"), x);
        assertThat(plan(new Args(), read)).isEqualTo(ok(read, null, x));
    }

    @Test
    void thePlaceholderListIsRewrittenToo() {
        rewrite = a -> a.stream().map(x -> x.equals("--old") ? "--remove" : x).toList();
        Word x = word(var("x"));
        Command c = cmd("co", lit("--old"), x);
        assertThat(plan(new Args(), c)).isEqualTo(ok(c, "Remove <computed>?", x));
    }

    @Test
    void anErrorFromHostCodeOnAPlaceholderMeansItDoesNotBind() {
        binds = a -> { if (a.contains("<computed>")) throw new AssertionError("secret"); return true; };
        Word x = word(var("x"));
        Command read = cmd("co", lit("--info"), x);
        assertThat(plan(new Args(), read)).isEqualTo(ok(read, null, x));
        binds = a -> { throw new AssertionError("secret"); };
        assertThat(plan(new Args(), read)).isEqualTo(ok(read, GENERIC, x));
    }

    @Test
    void aBlankPromptIsGeneric() {
        for (String blank : List.of("", " \t\n")) {
            prompt = a -> Optional.of(blank);
            Command c = cmd("co", lit("7"));
            assertThat(plan(new Args(), c)).isEqualTo(ok(c, GENERIC));
        }
    }

    @Test
    void anEnumBindsNeitherPlaceholderSoTheItemIsGeneric() {
        binds = a -> !a.contains("<computed>") && !a.contains("0");
        Word x = word(var("x"));
        Command c = cmd("co", lit("--mode"), x);
        assertThat(plan(new Args(), c)).isEqualTo(ok(c, GENERIC, x));
    }

    @Test
    void aPromptThatThrowsOrIsNullIsGeneric() {
        List<Function<List<Object>, Optional<String>>> broken = List.of(
                a -> null, a -> { throw new IllegalStateException("secret"); }, a -> { throw new AssertionError("secret"); });
        for (Function<List<Object>, Optional<String>> b : broken) {
            prompt = b;
            Command c = cmd("co", lit("7"));
            assertThat(plan(new Args(), c)).isEqualTo(ok(c, GENERIC));
            Word x = word(var("x"));
            Command d = cmd("co", x);
            assertThat(plan(new Args(), d)).isEqualTo(ok(d, GENERIC, x));
            binds = a -> !a.contains("<computed>");
            assertThat(plan(new Args(), d)).isEqualTo(ok(d, GENERIC, x));
            binds = a -> true;
        }
    }

    @Test
    void whenNothingExpandsTheItemIsGenericAndEveryWordNotAllLiteralIsListed() {
        Word plain = word(new Literal("-a", pos()), new SingleQuoted("b", pos()), quoted(new Literal("c", pos())));
        Word list = word(new ListLiteral(List.of(lit("a")), pos()));
        Word bare = word(var("req"));
        Word inQuotes = word(quoted(new Literal("--id=", pos()), var("req")));
        Word braced = word(new BracedVariable("req", pos()));
        Word inList = word(new ListLiteral(List.of(lit("a"), word(var("req"))), pos()));
        Word inRecord = word(new RecordLiteral(List.of(new Entry(lit("k"), word(var("req")), pos())), pos()));
        Command c = cmd("co", plain, list, bare, inQuotes, braced, inList, inRecord);
        assertThat(plan(unexpandable(), c)).isEqualTo(ok(c, GENERIC, bare, inQuotes, braced, inList, inRecord));
        assertThat(bound).isEmpty();
    }

    @Test
    void anEmptyStandInIsGenericAndListsTheKnownVariablesToo() {
        for (String failing : List.of("<computed>", "0")) {
            binds = a -> !a.contains("<computed>");
            PlanArguments args = new Args() {
                @Override public Optional<List<Object>> standIn(Command c, String text) {
                    return text.equals(failing) ? Optional.empty() : super.standIn(c, text);
                }
            };
            Word big = word(var("big"));
            Word x = word(var("x"));
            Command c = cmd("co", lit("--info"), big, x);
            assertThat(plan(args, c)).isEqualTo(ok(c, GENERIC, big, x));
        }
    }

    @Test
    void aClassWithBothShowsItsOwnTextOrElseTheAnnotationsAndGivesOneItem() {
        confirmsWhen.add("both");
        Command own = cmd("both", lit("--remove"), lit("7"));
        assertThat(plan(new Args(), own)).isEqualTo(ok(own, "Remove 7?"));
        Command none = cmd("both", lit("--info"));
        assertThat(plan(new Args(), none)).isEqualTo(ok(none, "Really?"));
        assertThat(plan(unexpandable(), none)).isEqualTo(ok(none, "Really?"));
        binds = a -> !a.contains("<computed>");
        Word x = word(var("x"));
        Command zero = cmd("both", lit("--remove"), x);
        assertThat(plan(new Args(), zero)).isEqualTo(ok(zero, "Really?", x));
        may = (n, a) -> false;
        assertThat(plan(new Args(), own)).isEqualTo(ok(own, "Really?"));
    }

    @Test
    void promptsPastTheOutputLimitInTotalAreGeneric() {
        // $big is 300 characters and 600 bytes, so the second prompt passes 1000 bytes but not 1000 characters
        Command[] many = new Command[4];
        for (int i = 0; i < 3; i++) many[i] = cmd("co", lit("--remove"), word(var("big")));
        many[3] = cmd("co", lit("--remove"), lit("7"));
        Plan.Ok ok = (Plan.Ok) plan(new Args(), many);
        assertThat(ok.confirmations()).extracting(Item::prompt)
                .containsExactly("Remove " + "é".repeat(300) + "?", GENERIC, GENERIC, GENERIC);
        assertThat(ok.asked()).hasSize(4);
    }

    @Test
    void planningStopsAtTheCommandWhereItExpired() {
        int[] calls = {0};
        PlanArguments args = new Args() {
            @Override public boolean expired() { return ++calls[0] > 1; }
        };
        Command second = cmd("ok", word(var("x")));
        assertThat(plan(args, cmd("ok"), second, cmd("ok")))
                .isEqualTo(new Plan.Invalid("planning exceeds the time limit", second.position()));
        assertThat(bound).hasSize(1);
    }
}
