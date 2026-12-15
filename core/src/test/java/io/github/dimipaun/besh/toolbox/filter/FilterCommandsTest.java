package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FilterCommandsTest {
    @Test
    void listsAllEight() {
        assertThat(FilterCommands.all()).hasSize(8);
    }
}
