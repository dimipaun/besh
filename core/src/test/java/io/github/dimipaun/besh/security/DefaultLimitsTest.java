package io.github.dimipaun.besh.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.spi.Limits;
import java.lang.reflect.Method;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class DefaultLimitsTest {
    @Test
    void everyLimitHasAPositiveFiniteDefault() throws Exception {
        Limits limits = DefaultLimits.defaults();
        for (Method m : Limits.class.getDeclaredMethods()) {
            Object v = m.invoke(limits);
            if (v instanceof Duration d) {
                assertThat(d).as(m.getName()).isPositive();
            } else {
                assertThat(((Number) v).longValue()).as(m.getName()).isPositive();
            }
        }
    }

    @Test
    void defaultsAreConservative() {
        Limits l = DefaultLimits.defaults();
        assertThat(l.maxBodyBytes()).isLessThanOrEqualTo(1L << 20);
        assertThat(l.maxExecutionTime()).isLessThanOrEqualTo(Duration.ofSeconds(30));
        assertThat(l.maxOutputBytes()).isLessThanOrEqualTo(10L << 20);
        assertThat(l.maxConcurrentRequestsPerUser()).isLessThanOrEqualTo(l.maxConcurrentRequests());
        assertThat(l.maxStagedObjectBytes()).isLessThanOrEqualTo(l.maxStagedBytesPerUser());
    }

    @Test
    void eachLimitIsOverridable() {
        Limits l = DefaultLimits.builder().maxBodyBytes(1).maxHeaderCount(2).maxScriptLength(3)
                .maxVarNestingDepth(4).maxLiteralNestingDepth(5).maxPipelineDepth(6).maxLoopIterations(7)
                .maxExecutionTime(Duration.ofSeconds(8)).maxOutputBytes(9).maxRegexInputLength(10)
                .maxCaptureBytes(11).maxVariableBytes(12).maxBufferedRows(13).maxStagedObjectBytes(14)
                .maxStagedObjectsPerUser(15).maxStagedBytesPerUser(16).maxConcurrentRequestsPerUser(17)
                .maxConcurrentRequests(18).build();
        assertThat(l.maxBodyBytes()).isEqualTo(1);
        assertThat(l.maxHeaderCount()).isEqualTo(2);
        assertThat(l.maxScriptLength()).isEqualTo(3);
        assertThat(l.maxVarNestingDepth()).isEqualTo(4);
        assertThat(l.maxLiteralNestingDepth()).isEqualTo(5);
        assertThat(l.maxPipelineDepth()).isEqualTo(6);
        assertThat(l.maxLoopIterations()).isEqualTo(7);
        assertThat(l.maxExecutionTime()).isEqualTo(Duration.ofSeconds(8));
        assertThat(l.maxOutputBytes()).isEqualTo(9);
        assertThat(l.maxRegexInputLength()).isEqualTo(10);
        assertThat(l.maxCaptureBytes()).isEqualTo(11);
        assertThat(l.maxVariableBytes()).isEqualTo(12);
        assertThat(l.maxBufferedRows()).isEqualTo(13);
        assertThat(l.maxStagedObjectBytes()).isEqualTo(14);
        assertThat(l.maxStagedObjectsPerUser()).isEqualTo(15);
        assertThat(l.maxStagedBytesPerUser()).isEqualTo(16);
        assertThat(l.maxConcurrentRequestsPerUser()).isEqualTo(17);
        assertThat(l.maxConcurrentRequests()).isEqualTo(18);
    }

    @Test
    void rejectsNonPositiveOverrides() {
        assertThatThrownBy(() -> DefaultLimits.builder().maxBodyBytes(0).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxBodyBytes");
        assertThatThrownBy(() -> DefaultLimits.builder().maxExecutionTime(Duration.ZERO).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DefaultLimits.builder().maxConcurrentRequests(-1).build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsDurationsThatOverflowInstantArithmetic() {
        assertThatThrownBy(() -> DefaultLimits.builder().maxExecutionTime(Duration.ofSeconds(Long.MAX_VALUE)).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxExecutionTime");
    }

    @Test
    void rejectsPerUserValuesLargerThanTotals() {
        assertThatThrownBy(() -> DefaultLimits.builder().maxConcurrentRequests(2)
                .maxConcurrentRequestsPerUser(3).build()).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxConcurrentRequestsPerUser");
        assertThatThrownBy(() -> DefaultLimits.builder().maxStagedBytesPerUser(5).maxStagedObjectBytes(6).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxStagedObjectBytes");
    }
}
