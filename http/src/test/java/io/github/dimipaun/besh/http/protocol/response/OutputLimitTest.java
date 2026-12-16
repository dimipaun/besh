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

    private static final String NOTICE = "{\"type\":\"err\",\"message\":\"end variables exceed the output limit\"}";

    @Test
    void oversizeVarsWriteOneNoticeAndNoEnd() {
        Support s = limited(300);
        java.util.concurrent.atomic.AtomicInteger cancels = new java.util.concurrent.atomic.AtomicInteger();
        s.writer.onCancel(cancels::incrementAndGet);
        assertThat(s.writer.send(new Event.End(0, Map.of("big", "y".repeat(1000))))).isFalse();
        assertThat(s.lines()).containsExactly(NOTICE);
        assertThat(s.bytes.size()).isLessThanOrEqualTo(300);
        assertThat(s.writer.cancelled()).isFalse();
        assertThat(cancels).hasValue(0);
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isFalse();
        assertThat(s.writer.send(new Event.Ping())).isFalse();
        s.writer.close();
        s.writer.close();
        assertThat(s.lines()).containsExactly(NOTICE);
    }

    private static int endSize(String pad) {
        Support ref = limited(100_000);
        ref.writer.send(new Event.End(0, Map.of("v", pad)));
        return ref.bytes.size();
    }

    @Test
    void varsThatExactlyFillTheLimitAreWrittenNormally() {
        int pad = 1000 - endSize("");
        Support s = limited(1000);
        assertThat(s.writer.send(new Event.End(0, Map.of("v", "y".repeat(pad))))).isTrue();
        assertThat(s.bytes.size()).isEqualTo(1000);
        assertThat(s.json()).extracting(n -> n.get("type").asText()).containsExactly("end");
    }

    @Test
    void varsOneByteOverTheLimitWriteTheNoticeInstead() {
        int pad = 1000 - endSize("") + 1;
        Support s = limited(1000);
        assertThat(s.writer.send(new Event.End(0, Map.of("v", "y".repeat(pad))))).isFalse();
        assertThat(s.lines()).containsExactly(NOTICE);
    }

    @Test
    void varsThatFitOnlyInTheReserveAreStillWritten() {
        Support s = limited(1000); // budget 500, reserve 500
        for (int i = 0; i < 4; i++) {
            s.writer.send(new Event.Out(Record.of("p", "x".repeat(60))));
        }
        int used = s.bytes.size();
        int pad = 1000 - used - endSize("");
        assertThat(pad).isPositive();
        assertThat(s.writer.send(new Event.End(0, Map.of("v", "y".repeat(pad))))).isTrue();
        assertThat(s.bytes.size()).isEqualTo(1000);
        assertThat(s.json().getLast().get("type").asText()).isEqualTo("end");
    }

    @Test
    void varsTooBigAfterOutputsKeepEarlierLinesAndAddTheNotice() {
        Support s = limited(1000);
        s.writer.send(new Event.Out(Record.of("p", "x".repeat(60))));
        s.writer.send(new Event.End(0, Map.of("v", "y".repeat(2000))));
        assertThat(s.json()).extracting(n -> n.get("type").asText()).containsExactly("out", "err");
        assertThat(s.bytes.size()).isLessThanOrEqualTo(1000);
    }

    @Test
    void oneNoticeOnly() {
        Support s = limited(300);
        for (int i = 0; i < 20; i++) {
            s.writer.send(new Event.Out(Record.of("pad", "x".repeat(60))));
        }
        assertThat(s.json().stream().filter(n -> n.get("type").asText().equals("err"))).hasSize(1);
    }

    @Test
    void limitsBelowTwiceTheLongerNoticeAreRefusedAtConstruction() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> limited(129)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theMinimumLimitStillHoldsTheOutputLimitNotice() {
        Support s = limited(130);
        assertThat(s.writer.send(new Event.Out(Record.of("pad", "x".repeat(80))))).isFalse();
        assertThat(s.bytes.size()).isLessThanOrEqualTo(130);
        assertThat(s.lines()).containsExactly("{\"type\":\"err\",\"message\":\"output limit exceeded\"}");
    }

    @Test
    void theMinimumLimitStillHoldsTheRefusedEndNotice() { // the notice is 65 bytes: 98 could drop it
        Support s = limited(130);
        assertThat(s.writer.send(new Event.Out(Record.of("a", "x")))).isTrue();
        assertThat(s.writer.endRefused()).isFalse();
        assertThat(s.lines()).containsExactly("{\"type\":\"out\",\"record\":{\"a\":\"x\"}}", NOTICE);
    }

    /** fitsTable's memory estimate always trips first, so the cap in emitRun is reached only by calling it directly. */
    @Test
    void renderedRowsAreCappedByTheOutputBudget() throws Exception {
        Support s = new Support(DefaultLimits.builder().maxOutputBytes(200).build(), true); // budget 100
        var emitRun = NdjsonEventWriter.class.getDeclaredMethod("emitRun", java.util.List.class);
        emitRun.setAccessible(true);
        var run = new java.util.ArrayList<Record>();
        for (int i = 0; i < 5; i++) {
            run.add(Record.of("a", "x"));
        }
        assertThat(emitRun.invoke(s.writer, run)).isEqualTo(false);
        assertThat(s.lines().getLast()).isEqualTo("{\"type\":\"err\",\"message\":\"output limit exceeded\"}");
        assertThat(s.bytes.size()).isLessThanOrEqualTo(200);
    }
}
