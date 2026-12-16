package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

@Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
class TimeLimitTest {
    @Test
    void blockedPipelineIsCancelledWithStatus124() {
        Sink out = new Sink();
        long t0 = System.nanoTime();
        int status = new VirtualThreadExecutor().execute(List.of(
                stage(sleeper(), Duration.ofMillis(200)),
                stage(cat(0))), out, false);
        assertThat(status).isEqualTo(124);
        assertThat(out.errors()).containsExactly("execution time limit exceeded");
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void endlessProducerIsStopped() {
        AtomicInteger sent = new AtomicInteger();
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(
                List.of(stage(endless(sent, 0), Duration.ofMillis(200)), stage(cat(0))), out, true);
        assertThat(status).isEqualTo(124);
        assertThat(out.errors()).containsExactly("execution time limit exceeded");
    }

    @Test
    void fastPipelineIsUnaffected() {
        assertThat(new VirtualThreadExecutor().execute(
                List.of(stage(source(0, "a"), Duration.ofSeconds(5)), stage(cat(0))), new Sink(), false)).isZero();
    }
}
