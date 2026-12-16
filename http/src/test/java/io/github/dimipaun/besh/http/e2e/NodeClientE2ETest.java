package io.github.dimipaun.besh.http.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Runs the Node example client's tests ({@code examples/node}) against the real server through {@code BESH_URL},
 * including the download and the 428 retry after an invalid handle. Skips outside CI when Node is missing; with
 * {@code CI=true} a missing Node fails.
 */
class NodeClientE2ETest {
    /**
     * Fixtures the Node client cannot replay against the real engine: 02 and 04 (their scripts and a one-row upload
     * cannot give alice and bob; the fixtures still say {@code t2r --csv} without {@code --header}) and 07 (the engine
     * lists commands without descriptions); 15 and 16 need a 64-byte body limit and a held request. FixtureReplayTest
     * replays all 17. (--test-skip-pattern needs Node 22.1.)
     */
    private static final String SKIP = "02-missing-file|04-confirm|07-complete|15-too-large|16-too-many";

    @Test
    void nodeClientPassesAgainstTheRealServer() throws Exception {
        boolean ci = "true".equals(System.getenv("CI"));
        boolean node = hasNode();
        assertThat(node || !ci).as("CI=true requires node on the PATH").isTrue();
        assumeTrue(node, "node is not installed");
        Path root = Path.of(System.getProperty("besh.repoRoot"));
        Path log = Files.createTempFile("node-e2e", ".log");
        try (Demo demo = Demo.start(DefaultLimits.defaults(), Duration.ofMillis(1500))) {
            ProcessBuilder pb = new ProcessBuilder("node", "--test", "--test-skip-pattern=" + SKIP,
                    root.resolve("examples/node/besh.test.mjs").toString());
            pb.directory(root.toFile());
            pb.environment().put("BESH_URL", demo.base() + "/besh");
            pb.redirectErrorStream(true).redirectOutput(log.toFile());
            Process p = pb.start();
            boolean done = p.waitFor(180, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
            }
            assertThat(done && p.exitValue() == 0).as(Files.readString(log, StandardCharsets.UTF_8)).isTrue();
        } finally {
            Files.deleteIfExists(log);
        }
    }

    private static boolean hasNode() {
        try {
            Process p = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }
}
