package io.github.dimipaun.besh.http.protocol.request;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** Turns a {@code File} value into a stager handle (docs/protocol.md, "File handles"). The URL is never fetched (F9). */
final class Handles {
    /** The reserved handle that discards a {@code > @path} output. */
    static final String DEV_NULL = "/dev/null";
    private static final int MAX_URL = 2048;

    private Handles() {
    }

    /**
     * Extracts the handle: the last non-empty segment of an absolute http(s) URL's path, percent-decoded.
     *
     * @param value the {@code File} value
     * @return the handle, or empty when the value is not such a URL
     */
    static Optional<String> of(String value) {
        if (value.length() > MAX_URL) {
            return Optional.empty();
        }
        try {
            URI u = new URI(value);
            String scheme = u.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                    || u.getRawAuthority() == null || u.getRawPath() == null) {
                return Optional.empty();
            }
            String[] segments = u.getRawPath().split("/");
            for (int i = segments.length - 1; i >= 0; i--) {
                if (!segments[i].isEmpty()) {
                    // '+' is a literal plus in a path, unlike in a form
                    return Optional.of(URLDecoder.decode(segments[i].replace("+", "%2B"), StandardCharsets.UTF_8));
                }
            }
            return Optional.empty();
        } catch (URISyntaxException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
