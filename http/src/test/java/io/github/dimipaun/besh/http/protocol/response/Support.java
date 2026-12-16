package io.github.dimipaun.besh.http.protocol.response;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Test fixture: a writer over a byte buffer with a manual clock. */
final class Support {
    static final ObjectMapper JSON = new ObjectMapper();
    final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    final AtomicLong clock = new AtomicLong();
    final NdjsonEventWriter writer;

    Support(DefaultLimits limits, boolean render) {
        writer = new NdjsonEventWriter(bytes, limits, render, clock::get, Duration.ofSeconds(5));
    }

    /** A writer over a custom stream; {@code bytes} stays empty for the test to fill. */
    Support(java.io.OutputStream custom) {
        writer = new NdjsonEventWriter(custom, DefaultLimits.builder().build(), false, clock::get, Duration.ofSeconds(5));
    }

    Support() {
        this(DefaultLimits.builder().build(), false);
    }

    String text() {
        return bytes.toString(StandardCharsets.UTF_8);
    }

    List<String> lines() {
        String t = text();
        return t.isEmpty() ? List.of() : List.of(t.substring(0, t.length() - 1).split("\n", -1));
    }

    List<JsonNode> json() {
        return lines().stream().map(l -> {
            try {
                return JSON.readTree(l);
            } catch (Exception e) {
                throw new AssertionError("not one JSON object per line: " + l, e);
            }
        }).toList();
    }

    void advanceSeconds(long s) {
        clock.addAndGet(s * 1_000_000_000L);
    }
}
