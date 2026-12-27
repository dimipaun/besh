package io.github.dimipaun.besh.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.spi.ParsePolicy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * A value attached to an option ({@code --opt=x}) is that option's value or an error, never another option. When the
 * value is optional, picocli would parse {@code --opt=--all} as {@code --opt --all}.
 */
class AttachedValueTest {
    static class Mixed {
        @Option(names = "--mix", arity = "0..1") String mix;
    }

    @Command(name = "p", subcommands = Sub.class)
    static class P implements ShellCommand {
        @Option(names = {"-a", "--all"}) boolean all;
        @Option(names = "-r") boolean r;
        @Option(names = {"-o", "--opt"}, arity = "0..1") String opt;
        @Option(names = "--fall", arity = "0..1", fallbackValue = "fell") String fall;
        @Option(names = {"-l", "--list"}, arity = "0..*") List<String> list;
        @Option(names = "-n", arity = "0..*") List<Integer> numbers;
        @Option(names = "--range", arity = "1..2") List<String> range;
        @Option(names = "--map", arity = "0..*") Map<String, String> map;
        @Option(names = "--num", arity = "0..1") Integer num;
        @Option(names = {"-y", "--yes"}, arity = "0..1", negatable = true) boolean yes;
        @Option(names = "--company") String company;
        @Option(names = "bare") boolean bare;
        @Mixin Mixed mixed;
        @Parameters List<String> ids = List.of();

        @Override
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }

