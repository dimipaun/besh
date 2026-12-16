package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VarRulesTest {
    private final Harness h = new Harness();

    private String err(String headers) {
        Harness.Result r = h.post(headers + "\n\nusers");
        assertThat(r.status()).as(headers).isEqualTo(400);
        assertThat(r.json().get("where").asText()).isEqualTo("header");
        return r.json().toString();
    }

    @Test
    void valuesAreJsonOfEveryShape() {
        h.post("Var: s=\"a b\"\nVar: n=1.5\nVar: i=7\nVar: t=true\nVar: z=null\nVar: l=[1,\"x\"]\nVar: r={\"k\":{\"j\":[]}}\n\nusers");
        Map<String, Object> v = h.service.lastPrepare.vars();
        assertThat(v).containsEntry("s", "a b").containsEntry("n", 1.5).containsEntry("i", 7).containsEntry("t", true)
                .containsEntry("z", null).containsEntry("l", List.of(1, "x")).containsEntry("r", Map.of("k", Map.of("j", List.of())));
    }

    @Test
    void duplicateAndIllegalNamesCarryPositionsRelativeToTheBody() {
        assertThat(err("Var: limit=1\nVar: limit=2")).isEqualTo(
                "{\"error\":\"duplicate Var: limit\",\"where\":\"header\",\"line\":2,\"column\":1}");
        assertThat(err("Var: 1x=2")).isEqualTo(
                "{\"error\":\"invalid Var name: 1x\",\"where\":\"header\",\"line\":1,\"column\":1}");
        err("Var: =1");
        err("Var: a-b=1");
        err("Var: é=1");
        err("Var: novalue");
    }

    @Test
    void nonJsonValuesAreRefused() {
        for (String v : List.of("", "abc", "{a:1}", "[1,", "1 2", "'x'", "NaN", "{\"a\":1,\"a\":2}", "\"unterminated")) {
            assertThat(err("Var: x=" + v)).as(v).contains("invalid Var value: x");
        }
    }

    @Test
    void nestingDepthCountsAgainstTheLimit() {
        Harness small = new Harness(DefaultLimits.builder().maxVarNestingDepth(3).build(), RequestOptions.defaults());
        assertThat(small.post("Var: x=[[[1]]]\n\nusers").status()).isEqualTo(200);
        assertThat(small.post("Var: x=[[[[1]]]]\n\nusers").status()).isEqualTo(400);
    }

    @Test
    void oversizeValueIsRefused() {
        Harness small = new Harness(DefaultLimits.builder().maxVariableBytes(10).build(), RequestOptions.defaults());
        assertThat(small.post("Var: x=\"" + "a".repeat(20) + "\"\n\nusers").status()).isEqualTo(400);
    }

    @Test
    void valueIsNeverReparsedAsScript() {
        h.post("Var: x=\"$(rm -rf /); drop-db\"\n\nusers");
        assertThat(h.service.lastPrepare.vars().get("x")).isEqualTo("$(rm -rf /); drop-db");
        assertThat(h.service.lastPrepare.script()).isEqualTo("users");
    }

    @Test
    void varsNeverChooseTheUser() {
        h.post("Var: user=\"root\"\nVar: USER=\"root\"\n\nusers");
        assertThat(h.service.lastPrepare.user()).isEqualTo("alice");
    }
}
