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
    @Timeout(60)
    void nestedTooDeepForTheCodecFallsBackInsteadOfBeingHeld() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        Object deep = java.util.List.of("x".repeat(60_000));
        for (int i = 0; i < 40; i++) {
            deep = java.util.List.of(deep);
        }
        s.writer.send(new Event.Out(Record.of("a", deep, "b", 1)));
        for (int i = 0; i < 9_000; i++) {
            s.writer.send(new Event.Out(Record.of("a", "", "b", 1)));
        }
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isTrue();
        assertThat(count(s, "err")).isEqualTo(1);
        assertThat(s.json().get(0).get("message").asText()).isEqualTo("a record could not be serialized");
        assertThat(count(s, "out")).isEqualTo(9_001); // the small rows still render as one table
        assertThat(s.bytes.size()).isLessThanOrEqualTo(10 * 1024 * 1024);
    }

    @Test
    @Timeout(60)
    void nanWithAHugeSiblingStaysWithinBudget() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        s.writer.send(new Event.Out(Record.of("a", java.util.List.of(Double.NaN, "x".repeat(60_000)), "b", 1)));
        for (int i = 0; i < 9_000; i++) {
            s.writer.send(new Event.Out(Record.of("a", "", "b", 1)));
        }
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isTrue();
        assertThat(count(s, "err")).isEqualTo(1);
        assertThat(count(s, "end")).isEqualTo(1);
        assertThat(s.bytes.size()).isLessThanOrEqualTo(10 * 1024 * 1024);
    }

    @Test
    @Timeout(60)
    void nestedRecordsAreMeasuredAsTheTableRendersThem() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        for (int i = 0; i < 400; i++) {
            s.writer.send(new Event.Out(Record.of("a", java.util.Collections.nCopies(2000, Record.of()), "b", "1")));
        }
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isTrue();
        assertRawFallback(s, 400);
    }

    @Test
    @Timeout(60)
    void everyTextRecordStartsANewTableWithItsOwnHeader() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        for (int i = 0; i < 4_000; i++) {
            s.writer.send(new Event.Out(Record.of("a", "x".repeat(150), "b", "1")));
            s.writer.send(new Event.Out(Record.text("t")));
        }
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isTrue();
        assertThat(count(s, "err")).isEqualTo(1);
        assertThat(s.bytes.size()).isLessThanOrEqualTo(10 * 1024 * 1024);
    }

    @Test
    @Timeout(60)
    void surrogatePairsAreCountedWithTheirPadding() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        s.writer.send(new Event.Out(Record.of("a", "x".repeat(1000))));
        for (int i = 0; i < 2_000; i++) {
            s.writer.send(new Event.Out(Record.of("a", "\uD83D\uDE00".repeat(500))));
        }
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isTrue();
        assertThat(count(s, "err")).isEqualTo(1);
        assertThat(s.bytes.size()).isLessThanOrEqualTo(10 * 1024 * 1024);
    }

    @Test
    void moreThan256OneCharColumnsFallBack() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        var f = new java.util.LinkedHashMap<String, Object>();
        for (int i = 0; i < 257; i++) {
            f.put(String.valueOf((char) (0x4e00 + i)), 1);
        }
        s.writer.send(new Event.Out(record(f)));
        s.writer.send(new Event.End(0, Map.of()));
        assertRawFallback(s, 1);
    }

    @Test
    void renderEstimateBoundary() {
        // budget = 100_000; per table row: 152 chars * 8 + 2 cells * 64 = 1344 bytes, (rows + 1) of them
        for (int rows : new int[] {73, 74}) {
            Support s = new Support(DefaultLimits.builder().maxOutputBytes(100_000 + 65_536).build(), true);
            for (int i = 0; i < rows; i++) {
                s.writer.send(new Event.Out(Record.of("a", "x".repeat(100))));
            }
            s.writer.send(new Event.End(0, Map.of()));
            if (rows == 73) {
                assertThat(count(s, "err")).isZero();
                assertThat(count(s, "out")).isEqualTo(rows + 1);
            } else {
                assertRawFallback(s, rows);
            }
        }
    }

    @Test
    void renderEstimateBoundaryWith256OneCharColumns() {
        // budget 100_000; per row: 896 chars * 8 + 257 cells * 64 = 23_616 bytes, (rows + 1) of them
        for (int rows : new int[] {3, 4}) {
            Support s = new Support(DefaultLimits.builder().maxOutputBytes(100_000 + 65_536).build(), true);
            var f = new java.util.LinkedHashMap<String, Object>();
            for (int i = 0; i < 256; i++) {
                f.put(String.valueOf((char) (0x4e00 + i)), 1);
            }
            for (int i = 0; i < rows; i++) {
                s.writer.send(new Event.Out(record(f)));
            }
            s.writer.send(new Event.End(0, Map.of()));
            if (rows == 3) {
                assertThat(count(s, "err")).isZero();
                assertThat(count(s, "out")).isEqualTo(rows + 1);
            } else {
                assertRawFallback(s, rows);
            }
        }
    }

    @Test
    void columnWidthsResetAfterAFileEvent() {
        Support s = new Support(DefaultLimits.builder().build(), true);
        s.writer.send(new Event.Out(Record.of("a", "x".repeat(5000))));
        s.writer.send(new Event.File("./f", "https://h/d/1")); // flushes the wide table
        s.writer.send(new Event.Out(Record.of("a", "y".repeat(100))));
        long estimate = s.writer.estimateBytes();
        assertThat(estimate).isGreaterThanOrEqualTo(100 * NdjsonEventWriter.BYTES_PER_TABLE_CHAR); // not under-counted
        assertThat(estimate).isLessThan(10_000); // and not inflated by the first table
        assertThat(s.writer.rendering()).isTrue();
        s.writer.send(new Event.End(0, Map.of()));
        assertThat(count(s, "err")).isZero();
        assertThat(s.json().getLast().get("type").asText()).isEqualTo("end");
        assertThat(s.json().get(s.json().size() - 2).get("record").get("line").asText()).startsWith("yyy");
    }

    @Test
    void renderEstimateBoundaryWithTwoColumns() {
        // budget 100_000; per row: 229 chars * 8 + 3 cells * 64 = 2024 bytes, (rows + 1) of them
        for (int rows : new int[] {48, 49}) {
            Support s = new Support(DefaultLimits.builder().maxOutputBytes(100_000 + 65_536).build(), true);
            for (int i = 0; i < rows; i++) {
                s.writer.send(new Event.Out(Record.of("a", "x".repeat(100), "b", "y".repeat(50))));
            }
            s.writer.send(new Event.End(0, Map.of()));
            if (rows == 48) {
                assertThat(count(s, "err")).isZero();
                assertThat(count(s, "out")).isEqualTo(rows + 1);
            } else {
                assertRawFallback(s, rows);
            }
        }
    }

    @Test
    void estimateIsAnUpperBoundOnTheRenderedChars() {
        var rnd = new java.util.Random(20260615L);
        String[] atoms = {"a", "", "plain text", "tab\there", "nl\nx", "\u001b[31m", "\u0085c1", "l\u2028s", "\u4e2d\u6587",
                "e\u0301", "\uD83D\uDE00\uD83D\uDE01", "\uD83D\uDE00".repeat(20), "x".repeat(40)};
        int rendered = 0;
        for (int round = 0; round < 2_000; round++) {
            Support s = new Support(DefaultLimits.builder().build(), true);
            java.util.List<java.util.List<Record>> runs = new java.util.ArrayList<>();
            runs.add(new java.util.ArrayList<>());
            int n = 1 + rnd.nextInt(12);
            for (int i = 0; i < n; i++) {
                int kind = rnd.nextInt(10);
                if (kind == 0) {
                    s.writer.send(new Event.Err("e"));
                    runs.add(new java.util.ArrayList<>());
                    continue;
                }
                Record r;
                if (kind == 1) {
                    r = Record.text(atoms[rnd.nextInt(atoms.length)].replace('\n', ' ').replace('\u2028', ' '));
                } else {
                    var f = new java.util.LinkedHashMap<String, Object>();
                    for (int c = rnd.nextInt(4); c >= 0; c--) {
                        f.put(rnd.nextInt(3) == 0 ? atoms[rnd.nextInt(atoms.length)] + c : "k" + rnd.nextInt(5), value(rnd, atoms, 0));
                    }
                    r = record(f);
                }
                s.writer.send(new Event.Out(r));
                if (r.fields().values().stream().anyMatch(v -> String.valueOf(v).contains("NaN"))) {
                    runs.clear(); // the codec refuses it: the writer renders what it held and starts over
                    runs.add(new java.util.ArrayList<>());
                } else {
                    runs.getLast().add(r);
                }
            }
            if (!s.writer.rendering()) {
                continue;
            }
            long estimate = s.writer.estimateBytes();
            long actual = 0;
            for (var run : runs) {
                actual += new io.github.dimipaun.besh.render.TableRenderer().render(run).length();
            }
            assertThat(estimate).as("round %d", round).isGreaterThanOrEqualTo(actual * NdjsonEventWriter.BYTES_PER_TABLE_CHAR);
            rendered++;
        }
        assertThat(rendered).isGreaterThan(1_000);
    }

    private static Record record(java.util.Map<String, Object> f) {
        Object[] kv = new Object[f.size() * 2];
        int i = 0;
        for (var e : f.entrySet()) {
            kv[i++] = e.getKey();
            kv[i++] = e.getValue();
        }
        return Record.of(kv);
    }

    private static Object value(java.util.Random rnd, String[] atoms, int depth) {
        int k = rnd.nextInt(depth > 2 ? 4 : 8);
        return switch (k) {
            case 0 -> rnd.nextInt(1000);
            case 1 -> Double.NaN;
            case 2 -> null;
            case 3 -> atoms[rnd.nextInt(atoms.length)];
            case 4 -> java.util.Arrays.asList(value(rnd, atoms, depth + 1), value(rnd, atoms, depth + 1));
            case 5 -> java.util.Map.of("m", atoms[rnd.nextInt(atoms.length)]);
            case 6 -> Record.of("r", atoms[rnd.nextInt(atoms.length)]);
            default -> java.util.Collections.nCopies(rnd.nextInt(5), Record.of());
        };
    }
}
