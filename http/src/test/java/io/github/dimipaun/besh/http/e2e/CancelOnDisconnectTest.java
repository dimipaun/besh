package io.github.dimipaun.besh.http.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.engine.exec.VirtualThreadExecutor;
import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** U4: a dropped connection stops a running pipeline, even one that is silent (the ping's failed write finds the client gone). */
class CancelOnDisconnectTest {

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void droppedConnectionStopsARunningPipeline() throws Exception {
        // slow-count would run 30 s on its own; it must stop long before that
        try (Demo demo = Demo.start(DefaultLimits.defaults(), new VirtualThreadExecutor(), Duration.ofSeconds(30));
                Demo.Stream s = new Demo.Stream(demo, "slow-count | select n")) {
            assertThat(s.nextEvent()).isEqualTo("{\"type\":\"out\",\"record\":{\"n\":1}}");
            s.close();
            assertThat(Demo.stopped.await(15, TimeUnit.SECONDS)).as("the pipeline was cancelled").isTrue();
            assertThat(Demo.completed).isFalse();
        }
    }
}
