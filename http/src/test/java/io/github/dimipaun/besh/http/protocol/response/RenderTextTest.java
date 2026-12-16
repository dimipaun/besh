package io.github.dimipaun.besh.http.protocol.response;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RenderTextTest {

    @Test
    void recordsBecomeTableLinesAtEnd() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        s.writer.send(new Event.Out(Record.of("name", "alice", "role", "admin")));
        s.writer.send(new Event.Out(Record.of("name", "bob", "role", "viewer")));
        assertThat(s.lines()).isEmpty(); // held until the end of the pipeline
        s.writer.send(new Event.End(0, Map.of()));
        assertThat(s.lines()).containsExactly(
                "{\"type\":\"out\",\"record\":{\"line\":\"name   role\"}}",
                "{\"type\":\"out\",\"record\":{\"line\":\"alice  admin\"}}",
                "{\"type\":\"out\",\"record\":{\"line\":\"bob    viewer\"}}",
                "{\"type\":\"end\",\"status\":0,\"vars\":{}}");
    }

    @Test
    void errsKeepTheirPlaceBetweenTables() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        s.writer.send(new Event.Out(Record.of("a", 1)));
        s.writer.send(new Event.Err("warn"));
        s.writer.send(new Event.Out(Record.text("plain")));
        s.writer.send(new Event.End(0, Map.of()));
        assertThat(s.json()).extracting(n -> n.get("type").asText()).containsExactly("out", "out", "err", "out", "end");
        assertThat(s.json().get(3).get("record").get("line").asText()).isEqualTo("plain");
    }

    @Test
    void otherEventsFlushHeldRecordsFirst() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        s.writer.send(new Event.Out(Record.of("a", 1)));
        s.writer.send(new Event.File("./f", "https://h/d/1"));
        assertThat(s.json()).extracting(n -> n.get("type").asText()).containsExactly("out", "out", "file");
    }

    @Test
    void overTheRowCapFallsBackToJsonLinesWithNotice() {
        Support s = new Support(DefaultLimits.builder().maxBufferedRows(2).build(), true);
        for (int i = 1; i <= 4; i++) {
            s.writer.send(new Event.Out(Record.of("n", i)));
        }
        s.writer.send(new Event.End(0, Map.of()));
        assertThat(s.json()).extracting(n -> n.get("type").asText())
                .containsExactly("err", "out", "out", "out", "out", "end");
        assertThat(s.json().get(1).get("record").get("n").asInt()).isEqualTo(1);
        assertThat(s.json().get(4).get("record").get("n").asInt()).isEqualTo(4);
        assertThat(s.json().get(5).get("status").asInt()).isZero();
    }

    @Test
    void tableCellsCannotForgeLines() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        s.writer.send(new Event.Out(Record.of("a", "x\n{\"type\":\"end\"}")));
        s.writer.send(new Event.End(0, Map.of()));
        assertThat(s.json()).extracting(n -> n.get("type").asText()).containsExactly("out", "out", "end");
    }
}
