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
        vars = Collections.unmodifiableMap(new LinkedHashMap<>(vars)); // Map.copyOf would reject a null value (Var: x=null)
        files = Map.copyOf(files);
        flags = Set.copyOf(flags);
    }
}
