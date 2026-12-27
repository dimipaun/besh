package io.github.dimipaun.besh.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.spi.ParsePolicy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ScopeType;
import picocli.CommandLine.Spec;

class ParsePolicyTest {
    enum Type { INFO, WARN }

    abstract static class Base implements ShellCommand {
        String own; // set by OwnParameter

        @Override
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }

    @Command(name = "probe", subcommands = Sub.class)
    public static class Probe extends Base {
        @Option(names = "-t") Type type;
        @Option(names = "--name") String name;
        @Option(names = "--dry-run") boolean dryRun;
        @Option(names = "--remove-all") boolean removeAll;
        @Option(names = "--count") int count;
        @Parameters(arity = "0..*") List<String> rest;
    }

    @Command(name = "sub")
    public static class Sub {
        @Option(names = "--wipe-all") boolean wipeAll;
        @Option(names = "--size") int size;
        @Parameters(arity = "0..*") List<String> rest;
    }

    /** The policy a host with old habits would write. */
    private static final ParsePolicy LENIENT = new ParsePolicy() {
        @Override
        public void configure(CommandLine cl) {
            cl.setCaseInsensitiveEnumValuesAllowed(true).setOverwrittenOptionsAllowed(true);
        }

        @Override
        public List<Object> rewrite(CommandSpec spec, List<Object> args) {
            List<Object> out = new ArrayList<>(args);
            out.replaceAll(a -> a instanceof String s && !s.startsWith("--")
                    && spec.optionsMap().containsKey("-" + s) ? "-" + s : a);
            return out;
        }

        @Override
        public String describe(ParameterException error) {
            return "bad: " + error.getMessage();
        }
    };

    private static ParsePolicy configure(Consumer<CommandLine> c) {
        return new ParsePolicy() {
            @Override
            public void configure(CommandLine cl) {
                c.accept(cl);
            }
        };
    }

    private InputStream stdin;
    private final AtomicInteger reads = new AtomicInteger();

    @BeforeEach
    void watchStdin() {
        stdin = System.in;
        System.setIn(new InputStream() {
            @Override
            public int read() throws IOException {
                reads.incrementAndGet();
                throw new IOException("stdin was read");
            }
        });
    }

    @AfterEach
    void stdinWasNeverRead() {
        System.setIn(stdin);
        assertThat(reads).hasValue(0);
    }

    private static DefaultCommandRegistry host(ParsePolicy policy, Class<? extends ShellCommand> type) {
        return new DefaultCommandRegistry(policy).register(type);
    }

    private static Probe probe(ParsePolicy policy, Object... args) {
        return (Probe) host(policy, Probe.class).instantiate("probe", List.of(args));
    }

