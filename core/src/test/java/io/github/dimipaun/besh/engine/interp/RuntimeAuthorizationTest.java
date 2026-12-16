package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.*;
import org.junit.jupiter.api.Test;

import io.github.dimipaun.besh.api.InputKind;

class RuntimeAuthorizationTest {
    Kit k = new Kit();

    @Test
    void everyCommandIsCheckedWithResolvedArgsBeforeItRuns() {
        k.run(Map.of("v", "val"), Set.of(), pipe(cmd("rec", var("v")), cmd("cat")));
        assertThat(k.authChecks).containsExactly("alice:rec [val]", "alice:cat []");
    }

    @Test
    void deniedCommandDoesNotRunAndLooksLikeAnUnknownOne() {
        k.denied.add("echo");
        var r = k.run(p("echo", lit("x")), p("nosuch"));
        assertThat(k.ran).isEmpty();
        assertThat(r.status()).isEqualTo(127);
        assertThat(k.errs).hasSize(2);
        assertThat(k.errs.get(0).replaceAll("^\\d+:\\d+: ", "").replace("echo", "N"))
                .isEqualTo(k.errs.get(1).replaceAll("^\\d+:\\d+: ", "").replace("nosuch", "N"));
    }

    @Test
    void aDeniedStageRunsNothingInThePipeline() {
        k.denied.add("cat");
        k.run(pipe(cmd("echo", lit("x")), cmd("cat")));
        assertThat(k.ran).isEmpty();
        assertThat(k.lines).isEmpty();
    }

    @Test
    void eachCommandIsAuditedWithResolvedArgsAndStatus() {
        k.run(Map.of("v", 5L), Set.of(), p("echo", var("v")), p("false"));
        assertThat(k.audit).hasSize(2);
        assertThat(k.audit.get(0).command()).isEqualTo("echo");
        assertThat(k.audit.get(0).args()).isEqualTo(List.of(5L));
        assertThat(k.audit.get(0).user()).isEqualTo("alice");
        assertThat(k.audit.get(1).status()).isEqualTo(1);
    }

    @Test
    void uncheckedFailureBecomesAFixedMessage() {
        var r = k.run(p("boom"));
        assertThat(r.status()).isEqualTo(1);
        assertThat(String.join("|", k.errs)).contains("boom: command failed").doesNotContain("secret-detail");
        assertThat(k.audit.get(0).status()).isEqualTo(1);
    }

    @Test
    void expressionFailureIsFixedTextToo() {
        k.limits = DefaultLimits.builder().maxRegexInputLength(5).build();
        k.def("filt", (in, out, ctx, a) -> {
            ctx.expressions().compile("s matches 'a+'", ctx.variables()).test(Record.of("s", "aaaaaaaaaa"));
            return 0;
        });
        var r = k.run(p("filt"));
        assertThat(r.status()).isEqualTo(1);
        assertThat(k.errs.get(0)).contains("filt: expression limit");
    }

    @Test
    void expressionsSeeTheStageVariables() {
        boolean[] seen = {false};
        k.def("filt", (in, out, ctx, a) -> {
            seen[0] = ctx.expressions().compile("n == $v", ctx.variables()).test(Record.of("n", "bob"));
            return 0;
        });
        k.run(Map.of("v", "bob"), Set.of(), p("filt"));
        assertThat(seen[0]).isTrue();
    }

    @Test
    void bindFailureDoesNotEchoTheBinder() {
        var interp = new Interpreter(new io.github.dimipaun.besh.api.CommandRegistry() {
            public java.util.Collection<io.github.dimipaun.besh.api.CommandInfo> commands() { return List.of(); }
            public Optional<io.github.dimipaun.besh.api.CommandInfo> find(String n) {
                return Optional.of(new io.github.dimipaun.besh.api.CommandInfo(n, List.of(), InputKind.ANY, io.github.dimipaun.besh.api.OutputKind.ANY, Optional.empty()));
            }
            public io.github.dimipaun.besh.api.ShellCommand instantiate(String n, List<Object> a) { throw new IllegalArgumentException("secret-arg " + a); }
        }, k.executor, k.stager, k.authorizer, k.auditor, k.limits);
        var r = interp.run(script(p("x", lit("secret-arg"))), new Interpreter.Request("alice", Map.of(), Map.of(), Set.of(),
                java.time.Instant.now().plusSeconds(60), () -> false), k.out);
        assertThat(r.status()).isNotZero();
        assertThat(String.join("", k.errs)).doesNotContain("secret-arg").contains("invalid arguments");
    }
}
