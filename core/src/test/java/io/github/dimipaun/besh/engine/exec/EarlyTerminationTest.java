package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

@Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
class EarlyTerminationTest {
    @Test
    void endlessProducerStopsAfterHead() {
        AtomicInteger sent = new AtomicInteger();
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(
                List.of(stage(endless(sent, 0)), stage(head(1))), out, false);
        assertThat(status).isZero();
        assertThat(out.events).containsExactly("R:n1");
        assertThat(sent.get()).isLessThan(1000);
    }

    @Test
    void stopsThroughAMiddleStage() {
        AtomicInteger sent = new AtomicInteger();
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(
                List.of(stage(endless(sent, 0)), stage(cat(0)), stage(head(3))), out, true);
        assertThat(status).isZero();
        assertThat(out.events).containsExactly("R:n1", "R:n2", "R:n3");
    }

    @Test
    void emitReturnsFalseWhenTheSinkIsDone() {
        var sink = new Sink() {
            @Override
            public boolean print(String line) {
                super.print(line);
                return false;
            }
        };
        AtomicInteger sent = new AtomicInteger();
        new VirtualThreadExecutor().execute(List.of(stage(endless(sent, 0))), sink, false);
        assertThat(sent.get()).isEqualTo(1);
    }
}
