package io.github.dimipaun.besh.http.wire;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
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

    /** Deepest nesting {@link #copy} accepts; the depth limit of the JSON codec ({@code RecordJson.DEFAULT}). */
    public static final int MAX_DEPTH = 1000;

    /** Copies the collections so the record is immutable. */
    public ScriptRequest {
        vars = copy(vars);
        files = Map.copyOf(files);
        flags = Set.copyOf(flags);
    }

    /**
     * Deep, unmodifiable copy of a JSON-like map; keeps nulls (Map.copyOf would reject {@code Var: x=null}) and order.
     * A subtree reachable twice is copied once and stays shared, so a DAG costs its node count, not its logical size.
     *
     * @throws IllegalArgumentException if it nests deeper than {@link #MAX_DEPTH}
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> copy(Map<String, Object> m) {
        return (Map<String, Object>) deep(m, 0, new IdentityHashMap<>());
    }

    private static Object deep(Object v, int depth, Map<Object, Object> done) {
        if (!(v instanceof Map<?, ?> || v instanceof List<?>)) {
            return v;
        }
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("value nested deeper than " + MAX_DEPTH);
        }
        Object seen = done.get(v);
        if (seen != null) {
            return seen;
        }
        Object out;
        if (v instanceof Map<?, ?> m) {
            Map<Object, Object> c = new LinkedHashMap<>();
            m.forEach((k, x) -> c.put(k, deep(x, depth + 1, done)));
            out = Collections.unmodifiableMap(c);
        } else {
            List<Object> c = new ArrayList<>();
            for (Object x : (List<?>) v) {
                c.add(deep(x, depth + 1, done));
            }
            out = Collections.unmodifiableList(c);
        }
        done.put(v, out); // after the fill, so a cycle recurses into the depth cap instead of looping
        return out;
    }
}
