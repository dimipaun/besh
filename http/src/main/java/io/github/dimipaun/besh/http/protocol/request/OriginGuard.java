package io.github.dimipaun.besh.http.protocol.request;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The CSRF boundary (F36): exact-string Origin allow-list, duplicates refused, and the CORS response headers. */
final class OriginGuard {
    private final Set<String> allowed;
    private final boolean credentials;
    private final boolean authorizationHeader;

    OriginGuard(RequestOptions o) {
        this.allowed = o.allowedOrigins();
        this.credentials = o.allowCredentials();
        this.authorizationHeader = o.authorizationHeader();
    }

    /**
     * Checks the Origin header.
     *
     * @param headers the case-insensitive header map
     * @return the origin to echo in CORS headers, or null when the request has none
     * @throws Refusal 403 for a repeated Origin, a {@code null} origin or one not on the list
     */
    String check(Map<String, List<String>> headers) {
        List<String> values = headers.get("Origin");
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1 || !allowed.contains(values.getFirst()) || values.getFirst().equals("null")) {
            throw Refusal.of(403, "origin not allowed");
        }
        return values.getFirst();
    }

    /** Returns the CORS headers every response to an allowed origin carries; empty for no origin. */
    Map<String, String> cors(String origin) {
        Map<String, String> h = new LinkedHashMap<>();
        if (origin != null) {
            h.put("Access-Control-Allow-Origin", origin);
            h.put("Vary", "Origin");
            h.put("Access-Control-Expose-Headers", "Retry-After, WWW-Authenticate");
            if (credentials) {
                h.put("Access-Control-Allow-Credentials", "true");
            }
        }
        return h;
    }

    Map<String, String> preflight(String origin) {
        Map<String, String> h = cors(origin);
        h.put("Access-Control-Allow-Methods", "POST");
        h.put("Access-Control-Allow-Headers", "Content-Type, Besh-Request-Id" + (authorizationHeader ? ", Authorization" : ""));
        h.put("Access-Control-Max-Age", "600");
        return h;
    }
}
