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
    void tamperedHandleIsRefused() {
        Target t = s.mintUpload("alice");
        String h = t.handle();
        char last = h.charAt(h.length() - 1);
        String bad = h.substring(0, h.length() - 1) + (last == 'A' ? 'B' : 'A');
        assertFalse(s.validate("alice", UPLOAD, bad));
        // a handle signed under another key is refused
        var other = new InMemoryFileStager("other-key".getBytes(StandardCharsets.UTF_8), Fixtures.limits(100, 5, 300),
            "https://stage.test/s", Duration.ofMinutes(10), clock);
        assertFalse(s.validate("alice", UPLOAD, other.mintUpload("alice").handle()));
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