    private static void refused(DefaultCommandRegistry r, String name, Object... args) {
        assertThatThrownBy(() -> r.instantiate(name, List.of(args))).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- configure

    @Test
    void aHostCommandBindsWithThePolicyAndABuiltinDoesNot() {
        assertThat(probe(LENIENT, "-t", "info").type).isEqualTo(Type.INFO);
        assertThat(probe(LENIENT, "--name", "a", "--name", "b").name).isEqualTo("b");
        var host = host(LENIENT, Probe.class);
        List<Object> rewritten = host.rewrite("probe", List.of("-dry-run"));
        assertThat(rewritten).containsExactly("--dry-run");
        assertThat(((Probe) host.instantiate("probe", rewritten)).dryRun).isTrue();

        for (String name : List.of("probe", "renamed")) {
            var builtin = new DefaultCommandRegistry(LENIENT).registerBuiltins(List.of(Probe.class),
                    name.equals("probe") ? List.of() : List.of(Map.entry("probe", name)));
            refused(builtin, name, "-t", "info");
            refused(builtin, name, "--name", "a", "--name", "b");
            List<Object> args = List.of("-dry-run");
            assertThat(builtin.rewrite(name, args)).isSameAs(args);
            refused(builtin, name, "-dry-run");
        }
    }

    @Test
    void withoutAPolicyTheParserIsStrict() {
        var r = host(null, Probe.class);
        refused(r, "probe", "-t", "info");
        refused(r, "probe", "--name", "a", "--name", "b");
        List<Object> args = List.of("-dry-run");
        assertThat(r.rewrite("probe", args)).isSameAs(args);
    }

    @Test
    void configureThatThrowsFailsBuildAndLaterGivesTheFixedText() {
        assertThatThrownBy(() -> Shell.builder().command(Probe.class).parsePolicy(configure(cl -> {
            throw new IllegalStateException("host bug");
        })).build()).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("probe")
                .hasRootCauseMessage("host bug");

        boolean[] broken = {false};
        var r = host(new ParsePolicy() {
            @Override
            public void configure(CommandLine cl) {
                if (broken[0]) {
                    throw new ParameterException(cl, "from configure");
                }
            }

            @Override
            public String describe(ParameterException error) {
                return error.getMessage();
            }
        }, Probe.class);
        broken[0] = true;
        assertThat(explained(r, "probe")).isEqualTo("invalid arguments");
    }

    @Test
    void commandInfoListsTheConfiguredOptionsAndValues() {
        CommandInfo info = host(configure(cl -> cl.getCommandSpec().addOption(CommandLine.Model.OptionSpec
                .builder("--color").type(String.class).completionCandidates(List.of("red", "blue")).build())),
                Probe.class).find("probe").orElseThrow();
        assertThat(info.options()).filteredOn(o -> o.names().contains("--color")).singleElement()
                .satisfies(o -> assertThat(o.values()).containsExactly("red", "blue"));
        assertThat(info.options()).filteredOn(o -> o.names().contains("-t")).singleElement()
                .satisfies(o -> assertThat(o.values()).containsExactly("INFO", "WARN"));
    }

    // ---- pins

    @Test
    void atFilesStayOff(@TempDir Path dir) throws Exception {
        String arg = "@" + Files.writeString(dir.resolve("args"), "--remove-all");
        Probe p = probe(configure(cl -> cl.setExpandAtFiles(true)), arg);
        assertThat(p.removeAll).isFalse();
        assertThat(p.rest).containsExactly(arg);
        assertThat(probe(configure(cl -> cl.getSubcommands().get("sub").setExpandAtFiles(true)), "sub", arg)
                .removeAll).isFalse();
    }

    @Test
    void looseNamesStayOff() {
        ParsePolicy loose = configure(cl -> cl.setAbbreviatedOptionsAllowed(true).setOptionsCaseInsensitive(true)
                .setAbbreviatedSubcommandsAllowed(true).setSubcommandsCaseInsensitive(true));
        var r = host(loose, Probe.class);
        refused(r, "probe", "--remove-a");
        refused(r, "probe", "--REMOVE-ALL");
        refused(r, "probe", "sub", "--wipe-a");
        refused(r, "probe", "sub", "--WIPE-ALL");
        assertThat(probe(loose, "su").rest).containsExactly("su"); // a value, not the subcommand
        assertThat(probe(loose, "SUB").rest).containsExactly("SUB");
        assertThat(probe(loose, "--remove-all").removeAll).isTrue(); // the exact name survives the switch back
        r.instantiate("probe", List.of("sub", "--wipe-all"));
    }

    @Test
    void quotesStayPartOfTheArgument() {
        ParsePolicy trim = configure(cl -> cl.setTrimQuotes(true));
        Probe p = probe(trim, "\"--remove-all\"");
        assertThat(p.removeAll).isFalse();
        assertThat(p.rest).containsExactly("\"--remove-all\"");
        assertThat(spec(trim).subcommands().get("sub").isTrimQuotes()).isFalse();
    }

    @Test
    void doubleDashStaysTheEndOfOptions() {
        ParsePolicy other = configure(cl -> cl.setEndOfOptionsDelimiter("%%").setUnmatchedArgumentsAllowed(true));
        Probe p = probe(other, "--", "--remove-all");
        assertThat(p.removeAll).isFalse();
        assertThat(p.rest).containsExactly("--remove-all");
        assertThat(spec(other).subcommands().get("sub").getEndOfOptionsDelimiter()).isEqualTo("--");
    }

    @Test
    void collectedErrorsStillFailTheBind() {
        var r = host(configure(cl -> {
            cl.getCommandSpec().parser().collectErrors(true);
            cl.getSubcommands().get("sub").getCommandSpec().parser().collectErrors(true);
        }), Probe.class);
        refused(r, "probe", "--count", "many");
        refused(r, "probe", "sub", "--size", "many");
    }

    @Test
    void aPreprocessorSetInConfigureCannotChangeWhatTheAuthorizerSaw() {
        CommandLine.IParameterPreprocessor swap = (args, spec, arg, info) -> {
            args.replaceAll(a -> a.equals("harmless") ? "--remove-all" : a);
            return false;
        };
        Probe p = probe(configure(cl -> cl.getCommandSpec().preprocessor(swap)), "harmless");
        assertThat(p.removeAll).isFalse();
        assertThat(p.rest).containsExactly("harmless");
        CommandSpec s = spec(configure(cl -> cl.getSubcommands().get("sub").getCommandSpec().preprocessor(swap)));
        assertThat(s.subcommands().get("sub").getCommandSpec().preprocessor()).isNotSameAs(swap);
    }

    /** The spec a rewrite gets, which comes from the same place as every other parser. */
    private static CommandSpec spec(ParsePolicy policy) {
        CommandSpec[] seen = new CommandSpec[1];
        host(new ParsePolicy() {
            @Override
            public void configure(CommandLine cl) {
                policy.configure(cl);
            }

            @Override
            public List<Object> rewrite(CommandSpec spec, List<Object> args) {
                seen[0] = spec;
                return args;
            }
        }, Probe.class).rewrite("probe", List.of());
        return seen[0];
    }

    // ---- interactive options

    static class Login {
        @Option(names = "--mixed", interactive = true) String mixed;
    }

    @Command(name = "login")
    public static class Prompting extends Base {
        @Option(names = {"-p", "--password"}, interactive = true) String password;
        @Option(names = "--chars", interactive = true) char[] chars;
        @Option(names = "--maybe", interactive = true, arity = "0..1") String maybe;
        @Option(names = "--many", interactive = true) List<String> many;
        @Mixin Login login;
    }

    @Test
    void interactiveOptionsNeedAValue() {
        for (ParsePolicy policy : Arrays.asList(null, LENIENT)) {
            var r = host(policy, Prompting.class);
            for (String option : List.of("-p", "--password", "--chars", "--maybe", "--many", "--mixed")) {
                refused(r, "login", option);
            }
            var c = (Prompting) r.instantiate("login", List.of("-p", "a", "--chars", "bcd", "--maybe=e", "--many",
                    "f", "--mixed", "g"));
            assertThat(c.password).isEqualTo("a");
            assertThat(c.chars).containsExactly('b', 'c', 'd');
            assertThat(c.maybe).isEqualTo("e");
            assertThat(c.many).containsExactly("f");
            assertThat(c.login.mixed).isEqualTo("g");
        }
        var builtin = new DefaultCommandRegistry().registerBuiltins(List.of(Prompting.class), List.of());
        refused(builtin, "login", "--password");
    }

    @Command(name = "ask")
    public static class Positional extends Base {
        @Parameters(index = "0", interactive = true) String first;
        @Parameters(index = "1", interactive = true, arity = "0..1") char[] second;
        @Parameters(index = "2..*") List<String> rest;
    }

    @Command(name = "ask2")
    public static class Unindexed extends Base {
        @Option(names = "--host") String host;
        @Parameters(interactive = true) String only;
    }

    @Command(name = "ask3", subcommands = Middle.class)
    public static class InheritedPositional extends Base {
        @Parameters(interactive = true, scope = ScopeType.INHERIT) String secret;
    }

    @Test
    void interactivePositionalsNeedAValueUnlessOptional() {
        var r = host(null, Positional.class).register(Unindexed.class);
        refused(r, "ask");
        assertThat(((Positional) r.instantiate("ask", List.of("a"))).second).isNull();
        var c = (Positional) r.instantiate("ask", List.of("a", "bc", "d", "e"));
        assertThat(c.first).isEqualTo("a");
        assertThat(c.second).containsExactly('b', 'c');
        assertThat(c.rest).containsExactly("d", "e");

        refused(r, "ask2", "--host", "h");
        assertThat(((Unindexed) r.instantiate("ask2", List.of("a"))).only).isEqualTo("a");

        r.register(InheritedPositional.class);
        refused(r, "ask3");
        assertThat(((InheritedPositional) r.instantiate("ask3", List.of("mid", "a"))).secret).isEqualTo("a");
    }

    static class Names {
        @Parameters String user;
    }

    // Each pair differs only in "interactive", so both must give every field the same value.

    @Command(name = "x")
    public static class UserFirstAsks extends Base {
        @Parameters String user;
        @Parameters(interactive = true) String password;
    }

    @Command(name = "x")
    public static class UserFirstPlain extends Base {
        @Parameters String user;
        @Parameters String password;
    }

    @Command(name = "x")
    public static class PasswordFirstAsks extends Base {
        @Parameters(interactive = true) String password;
        @Parameters String user;
    }

    @Command(name = "x")
    public static class PasswordFirstPlain extends Base {
        @Parameters String password;
        @Parameters String user;
    }

    @Command(name = "x")
    public static class SeveralAsks extends Base {
        @Parameters(interactive = true) String password;
        @Parameters String user;
        @Parameters(interactive = true) char[] pin;
        @Parameters List<String> rest;
    }

    @Command(name = "x")
    public static class SeveralPlain extends Base {
        @Parameters String password;
        @Parameters String user;
        @Parameters char[] pin;
        @Parameters List<String> rest;
    }

    @Command(name = "x")
    public static class GroupFirstAsks extends Base {
        @ArgGroup Names names;
        @Parameters(index = "0", interactive = true) String password;
    }

    @Command(name = "x")
    public static class GroupFirstPlain extends Base {
        @ArgGroup Names names;
        @Parameters(index = "0") String password;
    }

    @Command(name = "x")
    public static class GroupLastAsks extends Base {
        @Parameters(index = "1", interactive = true) String password;
        @Parameters(index = "0") String host;
        @ArgGroup Names names;
    }

    @Command(name = "x")
    public static class GroupLastPlain extends Base {
        @Parameters(index = "1") String password;
        @Parameters(index = "0") String host;
        @ArgGroup Names names;
    }

    @Command(name = "x")
    public static class GroupUnclear extends Base {
        @Parameters(interactive = true) String password;
        @ArgGroup Names names;
    }

    @Command(name = "x", subcommands = OwnParameter.class)
    public static class InheritedAsks extends Base {
        @Parameters(interactive = true, scope = ScopeType.INHERIT) String secret;
    }

    @Command(name = "x", subcommands = OwnParameter.class)
    public static class InheritedPlain extends Base {
        @Parameters(scope = ScopeType.INHERIT) String secret;
    }

    @Command(name = "sub")
    public static class OwnParameter {
        @Spec CommandSpec spec;

        @Parameters
        void own(String value) {
            ((Base) spec.parent().userObject()).own = value;
        }
    }

    @Test
    void anInteractiveParameterWithoutAnIndexTakesItsDeclaredPlace() throws Exception {
        var user = (UserFirstAsks) host(null, UserFirstAsks.class).instantiate("x", List.of("ann", "pw"));
        assertThat(List.of(user.user, user.password)).containsExactly("ann", "pw");
        var password = (PasswordFirstAsks) host(null, PasswordFirstAsks.class).instantiate("x", List.of("pw", "ann"));
        assertThat(List.of(password.user, password.password)).containsExactly("ann", "pw");

        assertThat(sameAsTwin(UserFirstAsks.class, UserFirstPlain.class)).isPositive();
        assertThat(sameAsTwin(PasswordFirstAsks.class, PasswordFirstPlain.class)).isPositive();
        assertThat(sameAsTwin(SeveralAsks.class, SeveralPlain.class)).isPositive();
        assertThat(sameAsTwin(GroupFirstAsks.class, GroupFirstPlain.class)).isPositive();
        assertThat(sameAsTwin(GroupLastAsks.class, GroupLastPlain.class)).isPositive();
        assertThat(sameAsTwin(InheritedAsks.class, InheritedPlain.class)).isPositive();
    }

    @Test
    void anUnclearPlaceNextToAGroupedParameterFailsBuild() {
        assertThatThrownBy(() -> Shell.builder().command(GroupUnclear.class).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("@ArgGroup")
                .hasMessageContaining("give parameter <password> an index");
    }

    // Mixins: picocli hands their parameters over sorted, interactive ones first.

    static class UserPasswordAsks {
        @Parameters String user;
        @Parameters(interactive = true) String password;
    }

    static class UserPasswordPlain {
        @Parameters String user;
        @Parameters String password;
    }

    static class PinHostAsks {
        @Parameters(interactive = true) String pin;
        @Parameters String host;
    }

    static class PinHostPlain {
        @Parameters String pin;
        @Parameters String host;
    }

    static class NestedAsks {
        @Parameters String first;
        @Mixin UserPasswordAsks inner;
        @Parameters(interactive = true) String last;
    }

    static class NestedPlain {
        @Parameters String first;
        @Mixin UserPasswordPlain inner;
        @Parameters String last;
    }

    static class IndexedAsks {
        @Parameters(index = "1", interactive = true) String password;
        @Parameters(index = "0") String user;
    }

    static class IndexedPlain {
        @Parameters(index = "1") String password;
        @Parameters(index = "0") String user;
    }

    @Command(name = "x")
    public static class MixinUserFirstAsks extends Base {
        @Mixin UserPasswordAsks mixin;
    }

    @Command(name = "x")
    public static class MixinUserFirstPlain extends Base {
        @Mixin UserPasswordPlain mixin;
    }

    @Command(name = "x")
    public static class MixinPasswordFirstAsks extends Base {
        @Mixin PinHostAsks mixin;
    }

    @Command(name = "x")
    public static class MixinPasswordFirstPlain extends Base {
        @Mixin PinHostPlain mixin;
    }

    @Command(name = "x")
    public static class TwoMixinsAsks extends Base {
        @Mixin UserPasswordAsks one;
        @Mixin PinHostAsks two;
    }

    @Command(name = "x")
    public static class TwoMixinsPlain extends Base {
        @Mixin UserPasswordPlain one;
        @Mixin PinHostPlain two;
    }

    @Command(name = "x")
    public static class NestedMixinAsks extends Base {
        @Mixin NestedAsks mixin;
    }

    @Command(name = "x")
    public static class NestedMixinPlain extends Base {
        @Mixin NestedPlain mixin;
    }

    @Command(name = "x")
    public static class MixinBetweenAsks extends Base {
        @Parameters(interactive = true) String before;
        @Mixin UserPasswordAsks mixin;
        @Parameters String after;
    }

    @Command(name = "x")
    public static class MixinBetweenPlain extends Base {
        @Parameters String before;
        @Mixin UserPasswordPlain mixin;
        @Parameters String after;
    }

    @Command(name = "x")
    public static class IndexedMixinAsks extends Base {
        @Mixin IndexedAsks mixin;
        @Parameters(index = "2") String host;
    }

    @Command(name = "x")
    public static class IndexedMixinPlain extends Base {
        @Mixin IndexedPlain mixin;
        @Parameters(index = "2") String host;
    }

    @Command(name = "x")
    public static class HalfIndexedMixin extends Base {
        @Mixin IndexedAsks mixin;
        @Parameters String host;
    }

    static class GroupedUser {
        @Parameters(index = "0", paramLabel = "same") String user;
    }

    /** Picocli's own remove takes the grouped one, which it calls equal, in place of the other. */
    @Command(name = "x")
    public static class Alike extends Base {
        @ArgGroup(multiplicity = "1") GroupedUser group;
        @Parameters(index = "0", paramLabel = "same") String host;
        @Parameters(index = "1", interactive = true) String password;
    }

    @Test
    void anInteractiveParameterOfAMixinTakesItsDeclaredPlace() throws Exception {
        var c = (MixinUserFirstAsks) host(null, MixinUserFirstAsks.class).instantiate("x", List.of("ann", "pw"));
        assertThat(List.of(c.mixin.user, c.mixin.password)).containsExactly("ann", "pw");

        assertThat(sameAsTwin(MixinUserFirstAsks.class, MixinUserFirstPlain.class)).isPositive();
        assertThat(sameAsTwin(MixinPasswordFirstAsks.class, MixinPasswordFirstPlain.class)).isPositive();
        assertThat(sameAsTwin(TwoMixinsAsks.class, TwoMixinsPlain.class)).isPositive();
        assertThat(sameAsTwin(NestedMixinAsks.class, NestedMixinPlain.class)).isPositive();
        assertThat(sameAsTwin(MixinBetweenAsks.class, MixinBetweenPlain.class)).isPositive();
        assertThat(sameAsTwin(IndexedMixinAsks.class, IndexedMixinPlain.class)).isPositive();
    }

    @Test
    void aMixinWithOnlySomeIndexesFailsBuild() {
        assertThatThrownBy(() -> Shell.builder().command(HalfIndexedMixin.class).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("command 'x'")
                .hasMessageContaining("give parameter <host> an index");
    }

    @Command(name = "x")
    public static class RangeAsks extends Base {
        @Parameters(index = "0..1") List<String> range;
        @Parameters(index = "2", interactive = true) String password;
        @Parameters(index = "0") String user;
    }

    @Command(name = "x")
    public static class RangePlain extends Base {
        @Parameters(index = "0..1") List<String> range;
        @Parameters(index = "2") String password;
        @Parameters(index = "0") String user;
    }

    @Command(name = "x")
    public static class RangeUnclear extends Base {
        @Parameters(index = "0..1") List<String> range;
        @Parameters(index = "2", interactive = true) String password;
        @Parameters(index = "0") String user;
        @Parameters String host;
    }

    @Command(name = "x")
    public static class RangeNothingAsked extends Base {
        @Parameters(index = "0..1") List<String> range;
        @Parameters(index = "2") String password;
        @Parameters(index = "0") String user;
        @Parameters String host;
    }

    @Test
    void anIndexRangeNextToAParameterWithoutAnIndexFailsBuild() throws Exception {
        assertThatThrownBy(() -> Shell.builder().command(RangeUnclear.class).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("index range")
                .hasMessageContaining("give parameter <host> an index");
        host(null, RangeNothingAsked.class); // nothing interactive: left alone
        assertThat(sameAsTwin(RangeAsks.class, RangePlain.class)).isPositive(); // all have an index
    }

    @Test
    void oneMixinAddedTwiceFailsBuildOnlyWithAnInteractiveParameter() {
        host(addedTwice(UserPasswordPlain.class), Probe.class);
        assertThatThrownBy(() -> host(addedTwice(UserPasswordAsks.class), Probe.class))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("probe")
                .hasMessageContaining("the same mixin twice");
    }

    private static ParsePolicy addedTwice(Class<?> mixin) {
        return configure(cl -> {
            CommandSpec spec = CommandSpec.forAnnotatedObject(mixin);
            cl.getCommandSpec().addMixin("one", spec).addMixin("two", spec);
        });
    }

    @Test
    void twoParametersPicocliCannotTellApartFailBuild() {
        assertThatThrownBy(() -> Shell.builder().command(Alike.class).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("command 'x'")
                .hasMessageContaining("same");
    }

    /** Checks that both classes bind, or refuse, the same arguments alike; returns how many lists bound. */
    private static int sameAsTwin(Class<? extends ShellCommand> asks, Class<? extends ShellCommand> plain)
            throws Exception {
        int bound = 0;
        for (List<Object> args : List.of(List.<Object>of(), List.<Object>of("a"), List.<Object>of("a", "b"),
                List.<Object>of("a", "b", "c"), List.<Object>of("a", "b", "c", "d"), List.<Object>of("sub", "a"),
                List.<Object>of("sub", "a", "b"))) {
            String expected = outcome(plain, args);
            assertThat(outcome(asks, args)).as("%s %s", asks.getSimpleName(), args).isEqualTo(expected);
            bound += expected.equals("refused") ? 0 : 1;
        }
        return bound;
    }

    private static String outcome(Class<? extends ShellCommand> type, List<Object> args) throws Exception {
        ShellCommand c;
        try {
            c = host(null, type).instantiate("x", args);
        } catch (PicocliAdapter.BindException e) {
            return "refused";
        }
        return values(c) + ((Base) c).own;
    }

    private static Map<String, String> values(Object o) throws Exception {
        Map<String, String> out = new TreeMap<>();
        for (var f : o.getClass().getDeclaredFields()) {
            Object v = f.get(o);
            out.put(f.getName(), v instanceof char[] c ? new String(c) : v == null || v instanceof String
                    || v instanceof List ? String.valueOf(v) : values(v).toString()); // a group or a mixin
        }
        return out;
    }

    @Command(name = "top", subcommands = Middle.class)
    public static class Inherited extends Base {
        @Option(names = "--secret", interactive = true, scope = ScopeType.INHERIT, defaultValue = "none")
        String secret;
        @Option(names = "--key", interactive = true, scope = ScopeType.INHERIT, required = true) String key;
    }

    @Command(name = "middle", aliases = "mid", subcommands = Leaf.class)
    public static class Middle {
    }

    @Command(name = "leaf")
    public static class Leaf {
        @Option(names = "--own", interactive = true) String own;
    }

    @Test
    void anInheritedInteractiveOptionIsReplacedAtEveryLevel() {
        var r = host(null, Inherited.class);
        for (List<String> path : List.of(List.<String>of(), List.of("mid"), List.of("middle", "leaf"))) {
            List<Object> args = new ArrayList<>(path);
            args.addAll(List.of("--key", "k", "--secret"));
            assertThatThrownBy(() -> r.instantiate("top", args)).isInstanceOf(IllegalArgumentException.class);
            args.add("s");
            var c = (Inherited) r.instantiate("top", args);
            assertThat(c.secret).isEqualTo("s"); // the default must not win over the value given below the top
            assertThat(c.key).isEqualTo("k");
        }
        refused(r, "top", "middle", "leaf"); // --key is still required
        refused(r, "top", "--key", "k", "middle", "leaf", "--own");
    }

    static class Credentials {
        @Option(names = "--grouped", interactive = true) String grouped;
    }

    @Command(name = "groups")
    public static class Grouped extends Base {
        @ArgGroup Credentials credentials;
    }

    @Command(name = "repeats", subcommands = Leaf.class, subcommandsRepeatable = true)
    public static class Repeats extends Base {
    }

    @Test
    void anInteractiveOptionPicocliCannotReplaceFailsBuild() {
        assertThatThrownBy(() -> Shell.builder().command(Grouped.class).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--grouped")
                .hasMessageContaining("groups").hasMessageContaining("@ArgGroup");
        // picocli builds the second "leaf" anew from its annotations, so the replacement would be lost there
        assertThatThrownBy(() -> Shell.builder().command(Repeats.class).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--own")
                .hasMessageContaining("repeatable");
    }

    // ---- rewrite

    @Test
    void rewriteKeepsUntouchedValuesAndCannotEditTheCallersList() {
        Block block = new Block() { };
        Map<String, Object> map = Map.of("a", 1);
        List<Object> args = new ArrayList<>(Arrays.asList("-dry-run", block, map, null));
        List<Object> out = host(LENIENT, Probe.class).rewrite("probe", args);
        assertThat(out).hasSize(4).startsWith("--dry-run").endsWith((Object) null);
        assertThat(out.get(1)).isSameAs(block);
        assertThat(out.get(2)).isSameAs(map);
        assertThat(args).startsWith("-dry-run");

        var editing = rewriting(a -> {
            a.set(0, "x");
            return a;
        });
        assertThatThrownBy(() -> editing.rewrite("probe", args)).isInstanceOf(UnsupportedOperationException.class);
        assertThat(args).startsWith("-dry-run");
    }

    @Test
    void aListTheHostKeepsCannotChangeAfterTheRewrite() {
        List<Object> kept = new ArrayList<>(List.of("a"));
        List<Object> out = rewriting(a -> kept).rewrite("probe", List.of());
        kept.set(0, "--remove-all");
        assertThat(out).containsExactly("a");
    }

    @Test
    void rewriteThatFailsOrGivesNullThrowsAndIsNeverDescribed() {
        var none = rewriting(a -> null);
        var parameter = rewriting(a -> {
            throw new ParameterException(new CommandLine(new Probe()), "secret");
        });
        for (var r : List.of(none, parameter)) {
            assertThatThrownBy(() -> r.rewrite("probe", List.of())).isInstanceOf(RuntimeException.class)
                    .satisfies(e -> assertThat(r.explain("probe", (RuntimeException) e))
                            .isEqualTo("invalid arguments"));
        }
    }

    private static DefaultCommandRegistry rewriting(java.util.function.UnaryOperator<List<Object>> f) {
        return host(new ParsePolicy() {
            @Override
            public List<Object> rewrite(CommandSpec spec, List<Object> args) {
                return f.apply(args);
            }

            @Override
            public String describe(ParameterException error) {
                return error.getMessage();
            }
        }, Probe.class);
    }

    // ---- explain

    private static String explained(DefaultCommandRegistry r, String name, Object... args) {
        try {
            r.instantiate(name, List.of(args));
        } catch (RuntimeException e) {
            return r.explain(name, e);
        }
        throw new AssertionError("the arguments bound");
    }

    @Test
    void explainShowsTheDescriptionForAHostCommandOnly() {
        assertThat(explained(host(LENIENT, Probe.class), "probe", "--bogus"))
                .startsWith("bad: ").contains("--bogus");
        assertThat(explained(host(LENIENT, Probe.class), "probe", "--count", "many")).contains("many");
        assertThat(explained(host(null, Probe.class), "probe", "--bogus")).isEqualTo("invalid arguments");
        var builtin = new DefaultCommandRegistry(LENIENT).registerBuiltins(List.of(Probe.class), List.of());
        assertThat(explained(builtin, "probe", "--bogus")).isEqualTo("invalid arguments");
    }

    @Test
    void explainFallsBackToTheFixedText() {
        assertThat(explained(host(configure(cl -> { }), Probe.class), "probe", "--bogus"))
                .isEqualTo("invalid arguments"); // describe gives null
        for (Throwable t : List.of(new IllegalStateException("x"), new AssertionError("x"))) {
            var throwing = host(new ParsePolicy() {
                @Override
                public String describe(ParameterException error) {
                    if (t instanceof Error e) {
                        throw e;
                    }
                    throw (RuntimeException) t;
                }
            }, Probe.class);
            assertThat(explained(throwing, "probe", "--bogus")).isEqualTo("invalid arguments");
        }
        var r = host(LENIENT, Probe.class);
        assertThat(explained(r, "probe", new Object() { })).isEqualTo("invalid arguments"); // not a JSON value
        assertThat(r.explain("probe", new IllegalArgumentException("secret"))).isEqualTo("invalid arguments");
        assertThat(r.explain("gone", new IllegalArgumentException("secret"))).isEqualTo("invalid arguments");
    }
}
