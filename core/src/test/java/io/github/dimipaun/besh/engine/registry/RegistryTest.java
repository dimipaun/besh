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

    public static class NoAnno implements ShellCommand {
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }
}
