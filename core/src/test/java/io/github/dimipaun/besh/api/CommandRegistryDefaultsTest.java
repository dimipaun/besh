package io.github.dimipaun.besh.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A registry written against 0.1.0 keeps its behaviour: the C2 methods all have neutral defaults. */
class CommandRegistryDefaultsTest {
    private final CommandRegistry registry = new CommandRegistry() {
        @Override
        public Collection<CommandInfo> commands() {
            return List.of();
        }

        @Override
        public Optional<CommandInfo> find(String name) {
            return Optional.empty();
        }

        @Override
        public ShellCommand instantiate(String name, List<Object> args) {
            throw new UnsupportedOperationException();
        }
    };

    @Test
    void rewriteReturnsTheArgumentsItGot() {
        List<Object> args = List.of("--name", 5);
        assertThat(registry.rewrite("probe", args)).isSameAs(args);
    }

    @Test
    void explainHidesTheErrorText() {
        assertThat(registry.explain("probe", new IllegalArgumentException("hidden value")))
                .isEqualTo("invalid arguments");
    }

    @Test
    void builtinKeepsItsName() {
        assertThat(registry.builtin("t2r")).isEqualTo("t2r");
    }

    @Test
    void noCommandConfirmsWhen() {
        assertThat(registry.confirmsWhen("probe")).isFalse();
    }
}
