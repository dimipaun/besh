package io.github.dimipaun.besh;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Pins the release guards, which live only in text (release.yml, build.gradle.kts) and would otherwise
 * break silently. shortcut: text pins, not a nested Gradle run of the signing guard; RELEASING.md has the
 * manual two-line check. Upgrade if the guards move into code.
 */
class ReleaseWorkflowTest {
    private static final Path ROOT = Path.of(System.getProperty("besh.repoRoot"));
    private static final Path LIVE = ROOT.resolve(".github/workflows/release.yml");
    private static final Path PENDING = ROOT.resolve("docs/pending-workflows/release.yml");

    private static String live() throws IOException {
        return Files.readString(LIVE);
    }

    @Test
    void tagGuardAcceptsOnlyCanonicalVersionTags() throws IOException {
        Matcher m = Pattern.compile("=~ (\\^v\\S+\\$) \\]\\]").matcher(live());
        assertThat(m.find()).as("the tag guard regex").isTrue();
        Pattern tag = Pattern.compile(m.group(1)); // the bash ERE is also valid Java here
        for (String ok : List.of("v0.1.0", "v1.10.3", "v10.0.0", "v0.0.1")) {
            assertThat(tag.matcher(ok).matches()).as(ok).isTrue();
        }
        for (String bad : List.of("v01.2.3", "v1.02.3", "v1.2.03", "v00.0.0", "v1.2", "v1.2.3.4",
                "v1.2.3-rc1", "1.2.3", "v", "v1.2.x", "v1x2x3", "v1-2-3", "v1.2.3\n")) {
            assertThat(tag.matcher(bad).matches()).as(bad).isFalse();
        }
    }

    @Test
    void everyJobHasATimeout() throws IOException {
        String yml = live();
        long jobs = yml.lines().filter(l -> l.matches("    runs-on: .*")).count();
        long timeouts = yml.lines().filter(l -> l.matches("    timeout-minutes: [1-9][0-9]*")).count();
        assertThat(jobs).isGreaterThanOrEqualTo(2);
        assertThat(timeouts).isEqualTo(jobs);
    }

    @Test
    void publishIsGatedAndFailsClosedWithoutASigningKey() throws IOException {
        String yml = live();
        List<String> lines = yml.lines().toList();
        int publish = lines.indexOf("  publish:"), release = lines.indexOf("  release:");
        assertThat(publish).as("the publish job key").isNotNegative();
        assertThat(release).as("the release job key, after publish").isGreaterThan(publish);
        assertThat(lines.subList(publish, release).stream().map(l -> l.strip().replaceAll("\\s+#.*$", "")))
                .as("the publish job's own environment line, comment aside").contains("environment: release");
        // whole lines starting at the command, so a neutered guard (`|| true`, a comment) is noticed
        assertThat(yml.lines().map(String::strip)).contains(
                "git merge-base --is-ancestor \"$GITHUB_SHA\" origin/main || "
                        + "{ echo \"::error::tagged commit is not on main\"; exit 1; }",
                "[ -n \"$ORG_GRADLE_PROJECT_signingInMemoryKey\" ] || "
                        + "{ echo \"::error::SIGNING_IN_MEMORY_KEY secret is empty\"; exit 1; }");
        assertThat(yml).contains("cache-disabled: true");
        String build = Files.readString(ROOT.resolve("build.gradle.kts"));
        assertThat(build).contains("publishToMavenCentral(automaticRelease = false)");
        assertThat(build).contains("needs a non-empty signingInMemoryKey; refusing to build unsigned.");
        assertThat(build).contains("endsWith(\"-SNAPSHOT\")");
    }

    @Test
    void theReleaseBuildHasNodeForTheExampleClientTest() throws IOException {
        // GitHub sets CI=true, and NodeClientE2ETest fails under CI=true without node (22.13+).
        String yml = live();
        int node = yml.indexOf("actions/setup-node@");
        assertThat(node).as("a setup-node step").isPositive();
        List<String> lines = yml.lines().toList();
        int step = IntStream.range(0, lines.size()).filter(i -> lines.get(i).contains("actions/setup-node@")).findFirst().orElseThrow();
        assertThat(lines.subList(step + 1, step + 3).stream().map(String::strip)).as("the step's own with-block")
                .containsExactly("with:", "node-version: '22'");
        assertThat(lines.get(step + 3).strip()).as("no automatic npm caching in a release job").startsWith("package-manager-cache: false");
        assertThat(node).as("before the build").isLessThan(yml.indexOf("./gradlew build"));
    }

    @Test
    void thePendingCopyMatchesTheLiveWorkflow() throws IOException {
        assertThat(Files.readString(PENDING)).isEqualTo(live());
    }
}
