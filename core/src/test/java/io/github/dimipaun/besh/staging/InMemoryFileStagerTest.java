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
}
