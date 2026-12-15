package io.github.dimipaun.besh.http.wire;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProtocolHandlerTest {

    @Test
    void headerNamesAreCaseInsensitive() {
        Map<String, List<String>> h = ProtocolHandler.headers(Map.of("Origin", List.of("https://evil.example")));
        assertThat(h.get("origin")).containsExactly("https://evil.example");
        assertThat(h.get("ORIGIN")).containsExactly("https://evil.example");
        assertThat(h.containsKey("oRiGiN")).isTrue();
    }

    @Test
    void valuesKeepTheirOrder() {
        assertThat(ProtocolHandler.headers(Map.of("X", List.of("b", "a"))).get("x")).containsExactly("b", "a");
    }
}
