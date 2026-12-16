package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Executor;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

@Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
class PipefailTest {
    private static List<Executor> executors() {
        return List.of(new SyncExecutor(), new VirtualThreadExecutor());
    }

    @Test
    void lastStageStatusWithoutPipefail() {
        for (Executor e : executors()) {
            assertThat(e.execute(List.of(stage(source(3, "a")), stage(cat(0))), new Sink(), false)).isZero();
        }
    }

    @Test
    void firstNonZeroWithPipefail() {
        for (Executor e : executors()) {
            assertThat(e.execute(List.of(stage(source(3, "a")), stage(cat(4)), stage(cat(0))), new Sink(), true))
                    .isEqualTo(3);
        }
    }

    @Test
    void aProducerCutShortByHeadDoesNotFailThePipeline() {
        int status = new VirtualThreadExecutor().execute(
                List.of(stage(endless(new AtomicInteger(), 141)), stage(head(1))), new Sink(), true);
        assertThat(status).isZero();
    }
}
