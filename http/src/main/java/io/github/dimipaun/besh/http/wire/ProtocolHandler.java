package io.github.dimipaun.besh.http.wire;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The transport-neutral entry point: a transport passes one HTTP exchange to it and the handler answers
 * through {@link Response}. A write to the response body that fails means the client went away; the handler
 * then cancels the request. Interrupting the calling thread cancels it too.
 *
 * <p>HTTP header names are case-insensitive, so the header map a transport hands to {@code handle} must be
 * case-insensitive too (build it with {@link #headers}). A handler that missed {@code origin} because the client
 * sent {@code ORIGIN} would skip the CSRF guard; the guard fails closed, so it looks the name up in this map.
 */
public interface ProtocolHandler {

    /**
     * Handles one request.
     *
     * @param method the HTTP method
     * @param headers the HTTP headers; lookup is case-insensitive (see {@link #headers}), values in order
     * @param body the request body
     * @param response where the status and body go
     * @throws IOException when the response cannot be written
     */
    void handle(String method, Map<String, List<String>> headers, InputStream body, Response response)
            throws IOException;

    /**
     * Returns a case-insensitive copy of the headers, the form {@link #handle} requires.
     *
     * @param raw the headers as the transport received them
     * @return an unmodifiable case-insensitive map of unmodifiable value lists; a header sent twice, in any case,
     *     keeps every value, so a handler can detect the duplicate (docs/protocol.md, "Request"); null names are skipped
     */
    static Map<String, List<String>> headers(Map<String, List<String>> raw) {
        Map<String, List<String>> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        raw.forEach((k, v) -> {
            if (k != null) { // some servers expose the status line under a null key
                out.merge(k, List.copyOf(v), (a, b) -> {
                    List<String> both = new ArrayList<>(a);
                    both.addAll(b);
                    return List.copyOf(both);
                });
            }
        });
        return Collections.unmodifiableMap(out);
    }

    /** The response side of one exchange. */
    interface Response {

        /**
         * Sends the status and headers and opens the body; call once. A 200 body is NDJSON and is streamed
         * chunked. {@code headers} carries the extra response headers the protocol needs (CORS, {@code
         * WWW-Authenticate}, {@code Cache-Control}, {@code Referrer-Policy}); {@code Content-Type} is not repeated there.
         * Names must be HTTP tokens and values must contain no CR or LF; the caller guarantees it, and an
         * implementation may refuse or strip a violation (response splitting).
         *
         * @param status the HTTP status
         * @param contentType the {@code Content-Type}
         * @param headers extra response headers, name to value
         * @return the body stream; writes to it may throw when the client has gone
         * @throws IOException when the headers cannot be written
         */
        OutputStream start(int status, String contentType, Map<String, String> headers) throws IOException;

        /**
         * Sends the status with no extra headers.
         *
         * @param status the HTTP status
         * @param contentType the {@code Content-Type}
         * @return the body stream
         * @throws IOException when the headers cannot be written
         */
        default OutputStream start(int status, String contentType) throws IOException {
            return start(status, contentType, Map.of());
        }
    }
}
