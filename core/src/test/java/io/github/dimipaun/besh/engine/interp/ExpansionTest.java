package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ExpansionTest {
    Kit k = new Kit();

    @Test
    void variableNeverSplits() {
        k.run(Map.of("v", "a b  c"), Set.of(), p("echo", var("v")));
        assertThat(k.lines).containsExactly("a b  c");
        assertThat(k.ran).containsExactly("echo [a b  c]");
    }

    @Test
    void nonStringVariableKeepsItsJsonType() {
        k.run(Map.of("n", 42L, "m", Map.of("a", 1L)), Set.of(), p("rec", var("n"), var("m")));
        assertThat(k.records.get(0).fields().get("args")).isEqualTo(List.of(42L, Map.of("a", 1L)));
    }

    @Test
    void fieldAccess() {
        k.run(Map.of("o", Map.of("name", "bob", "role", Map.of("id", "x1"))), Set.of(),
                p("echo", var("o", "name"), var("o", "role", "id")));
        assertThat(k.lines).containsExactly("bob", "x1");
    }

    @Test
    void spreadFlattensAList() {
        k.run(Map.of("ids", List.of("a", 2L, "c")), Set.of(), p("rec", lit("x"), spread("ids")));
        assertThat(k.records.get(0).fields().get("args")).isEqualTo(List.of("x", "a", 2L, "c"));
    }

    @Test
    void spreadOfNonListIsAnError() {
        var r = k.run(Map.of("s", "str"), Set.of(), p("echo", spread("s")));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).anyMatch(e -> e.startsWith("1:") || e.matches("\\d+:\\d+: .*"));
        assertThat(k.ran).isEmpty();
    }

    @Test
    void concatenationAndDoubleQuotes() {
        k.run(Map.of("who", "bob"), Set.of(), p("echo", word(l("hi-"), v("who")), dq(l("a "), v("who"), l("!")), sq("$who")));
        assertThat(k.lines).containsExactly("hi-bob", "a bob!", "$who");
    }

    @Test
    void emptyStringStaysOneArgument() {
        k.run(Map.of("e", ""), Set.of(), p("rec", var("e")));
        assertThat(k.records.get(0).fields().get("args")).isEqualTo(List.of(""));
    }

    @Test
    void recordAndListLiteralsAreTypedArguments() {
        var rl = word(new RecordLiteral(List.of(new Entry(sq("k"), var("n"), pos())), pos()));
        var ll = word(new ListLiteral(List.of(lit("a"), var("n")), pos()));
        k.run(Map.of("n", 7L), Set.of(), p("rec", rl, ll));
        List<?> args = (List<?>) k.records.get(0).fields().get("args");
        assertThat(((Record) args.get(0)).fields()).isEqualTo(Map.of("k", 7L));
        assertThat(args.get(1)).isEqualTo(List.of("a", 7L));
    }

    @Test
    void statusVariable() {
        k.run(p("false"), p("echo", var("?")));
        assertThat(k.lines).containsExactly("1");
    }

    @Test
    void assignmentStoresAnyValue() {
        var r = k.run(set("x", lit("1")), set("y", var("x")));
        assertThat(r.variables()).containsEntry("y", "1");
    }

    @Test
    void variableTooLargeFailsClosed() {
        k.limits = io.github.dimipaun.besh.security.DefaultLimits.builder().maxVariableBytes(8).build();
        var r = k.run(set("x", lit("123456789012")));
        assertThat(r.status()).isNotZero();
        assertThat(r.variables()).doesNotContainKey("x");
        assertThat(k.errs).hasSize(1);
    }
}
