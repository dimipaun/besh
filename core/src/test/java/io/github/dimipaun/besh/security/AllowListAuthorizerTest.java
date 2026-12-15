package io.github.dimipaun.besh.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class AllowListAuthorizerTest {
    @Test
    void allowsListedNamesOnly() {
        var a = AllowListAuthorizer.of("echo", "count");
        assertThat(a.mayRun("u", "echo")).isTrue();
        assertThat(a.mayRun("u", "echo", List.of("x"))).isTrue();
        assertThat(a.mayRun("u", "drop-db")).isFalse();
        assertThat(a.mayRun("u", "drop-db", List.of())).isFalse();
    }

    @Test
    void emptyListDeniesEverything() {
        assertThat(AllowListAuthorizer.of().mayRun("u", "echo")).isFalse();
    }

    @Test
    void nameMatchIsExact() {
        var a = AllowListAuthorizer.of("echo");
        assertThat(a.mayRun("u", "Echo")).isFalse();
        assertThat(a.mayRun("u", "echo ")).isFalse();
        assertThat(a.mayRun("u", null)).isFalse();
        assertThat(a.mayRun("u", null, List.of())).isFalse();
    }

    @Test
    void predicateGuardsRunTimeOnly() {
        var a = AllowListAuthorizer.of().allowing("rm", args -> args.equals(List.of("tmp")));
        assertThat(a.mayRun("u", "rm")).isTrue(); // arguments unknown at plan time
        assertThat(a.mayRun("u", "rm", List.of("tmp"))).isTrue();
        assertThat(a.mayRun("u", "rm", List.of("/"))).isFalse();
    }

    @Test
    void throwingPredicateOrNullArgsDeny() {
        var a = AllowListAuthorizer.of().allowing("rm", args -> {
            throw new IllegalStateException("boom");
        });
        assertThat(a.mayRun("u", "rm", List.of("x"))).isFalse();
        assertThat(AllowListAuthorizer.of().allowing("rm", args -> true).mayRun("u", "rm", null)).isFalse();
    }

    @Test
    void allowingReturnsANewInstance() {
        var base = AllowListAuthorizer.of("echo");
        var more = base.allowing("count");
        assertThat(base.mayRun("u", "count")).isFalse();
        assertThat(more.mayRun("u", "count")).isTrue();
    }
}
