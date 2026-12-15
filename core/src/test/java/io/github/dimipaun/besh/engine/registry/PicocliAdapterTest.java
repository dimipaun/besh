package io.github.dimipaun.besh.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.*;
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
}
