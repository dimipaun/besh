package io.github.dimipaun.besh.staging;

import static org.junit.jupiter.api.Assertions.*;

import io.github.dimipaun.besh.spi.FileStager.Target;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class WriteOnceTest {
    private final InMemoryFileStager s = Fixtures.stager();

    private static ByteArrayInputStream body(String v) {
        return new ByteArrayInputStream(v.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void secondStoreIsRefusedAndContentUnchanged() throws IOException {
        Target t = s.mintUpload("alice");
        s.storeUpload(t.handle(), body("first"));
        assertThrows(IOException.class, () -> s.storeUpload(t.handle(), body("second")));
        assertEquals("first", new String(s.openForReading("alice", t.handle()).readAllBytes(), StandardCharsets.UTF_8));
    }

    @Test
    void failedStoreStillBurnsTheHandle() {
        Target t = s.mintUpload("alice");
        assertThrows(IOException.class, () -> s.storeUpload(t.handle(), body("x".repeat(101))));
        assertThrows(IOException.class, () -> s.storeUpload(t.handle(), body("ok")));
    }

    @Test
    void readingBeforeUploadFails() {
        Target t = s.mintUpload("alice");
        assertThrows(IOException.class, () -> s.openForReading("alice", t.handle()));
    }
}
