package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.*;
import org.junit.jupiter.api.Test;

class VarNeverReparsedTest {
    Kit k = new Kit();

    @Test
    void scriptShapedValuesStayData() {
        k.denied.addAll(List.of("drop", "boom"));
        String evil = "x; drop && $(boom) | drop > out";
        k.run(Map.of("v", evil, "o", Map.of("f", "$(boom)")), Set.of(), p("rec", var("v"), var("o", "f")),
                p("echo", dq(l("pre "), v("v"))));
        assertThat(k.ran).containsExactly("rec [" + evil + ", $(boom)]", "echo [pre " + evil + "]");
        assertThat(k.authChecks).noneMatch(c -> c.contains(":drop") || c.contains(":boom"));
    }

    @Test
    void aVarCannotBecomeTheCommandWord() {
        // the AST has a literal command name only (F43); a variable of the same text is just an argument
        k.run(Map.of("c", "boom"), Set.of(), p("echo", var("c")));
        assertThat(k.ran).containsExactly("echo [boom]");
    }

    @Test
    void valuesAreNotPassedToTheAuthorizerAsCommands() {
        k.run(Map.of("c", "true"), Set.of(), p("echo", var("c")));
        assertThat(k.authChecks).containsExactly("alice:echo [true]");
    }
}
