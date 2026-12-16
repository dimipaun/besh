package io.github.dimipaun.besh.http.protocol.response;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OutputLimitTest {
    private static Support limited(long max) {
        return new Support(DefaultLimits.builder().maxOutputBytes(max).build(), false);
    }

    @Test
    void totalBytesIncludingEndStayWithinTheLimit() {
        Support s = limited(600);
        boolean stopped = false;
        for (int i = 0; i < 100 && !stopped; i++) {
            stopped = !s.writer.send(new Event.Out(Record.of("pad", "x".repeat(50))));
        }
        assertThat(stopped).isTrue();
        assertThat(s.writer.cancelled()).isTrue();
        assertThat(s.writer.send(new Event.Out(Record.of("a", 1)))).isFalse();
        assertThat(s.writer.send(new Event.End(0, Map.of("v", "keep")))).isTrue();
        assertThat(s.bytes.size()).isLessThanOrEqualTo(600);
        var all = s.json();
        assertThat(all.get(all.size() - 2).get("type").asText()).isEqualTo("err");
        var end = all.getLast();
        assertThat(end.get("type").asText()).isEqualTo("end");
        assertThat(end.get("status").asInt()).as("truncated output is never success").isNotZero();
        assertThat(end.get("vars").get("v").asText()).isEqualTo("keep");
    }

    @Test
    void oversizeVarsFallBackToEmptyVarsAndFailure() {
        Support s = limited(300);
        s.writer.send(new Event.End(0, Map.of("big", "y".repeat(1000))));
        assertThat(s.lines()).containsExactly("{\"type\":\"end\",\"status\":1,\"vars\":{}}");
    }

    @Test
    void oneNoticeOnly() {
        Support s = limited(300);
        for (int i = 0; i < 20; i++) {
            s.writer.send(new Event.Out(Record.of("pad", "x".repeat(60))));
        }
        assertThat(s.json().stream().filter(n -> n.get("type").asText().equals("err"))).hasSize(1);
    }
}