        String state() {
            return List.of(all, r, yes, bare, ids) + " " + opt + " " + fall + " " + list + " " + numbers + " " + range
                    + " " + map + " " + num + " " + company + " " + mixed.mix;
        }
    }

    @Command(name = "rm")
    static class Sub {
        @Option(names = "--deep") boolean deep;
        @Option(names = "--sub", arity = "0..1") String sub;
        @Parameters List<String> ids = List.of();
    }

    private abstract static class Quiet implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }

    @Command(name = "flags", subcommands = Ls.class)
    static class Flags extends Quiet {
        @Option(names = "-a") boolean a;
        @Option(names = "-l") boolean l;
        @Option(names = "-s") boolean s;
    }

    @Command(name = "ls")
    static class Ls {
    }

    @Command(name = "many", subcommandsRepeatable = true, subcommands = {One.class, Two.class})
    static class Repeatable extends Quiet {
    }

    @Command(name = "one")
    static class One {
        @Option(names = "--sub", arity = "0..1") String sub;
    }

    @Command(name = "two")
    static class Two {
    }

    @Command(name = "five")
    static class Five extends P {
        @Option(names = "-5") boolean five;
    }

    private static final ParsePolicy COLON = new ParsePolicy() {
        @Override
        public void configure(CommandLine cl) {
            cl.setSeparator(":");
        }
    };

    private final DefaultCommandRegistry reg = new DefaultCommandRegistry().register(P.class).register(Five.class);

    private static void assertRefused(DefaultCommandRegistry reg, String name, Object... words) {
        assertThatThrownBy(() -> reg.instantiate(name, List.of(words)), "%s", List.of(words))
                .isInstanceOf(PicocliAdapter.BindException.class).hasMessageNotContaining("--");
    }

    @ParameterizedTest
    @ValueSource(strings = {"--opt=--all", "-o=--all", "-o=-a", "--opt=-ra", "--opt=--", "--opt=--company=x", "--opt=-ox",
        "--opt=--no-yes", "--opt=rm", "--opt=bare", "-ro=bare", "-ro=rm", "--fall=--all", "--mix=--all", "--num=-a"})
    void aValueThatPicocliWouldParseAgainIsRefused(String word) {
        assertRefused(reg, "p", "-r", word, "101");
        assertRefused(new DefaultCommandRegistry(new ParsePolicy() { }).register(P.class), "p", word, "101");
    }

    @Test
    void theOptionsOfASubcommandAndAnotherSeparatorAreCovered() {
        assertRefused(reg, "p", "rm", "--sub=--deep");
        assertThatCode(() -> reg.instantiate("p", List.of("rm", "--sub=x"))).doesNotThrowAnyException();
        assertRefused(new DefaultCommandRegistry(COLON).register(P.class), "p", "--opt:--all");
    }

    /** picocli takes the next argument for the value, so 101 would no longer be a parameter. */
    @Test
    void anEmptyValueInAClusterIsRefused() {
        assertRefused(reg, "p", "-ro=", "101");
        assertThat(((P) reg.instantiate("p", List.of("-r", "-o=", "101"))).ids).containsExactly("101");
    }

    @Test
    void aNegativeNumberIsAValueUnlessItNamesAnOption() {
        for (String n : List.of("-5", "-0.5", "-50")) {
            assertThat(((P) reg.instantiate("p", List.of("--opt=" + n))).opt).isEqualTo(n);
        }
        assertRefused(reg, "five", "--opt=-5");
        assertRefused(reg, "five", "--opt=-50");
    }

    @Test
    void afterALiteralDoubleDashEveryWordIsAParameter() {
        assertThat(((P) reg.instantiate("p", List.of("--", "--opt=--all"))).ids).containsExactly("--opt=--all");
    }

    @Test
    void aSeparateWordStillLeavesTheOptionWithoutAValue() {
        P p = (P) reg.instantiate("p", List.of("--opt", "--all"));
        assertThat(p.all).isTrue();
        assertThat(p.opt).isEmpty();
    }

    /** Without a separator these are options in one word, as in {@code -ra}: not a value that turns into an option. */
    @Test
    void aClusterOfOptionsStillBinds() {
        for (String word : List.of("-ra", "-ya", "-na")) {
            assertThat(((P) reg.instantiate("p", List.of(word))).all).as(word).isTrue();
        }
    }

    /** {@code ls} is a subcommand here, but after the flag {@code -a} it is the flags {@code -l -s}. */
    @Test
    void aClusterOfFlagsThatEndsLikeASubcommandStillBinds() {
        Flags f = (Flags) new DefaultCommandRegistry().register(Flags.class).instantiate("flags", List.of("-als"));
        assertThat(List.of(f.a, f.l, f.s)).containsOnly(true);
    }

    /** A repeatable subcommand is recognized after another one, so its name is no value there. */
    @Test
    void theNameOfARepeatableSubcommandIsRefused() {
        DefaultCommandRegistry repeatable = new DefaultCommandRegistry().register(Repeatable.class);
        assertRefused(repeatable, "many", "one", "--sub=two");
        assertThatCode(() -> repeatable.instantiate("many", List.of("one", "--sub=x", "two"))).doesNotThrowAnyException();
        assertThatCode(() -> reg.instantiate("p", List.of("rm", "--sub=rm"))).doesNotThrowAnyException();
    }

    /** picocli itself is the reference: what it takes apart is refused, and every other word binds as before. */
    @Test
    void exactlyTheWordsThatPicocliTakesApartAreRefused() {
        int refused = 0;
        int bound = 0;
        for (String option : List.of("--opt=", "-o=", "-o", "-ro=", "-ro", "--fall=", "--list=", "-l=", "-rl=", "-l", "-n=",
                "-rn=", "--range=", "--map=", "--num=", "--yes=", "--no-yes=", "-y=", "-ry=", "--company=", "--mix=")) {
            for (String value : List.of("--all", "-a", "-ra", "-aq", "--opt=x", "-o=x", "-ox", "--no-yes", "--yes=true", "--",
                    "---", "-", "rm", "rmx", "bare", "bare=x", "-5", "-0.5", "-1e3", "-acme", "--nope", "x", "", "all", "k=v",
                    "k=--all", "=", "=x", "true", "7", "--all=true", "--company", "--company=x", "5r", "%s")) {
                if (!option.endsWith("=") && (value.isEmpty() || value.startsWith("="))) {
                    continue; // nothing is attached, or it is the word of an option listed with its "="
                }
                String word = option + value;
                P raw = new P();
                CommandLine cl = new CommandLine(raw);
                boolean apart;
                try {
                    var parsed = cl.parseArgs(word, "101");
                    apart = raw.all || raw.bare || parsed.hasSubcommand() || raw.r != option.startsWith("-r")
                            || raw.yes && !option.contains("y") || raw.company != null && !option.contains("company")
                            || raw.opt != null && !raw.opt.equals(value) || raw.fall != null && !raw.fall.equals(value)
                            || raw.mixed.mix != null && !raw.mixed.mix.equals(value)
                            || option.matches("-r.=") && value.isEmpty() // it took the 101 instead
                            || !raw.ids.equals(List.of("101")) && !takesMore(option);
                } catch (CommandLine.ParameterException e) {
                    assertRefused(reg, "p", word, "101");
                    continue;
                }
                if (apart) {
                    refused++;
                    assertRefused(reg, "p", word, "101");
                } else {
                    bound++;
                    P p = (P) reg.instantiate("p", List.of(word, "101"));
                    assertThat(p.state()).as(word).isEqualTo(raw.state());
                }
            }
        }
        assertThat(refused).isGreaterThan(30);
        assertThat(bound).isGreaterThan(200);
    }

    /** These options take the 101 as one more value. */
    private static boolean takesMore(String option) {
        return option.matches("--list=|-r?l=?|-r?n=?|--range=|--map=");
    }
}
