package io.github.dimipaun.besh.complete;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandInfo.OptionInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Authorizer;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompleterTest {
    private static CommandInfo info(String name, OptionInfo... opts) {
        return new CommandInfo(name, List.of(opts), InputKind.NONE, OutputKind.TEXT, Optional.empty());
    }

    private static final Map<String, CommandInfo> ALL = new LinkedHashMap<>();
    static {
        for (CommandInfo c : List.of(
                info("list-users", new OptionInfo(List.of("--role", "-r"), "the role", List.of("admin", "user")),
                        new OptionInfo(List.of("--limit"), "max rows", List.of())),
                info("grep"), info("audit-log", new OptionInfo(List.of("--secret"), "hidden opt", List.of("x"))),
                info("echo"))) {
            ALL.put(c.name(), c);
        }
    }

    private final CommandRegistry registry = new CommandRegistry() {
        public Collection<CommandInfo> commands() { return ALL.values(); }
        public Optional<CommandInfo> find(String n) { return Optional.ofNullable(ALL.get(n)); }
        public ShellCommand instantiate(String n, List<Object> a) { throw new UnsupportedOperationException(); }
    };
    private final DefaultCompleter completer = new DefaultCompleter(registry,
            AllowListAuthorizer.of("list-users", "grep", "echo"), DefaultLimits.defaults());
    private final Map<String, Object> vars = Map.of("owner", Map.of("role", "x", "name", "y"), "ids", List.of(1),
            "other", "s");

    private Completion at(String line) {
        return completer.complete("u", line, line.length(), vars);
    }

    private List<String> texts(String line) {
        return at(line).candidates().stream().map(Candidate::text).toList();
    }

    @Test
    void hidesCommandsTheCallerMayNotRun() {
        assertThat(texts("")).containsExactly("echo", "grep", "list-users");
        assertThat(texts("a")).isEmpty(); // audit-log is denied: no prefix hint either
        assertThat(texts("l")).containsExactly("list-users");
    }

    @Test
    void commandAfterPipeSemicolonAndOr() {
        for (String s : List.of("echo hi | g", "echo hi; g", "echo hi && g", "echo hi || g", "echo hi\ng")) {
            assertThat(texts(s)).as(s).containsExactly("grep");
        }
    }

    @Test
    void timeIsFollowedByACommand() {
        assertThat(texts("time ")).containsExactly("echo", "grep", "list-users");
        for (String s : List.of("time g", "echo hi; time g", "if time g", "time echo hi | g")) {
            assertThat(texts(s)).as(s).containsExactly("grep");
        }
        assertThat(texts("time list-users --role ")).containsExactly("admin", "user");
    }

    @Test
    void nothingAfterASingleAmpersand() {
        for (String s : List.of("echo hi & ", "echo hi & g", "echo hi &g", "list-users & -", "list-users --role & ",
                "echo & $o", "echo & @f", "echo hi & echo; g")) {
            assertThat(at(s)).as(s).isEqualTo(new Completion(List.of(), false));
        }
    }

    @Test
    void afterDashOffersOptionsWithDescriptions() {
        Completion c = at("list-users --");
        assertThat(c.candidates()).containsExactly(new Candidate("--limit", "max rows"),
                new Candidate("--role", "the role"));
        assertThat(texts("list-users -r")).containsExactly("-r");
    }

    @Test
    void optionValueOffersDeclaredValues() {
        assertThat(texts("list-users --role ")).containsExactly("admin", "user");
        assertThat(texts("list-users --role a")).containsExactly("admin");
        assertThat(texts("list-users --limit ")).isEmpty();
    }

    @Test
    void noLeakOfDeniedCommandOptionsOrValues() {
        assertThat(texts("audit-log --")).isEmpty();
        assertThat(texts("audit-log --secret ")).isEmpty();
        assertThat(texts("nosuch --")).isEmpty(); // unknown looks the same as denied
        assertThat(texts("nosuch")).isEmpty();
    }

    @Test
    void afterDollarOffersVariableNames() {
        assertThat(texts("echo $")).containsExactly("$ids", "$other", "$owner");
        assertThat(texts("echo $o")).containsExactly("$other", "$owner");
    }

    @Test
    void afterDotOffersFields() {
        assertThat(texts("echo $owner.")).containsExactly("$owner.name", "$owner.role");
        assertThat(texts("echo $owner.r")).containsExactly("$owner.role");
        assertThat(texts("echo $other.")).isEmpty();
        assertThat(texts("echo $nope.")).isEmpty();
    }

    @Test
    void afterAtSignIsLocalFileWithNoCandidates() {
        Completion c = at("grep @da");
        assertThat(c.localFile()).isTrue();
        assertThat(c.candidates()).isEmpty();
        assertThat(at("echo hi > @").localFile()).isTrue();
        assertThat(at("echo").localFile()).isFalse();
    }

    @Test
    void cursorAtZeroAndMidWord() {
        assertThat(completer.complete("u", "list-users", 0, vars).candidates()).hasSize(3);
        assertThat(completer.complete("u", "gre echo", 3, vars).candidates()).extracting(Candidate::text)
                .containsExactly("grep");
        assertThat(completer.complete("u", "grep", 99, vars).candidates()).hasSize(1); // clamped
        assertThat(completer.complete("u", "grep", -5, vars).candidates()).hasSize(3);
    }

    @Test
    void unicodeAndSurrogates() {
        String line = "echo 😀 | g";
        assertThat(texts(line)).containsExactly("grep");
        String emoji = "echo 😀";
        for (int i = 0; i <= emoji.length(); i++) { // no cursor position throws
            completer.complete("u", emoji, i, vars);
        }
        assertThat(completer.complete("u", "😀x", 1, vars).candidates()).hasSize(3);
        assertThat(texts("é")).isEmpty();
    }

    @Test
    void partialQuoteDegradesQuietly() {
        assertThat(texts("echo \"abc")).isEmpty();
        assertThat(texts("echo \"a b ")).isEmpty();
        assertThat(texts("echo 'x | g")).isEmpty();
        assertThat(texts("echo [1, 2")).isEmpty();
        assertThat(texts("echo \"$")).isEmpty() ;
        assertThat(at("echo \"x\" $o").candidates()).hasSize(2);
    }

    @Test
    void singleQuotedWordsOfferNothingLikeDoubleQuotedOnes() {
        assertThat(texts("echo 'abc")).isEmpty();
        assertThat(texts("echo 'a b ")).isEmpty();
        assertThat(texts("echo '$")).isEmpty(); // '$' is a literal inside single quotes
        assertThat(texts("list-users --role 'ad")).isEmpty();
        assertThat(texts("list-users --role \"ad")).isEmpty();
    }

    @Test
    void nothingInsideAnOpenQuoteOrAfterARedirectOperatorExceptAtFiles() {
        for (String l : new String[] {"echo 'a $o", "echo 'a @f", "echo 'a>$o", "echo hi >$o"}) {
            assertThat(at(l).candidates()).as(l).isEmpty();
            assertThat(at(l).localFile()).as(l).isFalse();
        }
        assertThat(at("echo hi >@f").localFile()).isTrue();
        assertThat(texts("echo $o")).containsExactly("$other", "$owner");
    }

    @Test
    void nothingInsideAnUnclosedSubstitutionNotEvenALocalFile() {
        assertThat(at("echo $(cat @f").candidates()).isEmpty();
        assertThat(at("echo $(cat @f").localFile()).isFalse();
    }

    @Test
    void angleBracketsBreakWordsAndATargetGetsNoCandidates() {
        assertThat(at("echo hi >@f").localFile()).isTrue();
        assertThat(at("cat <@f").localFile()).isTrue();
        assertThat(at("echo hi >>@f").localFile()).isTrue();
        assertThat(texts("echo hi >e")).isEmpty(); // a target is not a command position
        assertThat(texts("list-users >-")).isEmpty(); // nor an option position
        assertThat(texts("list-users > -")).isEmpty();
        assertThat(texts("list-users --role >a")).isEmpty(); // nor an option value
        assertThat(texts("echo a|g")).containsExactly("grep");
    }

    @Test
    void nullsNeverThrow() {
        assertThat(completer.complete("u", null, 0, null).candidates()).isEmpty();
        assertThat(completer.complete("u", "echo $", 6, null).candidates()).isEmpty();
    }

    private static DefaultCompleter completerOver(List<CommandInfo> cmds, AllowListAuthorizer auth) {
        Map<String, CommandInfo> m = new LinkedHashMap<>();
        cmds.forEach(c -> m.put(c.name(), c));
        CommandRegistry r = new CommandRegistry() {
            public Collection<CommandInfo> commands() { return m.values(); }
            public Optional<CommandInfo> find(String n) { return Optional.ofNullable(m.get(n)); }
            public ShellCommand instantiate(String n, List<Object> a) { throw new UnsupportedOperationException(); }
        };
        return new DefaultCompleter(r, auth, DefaultLimits.defaults());
    }

    @Test
    void eachIsACommandWithOptionsAndItsBlockBodyIsACommandPosition() {
        DefaultCompleter c = completerOver(List.of(
                info("each", new OptionInfo(List.of("-v", "--var"), "loop variable", List.of())), info("echo")),
                AllowListAuthorizer.of("each", "echo"));
        List<String> opts = c.complete("u", "each -", 6, vars).candidates().stream().map(Candidate::text).toList();
        assertThat(opts).containsExactly("--var", "-v");
        assertThat(c.complete("u", "each { ec", 9, vars).candidates()).extracting(Candidate::text)
                .containsExactly("echo");
        assertThat(c.complete("u", "each { ", 7, vars).candidates()).extracting(Candidate::text)
                .containsExactly("each", "echo");
    }

    @Test
    void authorizesBeforeSortingAndCapping() {
        List<CommandInfo> cmds = new java.util.ArrayList<>();
        for (int i = 0; i < 250; i++) cmds.add(info(String.format("a%03d", i)));
        cmds.add(info("zallowed"));
        DefaultCompleter c = completerOver(cmds, AllowListAuthorizer.of("zallowed"));
        assertThat(c.complete("u", "", 0, vars).candidates()).extracting(Candidate::text)
                .containsExactly("zallowed");
        assertThat(c.complete("u", "a", 1, vars).candidates()).isEmpty();
    }

    @Test
    void unknownAndDeniedCommandsGiveIdenticalCompletions() {
        for (String tail : List.of(" ", " --", " --secret ")) {
            assertThat(at("nosuch" + tail)).as(tail).isEqualTo(at("audit-log" + tail));
        }
    }

    @Test
    void candidateListsAreCappedAtTwoHundredInSortedOrder() {
        Map<String, Object> many = new LinkedHashMap<>();
        for (int i = 0; i < 250; i++) many.put(String.format("v%03d", i), i);
        List<String> got = completer.complete("u", "echo $v", 7, many).candidates().stream().map(Candidate::text).toList();
        assertThat(got).hasSize(DefaultCompleter.MAX_CANDIDATES).first().isEqualTo("$v000");
        assertThat(got.get(199)).isEqualTo("$v199");
    }

    /** {@code pb} is an alias of {@code probe}. */
    private static DefaultCompleter aliased(Authorizer auth) {
        CommandInfo probe = info("probe", new OptionInfo(List.of("--type"), "the type", List.of("info", "warn")));
        return new DefaultCompleter(new CommandRegistry() {
            public Collection<CommandInfo> commands() { return List.of(probe); }
            public Optional<CommandInfo> find(String n) {
                return n.equals("pb") || n.equals("probe") ? Optional.of(probe) : Optional.empty();
            }
            public ShellCommand instantiate(String n, List<Object> a) { throw new UnsupportedOperationException(); }
        }, auth, DefaultLimits.defaults());
    }

    private static List<String> texts(DefaultCompleter c, String line) {
        return c.complete("u", line, line.length(), Map.of()).candidates().stream().map(Candidate::text).toList();
    }

    @Test
    void anAliasIsNotOfferedButItsCommandsOptionsAre() {
        DefaultCompleter c = aliased(AllowListAuthorizer.of("probe"));
        assertThat(texts(c, "p")).containsExactly("probe");
        assertThat(texts(c, "pb")).isEmpty();
        assertThat(texts(c, "pb --")).containsExactly("--type");
        assertThat(texts(c, "pb --type ")).containsExactly("info", "warn");
    }

    @Test
    void aDeniedAliasLooksUnknownEvenWhenTheAuthorizerAllowsNamesItDoesNotKnow() {
        DefaultCompleter c = aliased(new Authorizer() {
            public boolean mayRun(String user, String command) { return !command.equals("probe"); }
            public boolean mayRun(String user, String command, List<Object> args) { return true; }
        });
        for (String line : List.of("", "p", "pb", "pb ", "pb --", "pb --type ", "nosuch --", "nosuch --type ")) {
            assertThat(texts(c, line)).as(line).isEmpty();
        }
    }

    @Test
    void theAuthorizerIsAskedAboutAnUnregisteredNameToo() {
        List<String> asked = new java.util.ArrayList<>();
        texts(aliased(new Authorizer() {
            public boolean mayRun(String user, String command) { return asked.add(command); }
            public boolean mayRun(String user, String command, List<Object> args) { return true; }
        }), "nosuch --");
        assertThat(asked).containsExactly("nosuch");
    }
}
