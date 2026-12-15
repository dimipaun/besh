package io.github.dimipaun.besh.http.stub;

import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

/**
 * A handler with a canned answer, for testing a transport without the request side. Records what it was
 * given, writes the canned body, then optionally blocks until interrupted (a cancelled request).
 */
public class FakeProtocolHandler implements ProtocolHandler {

    /**
     * One recorded request.
     *
     * @param method the HTTP method
     * @param headers the HTTP headers
     * @param body the body as UTF-8
     */
    public record Seen(String method, Map<String, List<String>> headers, String body) {
    }

    private final int status;
    private final String contentType;
    private final String responseBody;
    private final boolean blockAfterBody;
    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    /** Counts down when {@code handle} is entered. */
    public final CountDownLatch started = new CountDownLatch(1);
    /** Counts down when {@code handle} exits, whether normally, by interrupt or by a failed write. */
    public final CountDownLatch finished = new CountDownLatch(1);
    private volatile boolean cancelled;

    /**
     * Creates a fake.
     *
     * @param status the status to answer
     * @param contentType the content type to answer
     * @param responseBody the body to write
     * @param blockAfterBody when true, block after writing the body until interrupted or a write fails
     */
    public FakeProtocolHandler(int status, String contentType, String responseBody, boolean blockAfterBody) {
        this.status = status;
        this.contentType = contentType;
        this.responseBody = responseBody;
        this.blockAfterBody = blockAfterBody;
    }

    @Override
    public void handle(String method, Map<String, List<String>> headers, InputStream body, Response response)
            throws IOException {
        started.countDown();
        try {
            seen.add(new Seen(method, headers, new String(body.readAllBytes(), StandardCharsets.UTF_8)));
            var out = response.start(status, contentType);
            out.write(responseBody.getBytes(StandardCharsets.UTF_8));
            out.flush();
            while (blockAfterBody) {
                Thread.sleep(50);
                out.write(new byte[] {'\n'}); // a failed write is how a transport learns the client left (F21)
                out.flush();
            }
        } catch (InterruptedException | IOException e) {
            cancelled = true;
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        } finally {
            finished.countDown();
        }
    }

    /** Returns the requests handled so far. */
    public List<Seen> seen() {
        return List.copyOf(seen);
    }

    /** Returns true once the handler stopped because of an interrupt or a failed write. */
    public boolean cancelled() {
        return cancelled;
    }
}
