package io.github.dimipaun.besh.spi;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Identifies the caller from transport credentials only, never from script variables. */
public interface Authenticator {

    /**
     * Authenticates a request.
     *
     * @param transportHeaders the transport's headers (for example cookies or Authorization)
     * @return the user name, or empty if the caller is not authenticated
     */
    Optional<String> authenticate(Map<String, List<String>> transportHeaders);
}
