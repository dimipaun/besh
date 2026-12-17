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

    private static void assertRejected(String json, String msg) {
        assertThatThrownBy(() -> RecordJson.fromJson(json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(msg);
    }

    @Test
    void errorMessagesNameTheProblem() {
        assertRejected("{\"a\":", "invalid JSON");
        assertRejected("[1]", "expected a JSON object");
    }

    @Test
    void nonFiniteDoublesAreRejected() {
        for (double d : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThatThrownBy(() -> RecordJson.toJson(Record.of("x", d)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("non-finite");
        }
        assertThatThrownBy(() -> RecordJson.toJson(Record.of("x", List.of(Map.of("y", Float.NaN)))))
                .isInstanceOf(IllegalArgumentException.class);
        assertRejected("{\"x\":1E400}", "non-finite");
    }

    @Test
    void duplicateKeysAreRejected() {
        assertRejected("{\"a\":1,\"a\":2}", "invalid JSON");
        assertRejected("{\"o\":{\"b\":1,\"b\":2}}", "invalid JSON");
    }

    @Test
    void depthBound() {
        RecordJson c = RecordJson.bounded(3, 1000, 10);
        assertThat(c.read("{\"a\":{\"b\":1}}").fields()).containsKey("a");
        assertThatThrownBy(() -> c.read("{\"a\":{\"b\":{\"c\":{\"d\":1}}}}"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void lineBoundStopsReadingWithoutMaterialisingTheLine() {
        RecordJson c = RecordJson.bounded(10, 20, 10);
        assertThatThrownBy(() -> c.read(new StringReader("{\"a\":\"" + "x".repeat(100_000) + "\"}\n")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line exceeds");
        assertThatThrownBy(() -> c.read("{\"a\":\"" + "x".repeat(30) + "\"}"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void recordBound() throws IOException {
        RecordJson c = RecordJson.bounded(10, 100, 2);
        assertThat(c.read(new StringReader("{\"a\":1}\n\n{\"a\":2}\n"))).hasSize(2);
        assertThatThrownBy(() -> c.read(new StringReader("{\"a\":1}\n{\"a\":2}\n{\"a\":3}\n")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too many records");
    }

    @Test
    void textFlagIsLostOnRead() throws IOException {
        Record back = RecordJson.readNdjson(new StringReader("{\"line\":\"hi\"}\n")).get(0);
        assertThat(back.isText()).isFalse();
        assertThat(back.fields()).containsOnlyKeys("line");
    }

    @Test
    void decimalsReadAsDoubleAndNegativeZeroSurvives() {
        Record back = RecordJson.fromJson("{\"d\":1.5,\"z\":-0}");
        assertThat(back.fields().get("d")).isEqualTo(1.5d);
        assertThat(back.fields().get("z")).isEqualTo(0);
        assertThat(RecordJson.toJson(Record.of("z", -0.0d))).isEqualTo("{\"z\":-0.0}");
    }

    @Test
    void crlfLinesRead() throws IOException {
        List<Record> rs = RecordJson.readNdjson(new StringReader("{\"a\":1}\r\n\r\n{\"a\":2}\r\n"));
        assertThat(rs).hasSize(2);
        assertThat(rs.get(1).fields().get("a")).isEqualTo(2);
    }

    @Test
    void aLoneCrEndsALineToo() throws IOException {
        List<Record> rs = RecordJson.readNdjson(new StringReader("{\"a\":1}\r{\"a\":2}\n\r{\"a\":3}"));
        assertThat(rs).hasSize(3);
        assertThat(rs.get(2).fields().get("a")).isEqualTo(3);
    }

    @Test
    void nestedRecordsSerialiseAsFields() {
        assertThat(RecordJson.toJson(Record.of("a", Record.of("b", 1)))).isEqualTo("{\"a\":{\"b\":1}}");
        assertThat(RecordJson.toJson(Record.of("a", Record.text("hi")))).isEqualTo("{\"a\":{\"line\":\"hi\"}}");
        assertThat(RecordJson.toJson(Record.of("a", List.of(Record.of("b", 1))))).isEqualTo("{\"a\":[{\"b\":1}]}");
        assertThat(RecordJson.toJson(Record.of("a", Map.of("m", Record.of("b", 1))))).isEqualTo("{\"a\":{\"m\":{\"b\":1}}}");
    }

    @Test
    void nestedRecordsReadBackAsMaps() {
        Record back = RecordJson.fromJson(RecordJson.toJson(Record.of("a", Record.of("b", 1))));
        assertThat(back.fields().get("a")).isEqualTo(Map.of("b", 1));
        assertThat(RecordJson.toJson(back)).isEqualTo("{\"a\":{\"b\":1}}");
    }

    @Test
    void tooDeepFailsCleanly() {
        Object deep = 1;
        for (int i = 0; i < 100_000; i++) deep = Map.of("k", deep);
        Record r = Record.of("a", deep);
        assertThatThrownBy(() -> RecordJson.toJson(r)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RecordJson.bounded(3, 1000, 10).write(Record.of("a", Record.of("b", Record.of("c", Record.of("d", 1))))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nesting");
    }

    @Test
    void cyclicListFailsCleanly() {
        List<Object> l = new java.util.ArrayList<>();
        l.add(l);
        assertThatThrownBy(() -> RecordJson.toJson(Record.of("a", l))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nonFiniteInNestedRecordRejected() {
        assertThatThrownBy(() -> RecordJson.toJson(Record.of("a", Record.of("b", Double.NaN))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("non-finite");
        assertThatThrownBy(() -> RecordJson.toJson(Record.of("a", List.of(Record.of("b", Double.POSITIVE_INFINITY)))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("non-finite");
    }

    @Test
    void nestedRecordCountsAsOneLevel() {
        RecordJson b3 = RecordJson.bounded(3, 1000, 10);
        assertThat(b3.write(Record.of("a", Record.of("b", Record.of("c", 1))))).isEqualTo("{\"a\":{\"b\":{\"c\":1}}}");
        assertThatThrownBy(() -> b3.write(Record.of("a", Record.of("b", Record.of("c", Record.of("d", 1))))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nesting");
        Object chain = 1;
        for (int i = 0; i < 599; i++) chain = Record.of("k", chain);
        Record deep = Record.of("k", chain);
        assertThat(RecordJson.toJson(deep)).startsWith("{\"k\":{\"k\":");
    }

    @Test
    void cycleThroughRecordFieldFailsCleanly() {
        Map<String, Object> m = new java.util.HashMap<>();
        m.put("r", Record.of("x", m));
        assertThatThrownBy(() -> RecordJson.toJson(Record.of("a", m))).isInstanceOf(IllegalArgumentException.class);
    }

    /** Runs on a 64 KiB stack so a recursive walk overflows on any JDK; the refusal must not depend on stack size. */
    private static Throwable onTinyStack(Runnable r) throws InterruptedException {
        Throwable[] out = new Throwable[1];
        Thread t = new Thread(null, () -> {
            try {
                r.run();
            } catch (Throwable e) {
                out[0] = e;
            }
        }, "tiny", 64 * 1024);
        t.start();
        t.join();
        return out[0];
    }

    @Test
    void cycleIsRefusedWithoutRecursionOnATinyStack() throws Exception {
        Map<String, Object> a = new java.util.HashMap<>();
        Map<String, Object> b = new java.util.HashMap<>();
        a.put("b", b);
        b.put("r", Record.of("a", a));
        assertThat(onTinyStack(() -> RecordJson.toJson(Record.of("k", a))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("cycle");
    }

    @Test
    void deepChainIsRefusedWithoutRecursionOnATinyStack() throws Exception {
        Object chain = 1;
        for (int i = 0; i < 5000; i++) chain = List.of(chain);
        Object deep = chain;
        assertThat(onTinyStack(() -> RecordJson.toJson(Record.of("k", deep))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nesting");
    }

    @Test
    void writeStackOverflowBackstopRefusesCleanly() throws Exception {
        Object chain = 1;
        for (int i = 0; i < 50_000; i++) chain = List.of(chain);
        Object deep = chain;
        var wide = RecordJson.bounded(1_000_000, 1 << 20, 10); // depth bound out of reach, so only the backstop can answer
        assertThat(onTinyStack(() -> wide.write(Record.of("k", deep))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nesting too deep");
    }

    @Test
    void sharedSubstructureIsNotACycle() {
        List<Object> shared = List.of(1);
        assertThat(RecordJson.toJson(Record.of("a", shared, "b", List.of(shared, shared)))).isEqualTo("{\"a\":[1],\"b\":[[1],[1]]}");
    }
}
