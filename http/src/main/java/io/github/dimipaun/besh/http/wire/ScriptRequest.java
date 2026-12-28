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
 * @param script the script text, exactly as typed; once the handler has turned a
 *     trailing {@code &} into {@code detach}, without it
 * @param vars the {@code Var} headers: name to decoded JSON value
 * @param files the {@code File} headers: path to handle ({@code /dev/null} is the reserved discard)
 * @param flags the {@code Set} flags
 * @param confirmToken the {@code Confirm} token, or null
 * @param renderText true for {@code Render: text}
 * @param completeOffset the {@code Complete} cursor offset, or null when this is not a completion request
 * @param detach true for {@code Detach: true} or a script that ended in {@code &}: the host runs the script later
 */
public record ScriptRequest(String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
        String confirmToken, boolean renderText, Integer completeOffset, boolean detach) {

    /** Deepest nesting {@link #copy} accepts; the depth limit of the JSON codec ({@code RecordJson.DEFAULT}). */
    public static final int MAX_DEPTH = 1000;

    /** Copies the collections so the record is immutable. */
    public ScriptRequest {
        vars = copy(vars);
        files = Map.copyOf(files);
        flags = Set.copyOf(flags);
    }

    /**
     * Creates a request without {@code Detach}.
     *
     * @param script the script text
     * @param vars the variables
     * @param files path to handle
     * @param flags the {@code Set} flags
     * @param confirmToken the token, or null
     * @param renderText true for {@code Render: text}
     * @param completeOffset the cursor offset, or null
     */
    public ScriptRequest(String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
            String confirmToken, boolean renderText, Integer completeOffset) {
        this(script, vars, files, flags, confirmToken, renderText, completeOffset, false);
    }

    /**
     * Deep, unmodifiable copy of a JSON-like map; keeps nulls (Map.copyOf would reject {@code Var: x=null}) and order.
     * A subtree reachable twice is copied once and stays shared, so a DAG costs its node count, not its logical size.
     *
     * @throws IllegalArgumentException if it nests deeper than {@link #MAX_DEPTH}
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> copy(Map<String, Object> m) {
        return (Map<String, Object>) deep(m, 0, new IdentityHashMap<>()).copy;
    }

    /** A copied node and its height: the most container levels below it (0 for a container with none). */
    private record Copied(Object copy, int height) {
    }

    private static Copied deep(Object v, int depth, Map<Object, Copied> done) {
        if (!(v instanceof Map<?, ?> || v instanceof List<?>)) {
            return new Copied(v, -1);
        }
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("value nested deeper than " + MAX_DEPTH);
        }
        Copied seen = done.get(v);
        if (seen != null) { // a shared node reused deeper must still fit under the cap
            if (depth + seen.height > MAX_DEPTH) {
                throw new IllegalArgumentException("value nested deeper than " + MAX_DEPTH);
            }
            return seen;
        }
        int[] height = {0};
        Object out;
        if (v instanceof Map<?, ?> m) {
            Map<Object, Object> c = new LinkedHashMap<>();
            m.forEach((k, x) -> c.put(k, child(x, depth, done, height)));
            out = Collections.unmodifiableMap(c);
        } else {
            List<Object> c = new ArrayList<>();
            for (Object x : (List<?>) v) {
                c.add(child(x, depth, done, height));
            }
            out = Collections.unmodifiableList(c);
        }
        Copied r = new Copied(out, height[0]);
        done.put(v, r); // after the fill, so a cycle recurses into the depth cap instead of looping
        return r;
    }

    private static Object child(Object x, int depth, Map<Object, Copied> done, int[] height) {
        Copied c = deep(x, depth + 1, done);
        height[0] = Math.max(height[0], c.height + 1);
        return c.copy;
    }
}
