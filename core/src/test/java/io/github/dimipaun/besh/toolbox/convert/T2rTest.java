package io.github.dimipaun.besh.toolbox.convert;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class T2rTest {
    private static Fakes.Result t2r(List<String> argv, String... lines) {
        return Fakes.run(new T2r(), argv, List.of(), Map.of(), Fakes.text(lines));
    }

    @Test
    void csvHeaderNamesFields() {
        var r = t2r(List.of("--csv", "--header"), "name,age", "alice,31", "\"bob, jr\",40");
        assertThat(r.records).containsExactly(Record.of("name", "alice", "age", "31"),
                Record.of("name", "bob, jr", "age", "40"));
    }

    @Test
    void defaultSplitsOnWhitespace() {
        assertThat(t2r(List.of(), "a  b\tc").records).containsExactly(Record.of("f1", "a", "f2", "b", "f3", "c"));
    }

    @Test
    void delimiterAndFieldNames() {
        assertThat(t2r(List.of("-d", ":", "--fields", "user,uid"), "root:0:x").records)
                .containsExactly(Record.of("user", "root", "uid", "0", "f3", "x"));
    }

    @Test
    void jsonLinesBecomeRecords() {
        assertThat(t2r(List.of("--json"), "{\"a\":1}", "[{\"b\":2},{\"c\":3}]").records)
                .containsExactly(Record.of("a", 1), Record.of("b", 2), Record.of("c", 3));
    }

    @Test
    void patternUsesNamedGroups() {
        assertThat(t2r(List.of("--pattern", "(?P<k>\\w+)=(?P<v>\\d+)"), "x=1", "bad").records)
                .containsExactly(Record.of("k", "x", "v", "1"));
    }

    @Test
    void patternNoMatchFailsStatus() {
        var r = t2r(List.of("--pattern", "(\\d+)"), "zz");
        assertThat(r.status).isEqualTo(1);
        assertThat(r.errors).hasSize(1);
    }

    @Test
    void expiredDeadlineStopsRegex() {
        var r = Fakes.run(new T2r(), List.of("--pattern", "(a+)+b"), List.of(), Map.of(),
                Fakes.text("a".repeat(900)), Instant.now().minusSeconds(1));
        assertThat(r.status).isEqualTo(124);
        assertThat(r.errors).hasSize(1);
        assertThat(r.errors.get(0)).contains("deadline").doesNotContain("aaaa").doesNotContain("(a+)+b");
    }

    @Test
    void liveDeadlineStopsHugeLine() {
        long t0 = System.nanoTime();
        var r = Fakes.run(new T2r(), List.of("--pattern", "(?:[a-q]{1000}){3}z"), List.of(), Map.of(),
                Fakes.text("a".repeat(3_000_000)), Instant.now().plusMillis(200), () -> false, 3_000_000, 1_000_000L, 4_000_000L);
        assertThat(r.status).isEqualTo(124);
        assertThat(System.nanoTime() - t0).isLessThan(5_000_000_000L);
    }

    @Test
    void cancelledStops() {
        var r = Fakes.run(new T2r(), List.of("--pattern", "(a)"), List.of(), Map.of(), Fakes.text("a"),
                Instant.MAX, () -> true, 1000);
        assertThat(r.status).isEqualTo(124);
    }

    @Test
    void tooLongLineIsReportedAndSkipped() {
        var r = t2r(List.of("--pattern", "(a)"), "a".repeat(1001), "a");
        assertThat(r.status).isEqualTo(1);
        assertThat(r.records).containsExactly(Record.of("f1", "a"));
        assertThat(r.errors).hasSize(1);
    }

    @Test
    void tooComplexIsReportedWithoutEcho() throws Exception {
        var res = new Fakes.Result[1];
        var t = new Thread(null, () -> res[0] = Fakes.run(new T2r(), List.of("--pattern", "(?:a?){1000}".repeat(240) + "b"),
                List.of(), Map.of(), Fakes.text("aaaaaaaaaa")), "small", 256 * 1024);
        t.start();
        t.join();
        assertThat(res[0].status).isEqualTo(1);
        assertThat(res[0].errors).hasSize(1);
        assertThat(res[0].errors.get(0)).contains("too complex").doesNotContain("aaaaaaaa").doesNotContain("a?");
    }

    @Test
    void backreferenceAndLookaroundAreSyntaxErrors() {
        for (String p : List.of("(a)\\1", "(?=a)a", "a*+")) {
            var r = t2r(List.of("--pattern", p), "a");
            assertThat(r.status).as(p).isEqualTo(2);
            assertThat(r.errors).hasSize(1);
            assertThat(r.errors.get(0)).startsWith("t2r: bad pattern").doesNotContain(p);
        }
    }

    @Test
    void duplicateFieldNamesAreAnError() {
        var h = t2r(List.of("--csv", "--header"), "a,b,a", "1,2,3");
        assertThat(h.status).isEqualTo(2);
        assertThat(h.records).isEmpty();
        assertThat(t2r(List.of("--fields", "x,x"), "1 2").status).isEqualTo(2);
    }

    @Test
    void strayQuoteInUnquotedCellIsLiteral() {
        assertThat(t2r(List.of("--csv"), "ab\"c,d\"").records).containsExactly(Record.of("f1", "ab\"c", "f2", "d\""));
    }

    @Test
    void unterminatedQuoteIsReported() {
        var r = t2r(List.of("--csv"), "\"abc,d", "x,y");
        assertThat(r.status).isEqualTo(1);
        assertThat(r.records).containsExactly(Record.of("f1", "x", "f2", "y"));
    }

    @Test
    void badJsonSetsStatus1() {
        var r = t2r(List.of("--json"), "{nope", "{\"a\":1}");
        assertThat(r.status).isEqualTo(1);
        assertThat(r.records).containsExactly(Record.of("a", 1));
    }

    @Test
    void conflictingFormatsRefused() {
        assertThat(t2r(List.of("--csv", "--json"), "x").status).isEqualTo(2);
    }

    @Test
    void explicitNameCollidingWithGeneratedNameIsAnError() {
        assertThat(t2r(List.of("--pattern", "(?P<f2>a)(b)"), "ab").status).isEqualTo(2);
        assertThat(t2r(List.of("--fields", "f3"), "1 2 3").status).isEqualTo(2);
        var h = t2r(List.of("--header"), "f2", "1 2");
        assertThat(h.status).isEqualTo(2);
        assertThat(h.records).isEmpty();
    }

    @Test
    void badHeaderLineStopsInsteadOfPromotingData() {
        var p = t2r(List.of("--pattern", "(\\d+)", "--header"), "nope", "12");
        assertThat(p.status).isEqualTo(2);
        assertThat(p.records).isEmpty();
        var c = t2r(List.of("--csv", "--header"), "\"a,b", "1,2");
        assertThat(c.status).isEqualTo(2);
        assertThat(c.records).isEmpty();
    }

    @Test
    void headerWithFieldsRefused() {
        assertThat(t2r(List.of("--header", "--fields", "a"), "x").status).isEqualTo(2);
    }

    @Test
    void trailingJsonIsAnError() {
        var r = t2r(List.of("--json"), "{\"a\":1} {\"b\":2}");
        assertThat(r.status).isEqualTo(1);
        assertThat(r.records).isEmpty();
    }

    @Test
    void badPatternMessageNamesTheLimit() {
        assertThat(t2r(List.of("--pattern", "("), "x").errors.get(0)).contains("4096");
    }

    @Test
    void lineOverTheBoundIsReportedAndSkipped() {
        for (var mode : List.of("--json", "--csv")) {
            var r = Fakes.runBounded(new T2r(), List.of(mode), Map.of(), Fakes.text("{\"a\":\"" + "x".repeat(80) + "\"}", "{\"a\":1}"), 64);
            assertThat(r.status).as(mode).isEqualTo(1);
            assertThat(r.errors).as(mode).containsExactly("t2r: line exceeds the size limit");
            assertThat(r.records).as(mode).hasSize(1);
        }
    }

    @Test
    void oversizeHeaderStopsWithStatus2() {
        for (var mode : List.of("--csv", "--pattern")) {
            var argv = mode.equals("--csv") ? List.of(mode, "--header") : List.of(mode, "(a)", "--header");
            var r = Fakes.runBounded(new T2r(), argv, Map.of(), Fakes.text("a".repeat(20), "a"), 10);
            assertThat(r.status).as(mode).isEqualTo(2);
            assertThat(r.errors).as(mode).containsExactly("t2r: line exceeds the size limit");
            assertThat(r.records).as(mode).isEmpty();
        }
    }

    @Test
    void oversizeLineSkippedInPatternAndWhitespaceModes() {
        for (var argv : List.of(List.of("--pattern", "(a+)"), List.<String>of())) {
            var r = Fakes.runBounded(new T2r(), argv, Map.of(), Fakes.text("a".repeat(20), "a"), 10);
            assertThat(r.status).as(argv.toString()).isEqualTo(1);
            assertThat(r.errors).as(argv.toString()).containsExactly("t2r: line exceeds the size limit");
            assertThat(r.records).as(argv.toString()).containsExactly(Record.of("f1", "a"));
        }
    }

    @Test
    void jsonTokenBoundIsReportedAndSkipped() {
        String many = "[" + "{},".repeat(29) + "{}]"; // 61 chars, 62 tokens; maxVar 160 allows 10 tokens
        var r = Fakes.runBounded(new T2r(), List.of("--json"), Map.of(), Fakes.text(many, "{\"a\":1}"), 160);
        assertThat(r.status).isEqualTo(1);
        assertThat(r.errors).hasSize(1);
        assertThat(r.errors.get(0)).startsWith("t2r: ").doesNotContain("{}");
        assertThat(r.records).containsExactly(Record.of("a", 1));
    }

    @Test
    void inputLinesEndAtCrLfAndLoneCrToo() {
        assertThat(t2r(List.of(), "a b\r\nc d\re f").records).containsExactly(Record.of("f1", "a", "f2", "b"),
                Record.of("f1", "c", "f2", "d"), Record.of("f1", "e", "f2", "f"));
        assertThat(t2r(List.of("-d", ","), "x,y\r").records).containsExactly(Record.of("f1", "x", "f2", "y"));
    }

    @Test
    void csvKeepsQuotedLineBreaksSoR2tOutputRoundTrips() {
        var r = t2r(List.of("--csv", "--header"), "a,b", "\"x\ry\",1", "\"p\nq\",2", "\"m\r\nn\",3");
        assertThat(r.errors).isEmpty();
        assertThat(r.records).containsExactly(Record.of("a", "x\ry", "b", "1"), Record.of("a", "p\nq", "b", "2"),
                Record.of("a", "m\r\nn", "b", "3"));
    }

    @Test
    void csvStripsATrailingLineEndFromTheRow() {
        assertThat(t2r(List.of("--csv"), "x,y\r\n").records).containsExactly(Record.of("f1", "x", "f2", "y"));
    }

    @Test
    void csvSplitsUnquotedLineEndsInsideOnePiece() {
        assertThat(t2r(List.of("--csv"), "a,b\r\nc,d").records).containsExactly(Record.of("f1", "a", "f2", "b"), Record.of("f1", "c", "f2", "d"));
        assertThat(t2r(List.of("--csv", "--header"), "a,b\r\nc,d").records).containsExactly(Record.of("a", "c", "b", "d"));
        assertThat(t2r(List.of("--csv"), "a,b\rc,d").records).containsExactly(Record.of("f1", "a", "f2", "b"), Record.of("f1", "c", "f2", "d"));
        assertThat(t2r(List.of("--csv"), "\"x\ny\",1\r\nz,2").records)
                .containsExactly(Record.of("f1", "x\ny", "f2", "1"), Record.of("f1", "z", "f2", "2"));
        // a quote opens only at a cell start: mid-cell it is literal, so the CRLF after it is a row end
        assertThat(t2r(List.of("--csv"), "ab\"c\r\nd").records).containsExactly(Record.of("f1", "ab\"c"), Record.of("f1", "d"));
        // "" is an escape inside quotes: the quoted cell runs on across the line break
        assertThat(t2r(List.of("--csv"), "\"x\"\"y\r\nz\",1").records)
                .containsExactly(Record.of("f1", "x\"y\r\nz", "f2", "1"));
    }

    @Test
    void csvUnterminatedQuoteStaysOnePieceAndIsReported() {
        var r = t2r(List.of("--csv"), "ok,1\n\"a,b\r\nc,d");
        assertThat(r.records).containsExactly(Record.of("f1", "ok", "f2", "1"));
        assertThat(r.errors).containsExactly("t2r: unterminated quote in CSV line");
    }
}
