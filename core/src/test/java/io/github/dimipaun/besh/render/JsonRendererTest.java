package io.github.dimipaun.besh.render;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import io.github.dimipaun.besh.api.Record;
import org.junit.jupiter.api.Test;

class JsonRendererTest {
    private final JsonRenderer r = new JsonRenderer();

    @Test
    void oneCompactLinePerRecord() {
        String out = r.render(List.of(Record.of("a", 1, "b", List.of("x")), Record.text("hi \"q\"")));
        assertThat(out).isEqualTo("{\"a\":1,\"b\":[\"x\"]}\n{\"line\":\"hi \\\"q\\\"\"}\n");
    }

    @Test
    void emptyInputRendersNothing() {
        assertThat(r.render(List.of())).isEmpty();
    }
}
