package io.github.dimipaun.besh.staging;

import io.github.dimipaun.besh.spi.Limits;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

/** Test-only helpers. The key is a fixed test value, not a secret. */
final class Fixtures {
    static final byte[] KEY = "test-key-not-secret-0123456789abcdef".getBytes(StandardCharsets.UTF_8);

    /** A clock the test can advance. */
    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId z) { return this; }
        @Override public Instant instant() { return now; }
    }

    static Limits limits(long objectBytes, int objects, long totalBytes) {
        return (Limits) Proxy.newProxyInstance(Limits.class.getClassLoader(), new Class<?>[] {Limits.class},
            (p, m, a) -> switch (m.getName()) {
                case "maxStagedObjectBytes" -> objectBytes;
                case "maxStagedObjectsPerUser" -> objects;
                case "maxStagedBytesPerUser" -> totalBytes;
                default -> throw new UnsupportedOperationException(m.getName());
            });
    }

    static InMemoryFileStager stager(MutableClock clock, Limits limits) {
        return new InMemoryFileStager(KEY, limits, "https://stage.test/s", Duration.ofMinutes(10), clock);
    }

    static InMemoryFileStager stager() {
        return stager(new MutableClock(), limits(100, 5, 300));
    }

    private Fixtures() { }
}
