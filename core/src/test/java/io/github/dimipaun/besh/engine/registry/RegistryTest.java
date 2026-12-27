package io.github.dimipaun.besh.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.toolbox.convert.ConvertCommands;
import io.github.dimipaun.besh.toolbox.filter.FilterCommands;
import io.github.dimipaun.besh.toolbox.logic.LogicCommands;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import picocli.CommandLine.Command;

class RegistryTest {
    @Test
    void explicitAndProviderRegistration() {
        var reg = new DefaultCommandRegistry().register(Cmds.Greet.class).register(new Cmds.Provider());
        assertThat(reg.commands()).extracting(CommandInfo::name).containsExactlyInAnyOrder("greet", "plain");
        assertThat(reg.find("plain")).isPresent();
        assertThat(reg.find("missing")).isEmpty();
    }

    @Test
    void discoversProvidersWithServiceLoader() {
        // test resource META-INF/services registers Cmds.Provider
        assertThat(DefaultCommandRegistry.withServiceLoader().find("plain")).isPresent();
    }

    @Test
    void duplicateNameRejected() {
        var reg = new DefaultCommandRegistry().register(Cmds.Plain.class);
        assertThatThrownBy(() -> reg.register(Cmds.Plain.class)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void concurrentRegisterFindAndInstantiateStayConsistent() throws Exception {
        for (int round = 0; round < 200; round++) {
            var reg = new DefaultCommandRegistry();
            var pool = java.util.concurrent.Executors.newFixedThreadPool(4);
            try {
                var go = new java.util.concurrent.CountDownLatch(1);
                var jobs = new java.util.ArrayList<java.util.concurrent.Future<?>>();
                jobs.add(pool.submit(() -> {
                    go.await();
                    reg.register(Cmds.Greet.class).register(Cmds.Plain.class);
                    return null;
                }));
                for (int i = 0; i < 3; i++) {
                    jobs.add(pool.submit(() -> {
                        go.await();
                        for (int k = 0; k < 200; k++) {
                            reg.commands().forEach(c -> reg.instantiate(c.name(), List.of()));
                            if (reg.find("greet").isPresent()) {
                                reg.instantiate("greet", List.of());
                            }
                        }
                        return null;
                    }));
                }
                go.countDown();
                for (var j : jobs) {
                    j.get();
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void unknownCommandRejected() {
        assertThatThrownBy(() -> new DefaultCommandRegistry().instantiate("nope", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void classWithoutCommandAnnotationRejected() {
        assertThatThrownBy(() -> new DefaultCommandRegistry().register(NoAnno.class))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aliasFindsTheCanonicalInfoAndIsNotListed() {
        var reg = new DefaultCommandRegistry().register(Remove.class);
        assertThat(reg.find("rm")).isEqualTo(reg.find("remove")).get().extracting(CommandInfo::name).isEqualTo("remove");
        assertThat(reg.commands()).extracting(CommandInfo::name).containsExactly("remove");
    }

    @Test
    void instantiateTakesOnlyTheCanonicalName() {
        // the caller authorizes the name it instantiates, so an alias must be resolved with find first
        var reg = new DefaultCommandRegistry().register(Remove.class);
        assertThat(reg.instantiate("remove", List.of())).isInstanceOf(Remove.class);
        assertThatThrownBy(() -> reg.instantiate("rm", List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anyClashOfNamesAndAliasesIsRejectedNamingBothSides() {
        clash(Remove.class, SameAlias.class, "'rm'"); // alias and alias
        clash(Remove.class, NamedRm.class, "'rm'"); // alias, then name
        clash(NamedRm.class, Remove.class, "'rm'"); // name, then alias
        clash(OwnAlias.class, OwnAlias.class, "'own'"); // the same class twice
    }

    @Test
    void anAliasThatRepeatsItsOwnCommandIsAccepted() {
        var reg = new DefaultCommandRegistry().register(OwnAlias.class);
        assertThat(reg.commands()).extracting(CommandInfo::name).containsExactly("own");
        assertThat(reg.find("own")).isPresent().isEqualTo(reg.find("mine"));
    }

    @Test
    void aClashWithEachDoesNotSuggestARename() {
        for (Class<? extends ShellCommand> type : List.of(HostEach.class, EachAlias.class)) {
            var reg = builtins();
            assertThatThrownBy(() -> reg.register(type)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(type.getName()).hasMessageContaining("the built-in 'each'")
                    .hasMessageNotContaining("renameBuiltin");
        }
    }

    @Test
    void aRenamedCommandChangesOnlyALeadingNameInErrors() {
        List<String> seen = new ArrayList<>();
        Output refusing = new Output() {
            @Override public boolean emit(io.github.dimipaun.besh.api.Record record) {
                seen.add("emit " + record.line());
                return false;
            }

            @Override public boolean print(String line) {
                seen.add("print " + line);
                return false;
            }

            @Override public void err(String message) {
                seen.add("err " + message);
            }
        };
        List<Boolean> wanted = new ArrayList<>();
        ShellCommand delegate = (in, out, ctx) -> {
            out.err("head: a head: b");
            out.err("bad head: c");
            wanted.add(out.print("head: x"));
            wanted.add(out.emit(io.github.dimipaun.besh.api.Record.text("head: y")));
            return 7;
        };
        assertThat(new RenamedCommand(delegate, "head", "first").run(null, refusing, null)).isEqualTo(7);
        assertThat(seen).containsExactly("err first: a head: b", "err bad head: c", "print head: x", "emit head: y");
        assertThat(wanted).containsExactly(false, false);
    }

    private static void clash(Class<? extends ShellCommand> first, Class<? extends ShellCommand> second, String name) {
        var reg = new DefaultCommandRegistry().register(first);
        var before = reg.commands();
        assertThatThrownBy(() -> reg.register(second)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(name).hasMessageContaining(first.getName()).hasMessageContaining(second.getName())
                .hasMessageNotContaining("renameBuiltin");
        assertThat(reg.commands()).isEqualTo(before);
    }

    @Test
    void renamedBuiltinKeepsItsInfoUnderTheNewName() {
        var plain = builtins();
        var reg = builtins(Map.entry("t2r", "to-records")).register(HostT2r.class);
        assertThat(reg.builtin("t2r")).isEqualTo("to-records");
        assertThat(reg.builtin("sort")).isEqualTo("sort");
        assertThat(reg.builtin("no-such")).isEqualTo("no-such");
        CommandInfo renamed = reg.find("to-records").orElseThrow();
        assertThat(renamed.options()).isEqualTo(plain.find("t2r").orElseThrow().options());
        assertThat(renamed.name()).isEqualTo("to-records");
        assertThat(reg.instantiate("t2r", List.of())).isInstanceOf(HostT2r.class);
        assertThat(builtins(Map.entry("t2r", "to-records")).find("t2r")).isEmpty();
    }

    @Test
    void builtinsMaySwapNames() {
        var reg = builtins(Map.entry("head", "tail"), Map.entry("tail", "head"));
        assertThat(reg.builtin("head")).isEqualTo("tail");
        assertThat(reg.builtin("tail")).isEqualTo("head");
    }

    @Test
    void badRenamesAreRejectedNamingBothSides() {
        rejected("'nope' is not a built-in", Map.entry("nope", "x"));
        rejected("'x'", Map.entry("group", "x"), Map.entry("group", "y"));
        rejected("built-in 'sort'", Map.entry("group", "sort"));
        rejected("'x'", Map.entry("group", "x"), Map.entry("sort", "x"));
        rejected("block", Map.entry("each", "x"));
        rejected("blank", Map.entry("group", " "));
    }

    @SafeVarargs
    private static void rejected(String text, Map.Entry<String, String>... renames) {
        var last = renames[renames.length - 1];
        assertThatThrownBy(() -> builtins(renames)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(text).hasMessageContaining("'" + last.getKey() + "'")
                .hasMessageContaining("'" + last.getValue() + "'");
    }

    @SafeVarargs
    private static DefaultCommandRegistry builtins(Map.Entry<String, String>... renames) {
        List<Class<? extends ShellCommand>> all = new ArrayList<>(ConvertCommands.all());
        all.addAll(FilterCommands.all());
        all.addAll(LogicCommands.all());
        return new DefaultCommandRegistry().registerBuiltins(all, List.of(renames));
    }

    @Command(name = "remove", aliases = "rm")
    public static class Remove extends NoAnno {
    }

    @Command(name = "erase", aliases = "rm")
    public static class SameAlias extends NoAnno {
    }

    @Command(name = "rm")
    public static class NamedRm extends NoAnno {
    }

    @Command(name = "own", aliases = {"own", "mine", "mine"})
    public static class OwnAlias extends NoAnno {
    }

    @Command(name = "each")
    public static class HostEach extends NoAnno {
    }

    @Command(name = "loop", aliases = "each")
    public static class EachAlias extends NoAnno {
    }

    @Command(name = "t2r")
    public static class HostT2r extends NoAnno {
    }

    public static class NoAnno implements ShellCommand {
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }
}
