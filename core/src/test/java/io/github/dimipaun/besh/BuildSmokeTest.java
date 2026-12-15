package io.github.dimipaun.besh;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BuildSmokeTest {
    @Test
    void testPathsAreRootRelative() {
        assertThat(System.getProperty("besh.repoRoot")).isNotBlank();
        assertThat(System.getProperty("besh.fixtures")).endsWith("docs/protocol/fixtures");
    }
}
