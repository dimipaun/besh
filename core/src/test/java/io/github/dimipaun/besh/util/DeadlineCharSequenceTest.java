package io.github.dimipaun.besh.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import com.google.re2j.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 5, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class DeadlineCharSequenceTest {
    @Test
    void slowMatchTripsDeadline() {
        var input = new DeadlineCharSequence("a".repeat(20_000_000), 100_000_000, Instant.now().plusMillis(20), () -> false);
        var start = System.nanoTime();
        assertThatThrownBy(() -> Pattern.compile("(?:a|b)*c").matcher(input).find())
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.deadlineExceeded()).isTrue());
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void cancellationTrips() {
        var input = new DeadlineCharSequence("abc", 10, Instant.now().plusSeconds(60), () -> true);
        assertThatThrownBy(() -> input.charAt(0))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.cancelled()).isTrue());
    }

    @Test
    void normalMatchPassesUnchanged() {
        var input = new DeadlineCharSequence("hello world", 100, Instant.now().plusSeconds(60), () -> false);
        var m = Pattern.compile("w(or)ld").matcher(input);
        assertThat(m.find()).isTrue();
        assertThat(m.group(1)).isEqualTo("or");
        assertThat(input.toString()).isEqualTo("hello world");
        assertThat(input.length()).isEqualTo(11);
    }

    @Test
    void refusesInputOverMaxLength() {
        var later = Instant.now().plusSeconds(60);
        assertThatThrownBy(() -> new DeadlineCharSequence("abcd", 3, later, () -> false))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> {
                    assertThat(e.tooLong()).isTrue();
                    assertThat(e.getMessage()).doesNotContain("abcd");
                });
        assertThat(new DeadlineCharSequence("abc", 3, later, () -> false).length()).isEqualTo(3);
    }

    @Test
    void subSequenceSharesCounter() {
        var clock = new AtomicInteger();
        var seq = new DeadlineCharSequence(
                "x".repeat(100), 100, Instant.MAX, () -> { clock.incrementAndGet(); return Instant.EPOCH; }, () -> false, 4);
        var sub = seq.subSequence(0, 50);
        // reads alternate between parent and slice: 8 reads in total => checks at reads 0 and 4 only
        for (int i = 0; i < 4; i++) {
            seq.charAt(i);
            sub.charAt(i);
        }
        assertThat(clock.get()).isEqualTo(2);
        assertThat(sub).isInstanceOf(DeadlineCharSequence.class);
        assertThat(sub.length()).isEqualTo(50);
    }

    @Test
    void clockConsultedAtMostOncePerCadence() {
        var clock = new AtomicInteger();
        var seq = new DeadlineCharSequence(
                "x".repeat(1000), 1000, Instant.MAX, () -> { clock.incrementAndGet(); return Instant.EPOCH; }, () -> false, 256);
        for (int i = 0; i < 1000; i++) seq.charAt(i);
        assertThat(clock.get()).isEqualTo(4); // reads 0, 256, 512, 768
    }

    @Test
    void fakeClockPastDeadlineTrips() {
        var seq = new DeadlineCharSequence("abc", 10, Instant.EPOCH, () -> Instant.EPOCH.plusSeconds(1), () -> false, 256);
        assertThatThrownBy(() -> seq.charAt(0))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.deadlineExceeded()).isTrue());
    }

    @Test
    void nullsRefused() {
        var later = Instant.now().plusSeconds(60);
        assertThatThrownBy(() -> new DeadlineCharSequence(null, 3, later, () -> false))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new DeadlineCharSequence("a", 3, null, () -> false))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new DeadlineCharSequence("a", 3, later, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void mutableInputIsSnapshotted() {
        var sb = new StringBuilder("abc");
        var seq = new DeadlineCharSequence(sb, 10, Instant.MAX, () -> false);
        sb.setCharAt(0, 'z');
        assertThat(seq.charAt(0)).isEqualTo('a');
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void nearCapPatternTripsDeadlineQuickly() {
        var re = com.google.re2j.Pattern.compile("(?:a{1,1000}){1,249}b");
        var input = new DeadlineCharSequence("a".repeat(2001), 10_000, Instant.now().plusMillis(500), () -> false);
        var start = System.nanoTime();
        assertThatThrownBy(() -> re.matcher(input).find())
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.deadlineExceeded()).isTrue());
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void tooLongIsRefusedBeforeSnapshot() {
        var huge = new CharSequence() {
            public int length() { return 100; }
            public char charAt(int i) { return 'a'; }
            public CharSequence subSequence(int s, int e) { return this; }
            @Override public String toString() { throw new AssertionError("toString must not be called"); }
        };
        var later = Instant.now().plusSeconds(60);
        assertThatThrownBy(() -> new DeadlineCharSequence(huge, 10, later, () -> false))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.tooLong()).isTrue());
    }
}
