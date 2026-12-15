package io.github.dimipaun.besh.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class DenyAllAuthorizerTest {
    private final DenyAllAuthorizer authorizer = new DenyAllAuthorizer();

    @Test
    void deniesEveryCommand() {
        assertThat(authorizer.mayRun("alice", "echo")).isFalse();
        assertThat(authorizer.mayRun("alice", "echo", List.of("hi"))).isFalse();
    }

    @Test
    void deniesNullsToo() {
        assertThat(authorizer.mayRun(null, null)).isFalse();
        assertThat(authorizer.mayRun(null, null, null)).isFalse();
    }
}
