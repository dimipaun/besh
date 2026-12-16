package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConvertCommandsTest {
    @Test
    void everyCommandDeclaresKindsAndIsNamed() {
        assertThat(ConvertCommands.all()).hasSize(6).allSatisfy(c -> {
            assertThat(c.getAnnotation(io.github.dimipaun.besh.api.Accepts.class)).isNotNull();
            assertThat(c.getAnnotation(io.github.dimipaun.besh.api.Emits.class)).isNotNull();
            assertThat(c.getAnnotation(picocli.CommandLine.Command.class).name()).isNotBlank();
        });
    }
}
