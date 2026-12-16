package io.github.dimipaun.besh.http.protocol.request;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Set;

/**
 * Host settings of {@link DefaultProtocolHandler}.
 *
 * @param allowedOrigins origins compared as exact strings; {@code null} never matches, even when listed
 * @param allowCredentials whether an allowed origin may send cookies (adds {@code Access-Control-Allow-Credentials})
 * @param authorizationHeader whether the host authenticates with {@code Authorization} (adds it to the preflight)
 * @param wwwAuthenticate the {@code WWW-Authenticate} value of a 401, for example {@code Bearer}
 * @param confirmKey the HMAC key of confirm tokens (at least 32 bytes), shared by all nodes; random per process when null
 * @param clock the time source
 */
public record RequestOptions(Set<String> allowedOrigins, boolean allowCredentials, boolean authorizationHeader,
        String wwwAuthenticate, byte[] confirmKey, Clock clock) {

    /** Validates and copies the settings. */
    public RequestOptions {
        allowedOrigins = Set.copyOf(allowedOrigins);
        if (allowedOrigins.contains("*")) {
            throw new IllegalArgumentException("a wildcard origin is not allowed; list exact origins");
        }
        if (wwwAuthenticate == null || wwwAuthenticate.isBlank() || wwwAuthenticate.chars().anyMatch(c -> c < 32 || c > 126)) {
            throw new IllegalArgumentException("wwwAuthenticate must be a printable ASCII header value");
        }
        if (confirmKey == null) {
            confirmKey = new byte[32];
            new SecureRandom().nextBytes(confirmKey);
        } else if (confirmKey.length < 32) {
            throw new IllegalArgumentException("confirmKey must be at least 32 bytes");
        } else {
            confirmKey = confirmKey.clone();
        }
        java.util.Objects.requireNonNull(clock, "clock");
    }

    /**
     * Returns a copy of the confirm key.
     *
     * @return the key bytes
     */
    @Override
    public byte[] confirmKey() {
        return confirmKey.clone();
    }

    /**
     * Returns the defaults: no cross-origin access, {@code Bearer}, a random confirm key, the system clock.
     *
     * @return the options
     */
    public static RequestOptions defaults() {
        return new RequestOptions(Set.of(), false, true, "Bearer", null, Clock.systemUTC());
    }

    /**
     * Returns a copy with other origins and credential settings.
     *
     * @param origins the exact origins to allow
     * @param credentials whether they may send cookies
     * @return the options
     */
    public RequestOptions withOrigins(Set<String> origins, boolean credentials) {
        return new RequestOptions(origins, credentials, authorizationHeader, wwwAuthenticate, confirmKey, clock);
    }

    /**
     * Returns a copy with another confirm key.
     *
     * @param key the key, at least 32 bytes
     * @return the options
     */
    public RequestOptions withConfirmKey(byte[] key) {
        return new RequestOptions(allowedOrigins, allowCredentials, authorizationHeader, wwwAuthenticate, key, clock);
    }

    /**
     * Returns a copy with another clock.
     *
     * @param c the clock
     * @return the options
     */
    public RequestOptions withClock(Clock c) {
        return new RequestOptions(allowedOrigins, allowCredentials, authorizationHeader, wwwAuthenticate, confirmKey, c);
    }
}
