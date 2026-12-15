package io.github.dimipaun.besh.staging;

import static io.github.dimipaun.besh.spi.FileStager.Direction.DOWNLOAD;
import static io.github.dimipaun.besh.spi.FileStager.Direction.UPLOAD;
import static org.junit.jupiter.api.Assertions.*;

import io.github.dimipaun.besh.spi.FileStager.Target;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class HandleValidationTest {
    private final Fixtures.MutableClock clock = new Fixtures.MutableClock();
    private final InMemoryFileStager s = Fixtures.stager(clock, Fixtures.limits(100, 5, 300));

    @Test
    void foreignUrlIsRefused() {
        assertFalse(s.validate("alice", UPLOAD, "http://169.254.169.254/latest/meta-data"));
        assertFalse(s.validate("alice", UPLOAD, "file:///etc/passwd"));
        assertFalse(s.validate("alice", UPLOAD, ""));
        assertThrows(SecurityException.class, () -> s.openForReading("alice", "http://evil.test/x"));
        assertThrows(SecurityException.class, () -> s.storeUpload("http://evil.test/x", new ByteArrayInputStream(new byte[0])));
        assertThrows(SecurityException.class, () -> s.openDownload("http://evil.test/x"));
    }

    @Test
    void ownHandleIsAccepted() {
        Target t = s.mintUpload("alice");
        assertTrue(s.validate("alice", UPLOAD, t.handle()));
        assertTrue(t.url().startsWith("https://stage.test/s/"));
        assertTrue(t.url().endsWith(t.handle()));
        assertEquals(clock.now.plus(Duration.ofMinutes(10)), t.expires());
    }

    @Test
    void foreignUserWrongDirectionAndExpiredAreRefused() throws IOException {
        Target t = s.mintUpload("alice");
        assertFalse(s.validate("bob", UPLOAD, t.handle()));
        assertFalse(s.validate("alice", DOWNLOAD, t.handle()));
        assertThrows(SecurityException.class, () -> s.openForReading("bob", t.handle()));
        assertThrows(SecurityException.class, () -> s.openDownload(t.handle()));
        s.storeUpload(t.handle(), new ByteArrayInputStream("x".getBytes(StandardCharsets.UTF_8)));
        clock.now = clock.now.plus(Duration.ofMinutes(11));
        assertFalse(s.validate("alice", UPLOAD, t.handle()));
        assertThrows(SecurityException.class, () -> s.openForReading("alice", t.handle()));
    }

    @Test
    void nonRoundTrippingUserIsRefusedAtMint() {
        Target q = s.mintUpload("a?");
        assertThrows(IllegalArgumentException.class, () -> s.mintUpload("a\uD800"));
        assertThrows(IllegalArgumentException.class, () -> s.mintDownload("a\uD800", "f"));
        assertTrue(s.validate("a?", UPLOAD, q.handle()));
        assertFalse(s.validate("a\uD800", UPLOAD, q.handle()));
    }

    @Test
    void tamperedHandleIsRefused() {
        Target t = s.mintUpload("alice");
        String h = t.handle();
        String bad = h.substring(0, h.length() - 1) + (h.endsWith("A") ? 'B' : 'A');
        assertFalse(s.validate("alice", UPLOAD, bad));
        // a handle signed under another key is refused
        var other = new InMemoryFileStager("other-key-other-key-other-key-0123".getBytes(StandardCharsets.UTF_8),
            Fixtures.limits(100, 5, 300), "https://stage.test/s", Duration.ofMinutes(10), clock);
        assertFalse(s.validate("alice", UPLOAD, other.mintUpload("alice").handle()));
    }

    @Test
    void malleatedSignatureIsRefused() {
        String h = s.mintUpload("alice").handle();
        assertTrue(s.validate("alice", UPLOAD, h));
        assertFalse(s.validate("alice", UPLOAD, h + "="));
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        for (char c : alphabet.toCharArray()) {
            String alt = h.substring(0, h.length() - 1) + c;
            assertEquals(alt.equals(h), s.validate("alice", UPLOAD, alt), "last char " + c);
        }
    }

    @Test
    void wrongDirectionHandlesAreRefusedByStoreAndRead() throws IOException {
        Target d = s.mintDownload("alice", "r.csv");
        assertThrows(SecurityException.class, () -> s.storeUpload(d.handle(), new ByteArrayInputStream(new byte[1])));
        assertThrows(SecurityException.class, () -> s.openForReading("alice", d.handle()));
    }

    @Test
    void constructorValidatesArguments() {
        var l = Fixtures.limits(100, 5, 300);
        var ttl = Duration.ofMinutes(1);
        byte[] k32 = new byte[32];
        assertThrows(IllegalArgumentException.class, () -> new InMemoryFileStager(new byte[31], l, "u", ttl, clock));
        assertThrows(IllegalArgumentException.class, () -> new InMemoryFileStager(k32, l, "u", Duration.ZERO, clock));
        assertThrows(IllegalArgumentException.class, () -> new InMemoryFileStager(k32, l, "u", ttl.negated(), clock));
        assertThrows(NullPointerException.class, () -> new InMemoryFileStager(null, l, "u", ttl, clock));
        assertThrows(NullPointerException.class, () -> new InMemoryFileStager(k32, null, "u", ttl, clock));
        assertThrows(NullPointerException.class, () -> new InMemoryFileStager(k32, l, null, ttl, clock));
        assertThrows(NullPointerException.class, () -> new InMemoryFileStager(k32, l, "u", null, clock));
        assertThrows(NullPointerException.class, () -> new InMemoryFileStager(k32, l, "u", ttl, null));
        assertNotNull(new InMemoryFileStager(k32, l, "u", ttl, clock));
    }

    @Test
    void downloadHandleCarriesUserAndName() throws IOException {
        try (var out = s.createForWriting("alice", "r.csv")) { out.write("a,b".getBytes(StandardCharsets.UTF_8)); }
        Target t = s.mintDownload("alice", "r.csv");
        assertEquals("a,b", new String(s.openDownload(t.handle()).readAllBytes(), StandardCharsets.UTF_8));
        assertFalse(s.validate("alice", UPLOAD, t.handle()));
        assertTrue(s.validate("alice", DOWNLOAD, t.handle()));
    }
}
