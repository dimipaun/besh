package io.github.dimipaun.besh.http.wire;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * A parsed script request: the Besh header block and the script (docs/protocol.md, "Request").
 *
 * @param script the script text, exactly as typed
 * @param vars the {@code Var} headers: name to decoded JSON value
 * @param files the {@code File} headers: path to handle ({@code /dev/null} is the reserved discard)
 * @param flags the {@code Set} flags
 * @param confirmToken the {@code Confirm} token, or null
 * @param renderText true for {@code Render: text}
 * @param completeOffset the {@code Complete} cursor offset, or null when this is not a completion request
 */
public record ScriptRequest(String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
        String confirmToken, boolean renderText, Integer completeOffset) {

    /** Copies the collections so the record is immutable. */
    public ScriptRequest {
        vars = copy(vars);
        files = Map.copyOf(files);
        flags = Set.copyOf(flags);
    }

    /** Deep, unmodifiable copy of a JSON-like map; keeps nulls (Map.copyOf would reject {@code Var: x=null}) and order. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> copy(Map<String, Object> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(k, deep(v)));
        return Collections.unmodifiableMap(out);
    }

    @SuppressWarnings("unchecked")
    private static Object deep(Object v) {
        if (v instanceof Map<?, ?> m) {
            return copy((Map<String, Object>) m);
        }
        if (v instanceof java.util.List<?> l) {
            return Collections.unmodifiableList(l.stream().map(ScriptRequest::deep).collect(java.util.stream.Collectors.toList()));
        }
        return v;
    }
}
