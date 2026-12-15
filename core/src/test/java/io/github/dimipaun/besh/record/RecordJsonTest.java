package io.github.dimipaun.besh.record;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Record;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RecordJsonTest {

    @Test
    void roundTripsNestedRecordInOrder() {
        Record r = Record.of("z", 1, "a", List.of(1, "x", Map.of("k", true)), "n", null, "o", Map.of("q", 2L));
        String json = RecordJson.toJson(r);
        assertThat(json).isEqualTo("{\"z\":1,\"a\":[1,\"x\",{\"k\":true}],\"n\":null,\"o\":{\"q\":2}}");
        Record back = RecordJson.fromJson(json);
        assertThat(back.fields().keySet()).containsExactly("z", "a", "n", "o");
        assertThat(RecordJson.toJson(back)).isEqualTo(json);
    }

    @Test
    void integersDoNotDrift() {
        Record back = RecordJson.fromJson("{\"big\":9007199254740993,\"huge\":123456789012345678901234567890,\"i\":7}");
        assertThat(back.fields().get("big")).isEqualTo(9007199254740993L);
        assertThat(back.fields().get("huge")).isEqualTo(new java.math.BigInteger("123456789012345678901234567890"));
        assertThat(back.fields().get("i")).isEqualTo(7);
        assertThat(RecordJson.toJson(back)).contains("9007199254740993").contains("123456789012345678901234567890");
    }

    @Test
    void unicodeSurvives() {
        Record r = Record.of("s", "héllo 世界 😀 \"q\"\n");
        assertThat(RecordJson.fromJson(RecordJson.toJson(r)).fields()).isEqualTo(r.fields());
    }

    @Test
    void textRecordRendersAsLineObject() {
        assertThat(RecordJson.toJson(Record.text("a \"b\""))).isEqualTo("{\"line\":\"a \\\"b\\\"\"}");
    }

    @Test
    void ndjsonWritesOneLinePerRecordAndReadsBack() throws IOException {
        StringWriter w = new StringWriter();
        RecordJson.writeNdjson(w, List.of(Record.of("a", 1), Record.text("x\ny")));
        assertThat(w.toString()).isEqualTo("{\"a\":1}\n{\"line\":\"x\\ny\"}\n");
        List<Record> rs = RecordJson.readNdjson(new StringReader(w + "\n"));
        assertThat(rs).hasSize(2);
        assertThat(rs.get(1).line()).isEqualTo("x\ny");
    }

    @Test
    void rejectsNonObjectsAndBadJson() {
        for (String bad : Arrays.asList("[1]", "3", "{\"a\":", "", "{\"a\":1} x")) {
            assertThatThrownBy(() -> RecordJson.fromJson(bad)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
