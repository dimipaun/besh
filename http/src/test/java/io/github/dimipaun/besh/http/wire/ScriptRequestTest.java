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

    @Test
    void nestedVarValuesAreCopiedDeeply() {
        java.util.List<Object> list = new java.util.ArrayList<>(java.util.List.of(1));
        Map<String, Object> rec = new HashMap<>();
        rec.put("l", list);
        var r = new ScriptRequest("", Map.of("v", rec), Map.of(), Set.of(), null, false, null);
        list.add(2);
        rec.put("k", 1);
        assertThat(r.vars().get("v")).isEqualTo(Map.of("l", java.util.List.of(1)));
    }

    @Test
    void endCopiesItsVars() {
        Map<String, Object> vars = new HashMap<>();
        vars.put("a", 1);
        var end = new Event.End(0, vars);
        vars.put("b", 2);
        assertThat(end.vars()).containsOnlyKeys("a");
    }

    private static Object nest(int containers) {
        Object o = "leaf";
        for (int i = 0; i < containers; i++) {
            o = i % 2 == 0 ? java.util.List.of(o) : Map.of("k", o);
        }
        return o;
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void sharedSubtreesStayShared() { // 2^30 logical leaves: expanding them ran the caller out of memory
        Object a = java.util.List.of();
        for (int i = 0; i < 30; i++) {
            a = java.util.List.of(a, a);
        }
        Map<String, Object> vars = new HashMap<>();
        vars.put("x", a);
        vars.put("y", a);
        var end = new Event.End(0, vars);
        assertThat(end.vars().get("x")).isSameAs(end.vars().get("y"));
        Object l = end.vars().get("x");
        for (int i = 0; i < 30; i++) {
            var pair = (java.util.List<?>) l;
            assertThat(pair.get(0)).as("level " + i).isSameAs(pair.get(1));
            l = pair.get(0);
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void aSharedNodeReusedDeeperThanTheCapIsRefused() { // d = [d, wrap^900(d)], 20 rounds: ~18000 levels
        Object d = java.util.List.of();
        for (int round = 0; round < 20; round++) {
            Object w = d;
            for (int i = 0; i < 900; i++) {
                w = java.util.List.of(w);
            }
            d = java.util.List.of(d, w);
        }
        Object deep = d;
        assertThatThrownBy(() -> new Event.End(0, Map.of("v", deep))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sharingWithinTheCapStaysShared() {
        Object leaf = nest(400);
        Object a = java.util.List.of(leaf, java.util.List.of(java.util.List.of(leaf)));
        var vars = new Event.End(0, Map.of("v", a)).vars();
        var l = (java.util.List<?>) vars.get("v");
        assertThat(((java.util.List<?>) ((java.util.List<?>) l.get(1)).get(0)).get(0)).isSameAs(l.get(0));
    }

    @Test
    void nestingAtTheCapIsCopied() {
        assertThat(new Event.End(0, Map.of("v", nest(ScriptRequest.MAX_DEPTH))).vars()).containsKey("v");
    }

    @Test
    void nestingOneOverTheCapIsRefused() {
        assertThatThrownBy(() -> new Event.End(0, Map.of("v", nest(ScriptRequest.MAX_DEPTH + 1))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nestingThreeThousandDeepIsRefusedNotAStackOverflow() { // runs on the normal test stack
        assertThatThrownBy(() -> new Event.End(0, Map.of("v", nest(3000)))).isInstanceOf(IllegalArgumentException.class);
    }
}
