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

    @Test
    void namesAreTheDocumentedFilters() {
        var names = FilterCommands.all().stream()
                .map(c -> c.getAnnotation(picocli.CommandLine.Command.class).name()).toList();
        assertThat(names).containsExactly("select", "get", "sort", "uniq", "head", "tail", "count", "group");
    }
}
