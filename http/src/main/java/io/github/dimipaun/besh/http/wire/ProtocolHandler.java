package io.github.dimipaun.besh.http.wire;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;

/**
 * The transport-neutral entry point: a transport passes one HTTP exchange to it and the handler answers
 * through {@link Response}. A write to the response body that fails means the client went away; the handler
 * then cancels the request. Interrupting the calling thread cancels it too.
 */
public interface ProtocolHandler {

    /**
     * Handles one request.
     *
     * @param method the HTTP method
     * @param headers the HTTP headers, names as sent, values in order
     * @param body the request body
     * @param response where the status and body go
     * @throws IOException when the response cannot be written
     */
    void handle(String method, Map<String, List<String>> headers, InputStream body, Response response)
            throws IOException;

    /** The response side of one exchange. */
    interface Response {

        /**
         * Sends the status and headers and opens the body; call once. A 200 body is NDJSON and is streamed
         * chunked.
         *
         * @param status the HTTP status
         * @param contentType the {@code Content-Type}
         * @return the body stream; writes to it may throw when the client has gone
         * @throws IOException when the headers cannot be written
         */
        OutputStream start(int status, String contentType) throws IOException;
    }
}
