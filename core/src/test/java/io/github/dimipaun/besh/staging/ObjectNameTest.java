package io.github.dimipaun.besh.staging;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ObjectNameTest {
    private final InMemoryFileStager s = Fixtures.stager();

    @ParameterizedTest
    @ValueSource(strings = {"", ".hidden", "-rf", "../x", "a/b", "a\\b", "./users.csv", "a b", "é", "/dev/null", "a\u0000b"})
    void badNamesAreRefused(String name) {
        assertThrows(IllegalArgumentException.class, () -> s.createForWriting("alice", name));
        assertThrows(IllegalArgumentException.class, () -> s.open("alice", name));
        assertThrows(IllegalArgumentException.class, () -> s.mintDownload("alice", name));
    }

    @Test
    void lengthBoundary() throws IOException {
        s.createForWriting("alice", "a".repeat(128)).close();
        assertThrows(IllegalArgumentException.class, () -> s.createForWriting("alice", "a".repeat(129)));
        s.createForWriting("alice", "a.b_c-d").close();
    }

    @Test
    void namesAreNamespacedPerUser() throws IOException {
        try (var o = s.createForWriting("alice", "n")) { o.write("A".getBytes(StandardCharsets.UTF_8)); }
        assertEquals(List.of("n"), s.names("alice"));
        assertEquals(List.of(), s.names("bob"));
        assertThrows(IOException.class, () -> s.open("bob", "n"));
        try (var o = s.createForWriting("bob", "n")) { o.write("B".getBytes(StandardCharsets.UTF_8)); }
        assertEquals("A", new String(s.open("alice", "n").readAllBytes(), StandardCharsets.UTF_8));
    }
}
