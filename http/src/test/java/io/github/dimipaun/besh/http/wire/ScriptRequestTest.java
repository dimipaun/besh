package io.github.dimipaun.besh.http.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ScriptRequestTest {

    @Test
    void nullVarValuesSurviveTheCopy() {
        Map<String, Object> vars = new HashMap<>();
        vars.put("x", null);
        vars.put("n", 1);
        var r = new ScriptRequest("users", vars, Map.of(), Set.of(), null, false, null);
        vars.put("later", 2);
        assertThat(r.vars()).containsEntry("x", null).containsEntry("n", 1).doesNotContainKey("later");
        assertThatThrownBy(() -> r.vars().put("y", 1)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void varOrderIsKept() {
        Map<String, Object> vars = new java.util.LinkedHashMap<>();
        vars.put("z", 1);
        vars.put("a", 2);
        assertThat(new ScriptRequest("", vars, Map.of(), Set.of(), null, false, null).vars().keySet()).containsExactly("z", "a");
    }
}
