package io.github.dimipaun.besh.http.protocol.response;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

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

    @Test
    void manyHeldErrsAreBoundedByTheOutputLimit() {
        Support s = new Support(DefaultLimits.builder().maxOutputBytes(1000).build(), true);
        boolean stopped = false;
        for (int i = 0; i < 100_000 && !stopped; i++) {
            stopped = !s.writer.send(new Event.Err("e".repeat(100)));
        }
        assertThat(stopped).as("held errs must not grow without bound").isTrue();
        assertThat(s.writer.cancelled()).isTrue();
        assertThat(s.bytes.size()).isLessThanOrEqualTo(1000);
    }

    @Test
    void fewHugeHeldRowsAreBoundedByTheOutputLimit() {
        Support s = new Support(DefaultLimits.builder().maxOutputBytes(1000).build(), true);
        boolean stopped = false;
        for (int i = 0; i < 10 && !stopped; i++) {
            stopped = !s.writer.send(new Event.Out(Record.of("pad", "x".repeat(400))));
        }
        assertThat(stopped).isTrue();
        assertThat(s.writer.cancelled()).isTrue();
        assertThat(s.bytes.size()).isLessThanOrEqualTo(1000);
    }

    @Test
    void unserializableRecordInTextModeStillEndsOnce() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        Object deep = "leaf";
        for (int i = 0; i < 3000; i++) {
            deep = java.util.List.of(deep);
        }
        s.writer.send(new Event.Out(Record.of("k", deep)));
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isTrue();
        var all = s.json();
        assertThat(all).extracting(n -> n.get("type").asText()).containsExactly("err", "end");
        assertThat(all.get(0).get("message").asText()).isEqualTo("a record could not be serialized");
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isFalse();
        assertThat(s.lines()).hasSize(2);
    }

    private static long count(Support s, String type) {
        return s.json().stream().filter(n -> type.equals(n.get("type").asText())).count();
    }

    private void assertRawFallback(Support s, int rows) {
        assertThat(count(s, "err")).isEqualTo(1);
        assertThat(count(s, "out")).isEqualTo(rows);
        assertThat(count(s, "end")).isEqualTo(1);
        assertThat(s.json().get(0).get("type").asText()).isEqualTo("err");
        assertThat(s.json().get(rows + 1).get("type").asText()).isEqualTo("end");
    }

    @Test
    @Timeout(60)
    void oneWideCellWithManyRowsDoesNotBuildThePaddedTable() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        s.writer.send(new Event.Out(Record.of("a", "x".repeat(60_000), "b", 1)));
        for (int i = 0; i < 9_000; i++) {
            s.writer.send(new Event.Out(Record.of("a", "", "b", 1)));
        }
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isTrue();
        assertRawFallback(s, 9_001);
        assertThat(s.bytes.size()).isLessThanOrEqualTo(10 * 1024 * 1024);
    }

    @Test
    @Timeout(60)
    void manyDistinctKeysFallBackWithoutBuildingTheTable() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        for (int i = 0; i < 9_000; i++) {
            s.writer.send(new Event.Out(Record.of("k" + i, 1)));
        }
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isTrue();
        assertRawFallback(s, 9_000);
        assertThat(s.bytes.size()).isLessThanOrEqualTo(10 * 1024 * 1024);
    }

    @Test
    void aTableThatFitsStillRenders() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        for (int i = 0; i < 200; i++) {
            s.writer.send(new Event.Out(Record.of("a", "x".repeat(50), "b", i)));
        }
        s.writer.send(new Event.End(0, Map.of()));
        assertThat(count(s, "err")).isZero();
        assertThat(s.json().get(0).get("record").get("line").asText()).startsWith("a ");
        assertThat(count(s, "out")).isEqualTo(201); // header + rows
    }

    @Test
    void renderEstimateBoundary() {
        // budget = 100_000; estimate = 4 bytes * (rows + 1) * (100 + 1) = 404 * (rows + 1)
        for (int rows : new int[] {246, 247}) {
            Support s = new Support(DefaultLimits.builder().maxOutputBytes(100_000 + 65_536).build(), true);
            for (int i = 0; i < rows; i++) {
                s.writer.send(new Event.Out(Record.of("a", "x".repeat(100))));
            }
            s.writer.send(new Event.End(0, Map.of()));
            if (rows == 246) {
                assertThat(count(s, "err")).isZero();
                assertThat(count(s, "out")).isEqualTo(rows + 1);
            } else {
                assertRawFallback(s, rows);
            }
        }
    }
}
