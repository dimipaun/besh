package io.github.dimipaun.besh.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.*;
import java.util.List;
import org.junit.jupiter.api.Test;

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
    void unknownCommandRejected() {
        assertThatThrownBy(() -> new DefaultCommandRegistry().instantiate("nope", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void classWithoutCommandAnnotationRejected() {
        assertThatThrownBy(() -> new DefaultCommandRegistry().register(NoAnno.class))
                .isInstanceOf(IllegalArgumentException.class);
    }

    public static class NoAnno implements ShellCommand {
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }
}
