package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.security.DefaultLimits;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class LimitsTest {
    @Test
    void oversizeBodyIs413AndIsNotReadBeyondTheLimit() {
        Harness h = new Harness(DefaultLimits.builder().maxBodyBytes(16).build(), RequestOptions.defaults());
        Harness.Result r = h.post("\n" + "x".repeat(16));
        assertThat(r.status()).isEqualTo(413);
        assertThat(r.json().toString()).isEqualTo("{\"error\":\"request body too large\"}");
        assertThat(h.post("\n" + "x".repeat(15)).status()).isEqualTo(200);
        int[] read = {0};
        InputStream endless = new InputStream() {
            @Override public int read() {
                read[0]++;
                return 'x';
            }
        };
        try {
            h.handler.handle("POST", io.github.dimipaun.besh.http.wire.ProtocolHandler.headers(Harness.good()), endless,
                    (s, ct, hs) -> java.io.OutputStream.nullOutputStream());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        assertThat(read[0]).isLessThanOrEqualTo(17 + 8192);
    }

    @Test
    void bodyLimitOutranksHeaderErrorsAndAuthOutranksBodyLimit() {
        Harness h = new Harness(DefaultLimits.builder().maxBodyBytes(16).build(), RequestOptions.defaults());
        assertThat(h.post("Bogus: " + "x".repeat(40)).status()).isEqualTo(413);
        assertThat(h.post(java.util.Map.of("Content-Type", java.util.List.of("application/x-besh")),
                "x".repeat(40)).status()).isEqualTo(401);
    }

    @Test
    void tooManyConcurrentRequestsPerUserIs429WithRetryAfterAndOtherUsersAreFine() throws Exception {
        Harness h = new Harness(DefaultLimits.builder().maxConcurrentRequestsPerUser(1).build(), RequestOptions.defaults());
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        h.service.prepare = c -> {
            if (c.script().equals("slow")) {
                inside.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return new io.github.dimipaun.besh.api.ShellService.Prepared.Ready();
        };
        Thread t = Thread.ofVirtual().start(() -> h.post("\nslow"));
        assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
        Harness.Result r = h.post("\nusers");
        assertThat(r.status()).isEqualTo(429);
        assertThat(r.headers()).containsEntry("Retry-After", "1");
        assertThat(h.post(Harness.with("Authorization", "Bearer bob-token-not-secret"), "\nusers").status()).isEqualTo(200);
        release.countDown();
        t.join();
        assertThat(h.post("\nusers").status()).isEqualTo(200); // the slot was released
    }

    @Test
    void totalConcurrencyIsBoundedToo() throws Exception {
        Harness h = new Harness(DefaultLimits.builder().maxConcurrentRequestsPerUser(1).maxConcurrentRequests(1).build(),
                RequestOptions.defaults());
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        h.service.prepare = c -> {
            if (c.script().equals("slow")) {
                inside.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return new io.github.dimipaun.besh.api.ShellService.Prepared.Ready();
        };
        Thread t = Thread.ofVirtual().start(() -> h.post("\nslow"));
        assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(h.post(Harness.with("Authorization", "Bearer bob-token-not-secret"), "\nusers").status()).isEqualTo(429);
        release.countDown();
        t.join();
    }
}
