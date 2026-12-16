package io.github.dimipaun.besh.staging;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class InMemoryFileStagerTest {
    private final Fixtures.MutableClock clock = new Fixtures.MutableClock();

    private static void put(InMemoryFileStager s, String user, String name, int n) throws IOException {
        try (var o = s.createForWriting(user, name)) { o.write(new byte[n]); }
    }

    @Test
    void objectSizeIsBounded() throws IOException {
        var s = Fixtures.stager(clock, Fixtures.limits(10, 5, 300));
        try (var o = s.createForWriting("alice", "big")) {
            assertThrows(IOException.class, () -> o.write(new byte[11]));
        }
        assertThrows(IOException.class, () -> s.open("alice", "big"));
    }

    @Test
    void deleteIsIdempotentAndReleasesQuota() throws IOException {
        var s = Fixtures.stager(clock, Fixtures.limits(10, 1, 300));
        put(s, "alice", "a", 1);
        put(s, "bob", "a", 1);
        assertThrows(IOException.class, () -> put(s, "alice", "b", 1));
        s.delete("alice", "a");
        s.delete("alice", "a");      // twice is safe
        s.delete("alice", "never");  // unknown is a no-op
        s.delete("carol", "a");      // unknown user too
        assertThrows(IOException.class, () -> s.open("alice", "a"));
        assertDoesNotThrow(() -> s.open("bob", "a").close()); // another user's same name is untouched
        assertThrows(IOException.class, () -> put(s, "bob", "b", 1)); // and bob's quota still counts it
        put(s, "alice", "b", 1);
        assertThrows(IllegalArgumentException.class, () -> s.delete("alice", "../x"));
    }

    @Test
    void perUserCountIsBounded() throws IOException {
        var s = Fixtures.stager(clock, Fixtures.limits(10, 2, 300));
        put(s, "alice", "a", 1);
        put(s, "alice", "b", 1);
        assertThrows(IOException.class, () -> put(s, "alice", "c", 1));
        put(s, "alice", "b", 1); // replacing does not add one
        put(s, "bob", "a", 1);   // other users are unaffected
    }

    @Test
    void perUserBytesAreBoundedAcrossUploadsAndObjects() throws IOException {
        var s = Fixtures.stager(clock, Fixtures.limits(10, 5, 15));
        put(s, "alice", "a", 10);
        var t = s.mintUpload("alice");
        assertThrows(IOException.class, () -> s.storeUpload(t.handle(), new ByteArrayInputStream(new byte[10])));
        assertThrows(IOException.class, () -> put(s, "alice", "b", 10));
    }

    @Test
    void expiredObjectsAreEvictedAndFreeQuota() throws IOException {
        var s = Fixtures.stager(clock, Fixtures.limits(10, 1, 10));
        put(s, "alice", "a", 10);
        clock.now = clock.now.plus(Duration.ofMinutes(11));
        assertThrows(IOException.class, () -> s.open("alice", "a"));
        assertTrue(s.names("alice").isEmpty());
        put(s, "alice", "b", 10);
        assertEquals("b", s.names("alice").get(0));
    }

    @Test
    void uploadRoundTrip() throws IOException {
        var s = Fixtures.stager(clock, Fixtures.limits(100, 5, 300));
        var t = s.mintUpload("alice");
        s.storeUpload(t.handle(), new ByteArrayInputStream("hi".getBytes(StandardCharsets.UTF_8)));
        assertEquals("hi", new String(s.openForReading("alice", t.handle()).readAllBytes(), StandardCharsets.UTF_8));
    }

    @Test
    void hugeLimitNeverTruncatesAnUpload() throws IOException {
        var s = Fixtures.stager(clock, Fixtures.limits(Long.MAX_VALUE, 5, Long.MAX_VALUE));
        var t = s.mintUpload("alice");
        byte[] body = new byte[1000];
        java.util.Arrays.fill(body, (byte) 7);
        s.storeUpload(t.handle(), new ByteArrayInputStream(body));
        assertArrayEquals(body, s.openForReading("alice", t.handle()).readAllBytes());
    }

    @Test
    void negativeSizeLimitFailsClosedLikeOverCap() {
        var s = Fixtures.stager(new Fixtures.MutableClock(), Fixtures.limits(-5, 5, 300));
        var t = s.mintUpload("alice");
        assertThrows(IOException.class, () -> s.storeUpload(t.handle(), new ByteArrayInputStream(new byte[] {1})));
    }

    @Test
    void overCapUploadIsRefusedNotTruncated() throws IOException {
        var s = Fixtures.stager(clock, Fixtures.limits(8, 5, 300));
        var ok = s.mintUpload("alice");
        s.storeUpload(ok.handle(), new ByteArrayInputStream(new byte[8]));
        var big = s.mintUpload("alice");
        assertThrows(IOException.class, () -> s.storeUpload(big.handle(), new ByteArrayInputStream(new byte[9])));
        assertThrows(IOException.class, () -> s.openForReading("alice", big.handle()));
    }

    @Test
    void uploadExpiresWithItsHandle() throws IOException {
        var s = Fixtures.stager(clock, Fixtures.limits(10, 1, 300)); // one object per user: the quota shows eviction
        var t = s.mintUpload("alice");
        clock.now = clock.now.plus(Duration.ofMinutes(9));
        s.storeUpload(t.handle(), new ByteArrayInputStream(new byte[1]));
        clock.now = clock.now.plus(Duration.ofMinutes(2)); // past handle expiry, inside store time + ttl
        var t2 = s.mintUpload("alice");
        s.storeUpload(t2.handle(), new ByteArrayInputStream(new byte[1])); // fails if the first still counts
    }

    @Test
    void concurrentStoreOnOneHandleSucceedsExactlyOnce() throws Exception {
        var s = Fixtures.stager(clock, Fixtures.limits(10, 5, 300));
        var t = s.mintUpload("alice");
        var pool = java.util.concurrent.Executors.newFixedThreadPool(16);
        var start = new java.util.concurrent.CountDownLatch(1);
        var ok = new java.util.concurrent.atomic.AtomicInteger();
        var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int i = 0; i < 16; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    s.storeUpload(t.handle(), new ByteArrayInputStream(new byte[1]));
                    ok.incrementAndGet();
                } catch (IOException expected) { }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) { f.get(); }
        pool.shutdown();
        assertEquals(1, ok.get());
    }
}
