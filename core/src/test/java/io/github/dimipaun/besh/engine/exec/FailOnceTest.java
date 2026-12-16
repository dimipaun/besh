package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.util.SizeBudgetExceeded;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

@Timeout(value = 30, threadMode = ThreadMode.SEPARATE_THREAD)
class FailOnceTest {
    @Test
    void twoStagesRefusedAtTheSameInstantPrintOneFixedLine() throws Exception {
        for (int i = 0; i < 300; i++) {
            CyclicBarrier together = new CyclicBarrier(2);
            ShellCommand refused = (in, out, c) -> {
                try {
                    together.await(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                throw new SizeBudgetExceeded();
            };
            Sink out = new Sink();
            int status = new VirtualThreadExecutor().execute(List.of(stage(refused), stage(refused)), out, false);
            assertThat(status).as("run " + i).isEqualTo(1);
            assertThat(out.errors()).as("run " + i + ": exactly one line")
                    .containsExactly("command failed: size limit exceeded (memory budget)");
        }
    }
}
