package io.github.dimipaun.besh.http.jdk;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dimipaun.besh.http.stub.FakeProtocolHandler;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class DisconnectTest {

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void clientCloseCancelsHandler() throws Exception {
        var fake = new FakeProtocolHandler(200, "application/x-ndjson", "{\"type\":\"out\"}\n", true);
        try (var t = new JdkHttpTransport(fake, JdkHttpTransport.Config.defaults())) {
            int port = t.start();
            try (var s = new Socket("127.0.0.1", port)) {
                s.getOutputStream().write(("POST /besh HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8));
                s.getOutputStream().flush();
                InputStream in = s.getInputStream();
                byte[] buf = new byte[64];
                assertTrue(in.read(buf) > 0); // the first line arrived; now go away
            }
            assertTrue(fake.finished.await(10, TimeUnit.SECONDS), "handler still running after client close");
            assertTrue(fake.cancelled());
        }
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void stopCancelsInFlightRequests() throws Exception {
        var fake = new FakeProtocolHandler(200, "application/x-ndjson", "x\n", true);
        var t = new JdkHttpTransport(fake, JdkHttpTransport.Config.defaults());
        int port = t.start();
        try (var s = new Socket("127.0.0.1", port)) {
            s.getOutputStream().write("POST / HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\n\r\n"
                    .getBytes(StandardCharsets.UTF_8));
            s.getOutputStream().flush();
            assertTrue(fake.started.await(5, TimeUnit.SECONDS));
            assertFalse(fake.cancelled());
            t.stop();
            assertTrue(fake.finished.await(5, TimeUnit.SECONDS));
            assertTrue(fake.cancelled());
        }
    }
}
