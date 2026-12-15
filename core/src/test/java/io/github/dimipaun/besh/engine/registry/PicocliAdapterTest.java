package io.github.dimipaun.besh.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.List;
import org.junit.jupiter.api.Test;

class PicocliAdapterTest {
    private final DefaultCommandRegistry reg = new DefaultCommandRegistry().register(Cmds.Greet.class);

    @Test
    void freshInstancePerInvocation() {
        var a = (Cmds.Greet) reg.instantiate("greet", List.of("--name", "ann"));
        var b = (Cmds.Greet) reg.instantiate("greet", List.of("--name", "bob"));
        assertThat(a).isNotSameAs(b);
        assertThat(a.name).isEqualTo("ann");
        assertThat(b.name).isEqualTo("bob");
    }

    @Test
    void nonStringArgsBindAsCompactJsonAndBlockAsPlaceholder() {
        Block block = new Block() { };
        var c = (Cmds.Greet) reg.instantiate("greet", List.of(5, java.util.Map.of("a", 1), block, "x y"));
        assertThat(c.rest).containsExactly("5", "{\"a\":1}", "{block}", "x y");
    }

    @Test
    void exposesInfo() {
        CommandInfo i = reg.find("greet").orElseThrow();
        assertThat(i.accepts()).isEqualTo(InputKind.NONE);
        assertThat(i.emits()).isEqualTo(OutputKind.RECORDS);
        assertThat(i.confirmPrompt()).contains("Really greet?");
        var byName = i.options().stream().filter(o -> o.names().contains("--name")).findFirst().orElseThrow();
        assertThat(byName.names()).containsExactly("-n", "--name");
        assertThat(byName.description()).isEqualTo("who");
        var role = i.options().stream().filter(o -> o.names().contains("--role")).findFirst().orElseThrow();
        assertThat(role.values()).containsExactly("ADMIN", "USER");
        var mode = i.options().stream().filter(o -> o.names().contains("--mode")).findFirst().orElseThrow();
        assertThat(mode.values()).containsExactly("fast", "slow");
    }

    @Test
    void defaultsToTextAndNoConfirm() {
        CommandInfo i = new DefaultCommandRegistry().register(Cmds.Plain.class).find("plain").orElseThrow();
        assertThat(i.accepts()).isEqualTo(InputKind.TEXT);
        assertThat(i.emits()).isEqualTo(OutputKind.TEXT);
        assertThat(i.confirmPrompt()).isEmpty();
    }

    @Test
    void badArgumentsAreIllegalArgument() {
        assertThatThrownBy(() -> reg.instantiate("greet", List.of("--nope")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void atFileArgumentBindsLiterallyAndNeverReadsTheFile(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        var f = dir.resolve("args.txt");
        java.nio.file.Files.writeString(f, "--secret-content-xyz");
        var c = (Cmds.Greet) reg.instantiate("greet", List.of("@" + f));
        assertThat(c.rest).containsExactly("@" + f);
    }

    @Test
    void errorMessagesCarryNoFilePathsOrFileContent(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        var f = dir.resolve("args.txt");
        java.nio.file.Files.writeString(f, "--secret-content-xyz");
        assertThatThrownBy(() -> reg.instantiate("greet", List.of("--role", "@" + f)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("secret-content-xyz")
                .hasMessageNotContaining(dir.toString());
    }

    @Test
    void helpPrintsNothingAndDoesNotExit() {
        var out = new java.io.ByteArrayOutputStream();
        var err = new java.io.ByteArrayOutputStream();
        var so = System.out;
        var se = System.err;
        System.setOut(new java.io.PrintStream(out));
        System.setErr(new java.io.PrintStream(err));
        try {
            var c = (Cmds.Greet) reg.instantiate("greet", List.of("--help"));
            assertThat(c.help).isTrue();
            reg.instantiate("greet", List.of("--version"));
        } finally {
            System.setOut(so);
            System.setErr(se);
        }
        assertThat(out.size()).isZero();
        assertThat(err.size()).isZero();
    }

    @Test
    void recordsBindThroughTheRecordCodecEvenNested() {
        var c = (Cmds.Greet) reg.instantiate("greet", List.of(Record.of("k", 1),
                List.of(Record.of("k", 1), java.util.Map.of("n", Record.text("x"))), Record.text("x")));
        assertThat(c.rest).containsExactly("{\"k\":1}", "[{\"k\":1},{\"n\":{\"line\":\"x\"}}]", "{\"line\":\"x\"}");
    }

    @Test
    void recordNestedInRecordBinds() {
        var c = (Cmds.Greet) reg.instantiate("greet", List.of(Record.of("a", Record.of("b", 1))));
        assertThat(c.rest).containsExactly("{\"a\":{\"b\":1}}");
    }

    @Test
    void optionValuesAreImmutable() {
        var role = reg.find("greet").orElseThrow().options().stream()
                .filter(o -> o.names().contains("--role")).findFirst().orElseThrow();
        assertThatThrownBy(() -> role.values().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void descriptionsAreNeverInterpolated() {
        var r = new DefaultCommandRegistry().register(Cmds.Env.class);
        var o = r.find("envy").orElseThrow().options().get(0);
        assertThat(o.description()).isEqualTo("home ${env:HOME}");
    }

    @Test
    void unserializableArgumentErrorCarriesNoJacksonMessage() {
        assertThatThrownBy(() -> reg.instantiate("greet", List.of(new Object() { })))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("argument is not a JSON value");
    }

    @Test
    void providerRegistrationIsAtomic() {
        var r = new DefaultCommandRegistry().register(Cmds.Plain.class);
        CommandProvider p = () -> List.of(Cmds.Greet.class, Cmds.Plain.class);
        assertThatThrownBy(() -> r.register(p)).isInstanceOf(IllegalArgumentException.class);
        assertThat(r.find("greet")).isEmpty();
    }
}
