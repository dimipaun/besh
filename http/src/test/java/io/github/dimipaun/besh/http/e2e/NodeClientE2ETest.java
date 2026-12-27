package io.github.dimipaun.besh.http.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the tests of the Node example client ({@code examples/node}). Through {@code BESH_URL} they also run a script, an
 * upload, a download and a confirmation against the real server; the client's own {@code demo.test.mjs} replays the
 * fixtures against it. {@code npm ci} takes {@code besh-client} from the npm registry, in a copy of the files, so that
 * the checkout stays as it is. Skips outside CI when Node or npm is missing; with {@code CI=true} that fails. A failed
 * {@code npm ci} always fails.
 */
class NodeClientE2ETest {
    @TempDir
    Path dir;

    @Test
    void nodeClientPassesAgainstTheRealServer() throws Exception {
        boolean ci = "true".equals(System.getenv("CI"));
        boolean node = has("node") && has("npm");
        assertThat(node || !ci).as("CI=true requires node and npm on the PATH").isTrue();
        assumeTrue(node, "node or npm is not installed");
        // The layout of the repository, because the tests import support.mjs and it reads the fixtures by relative path.
        for (String path : List.of("examples/node", "client/test/support.mjs", "docs/protocol/fixtures")) {
            copy(Path.of(System.getProperty("besh.repoRoot")), path);
        }
        try (Demo demo = Demo.start(DefaultLimits.defaults(), Duration.ofMillis(1500))) {
            run(demo, "npm", "ci", "--ignore-scripts");
            run(demo, "node", "--test");
        }
    }

    /** Copies a file or a folder of the repository to the same place in the temporary folder, without {@code node_modules}. */
    private void copy(Path root, String path) throws IOException {
        try (Stream<Path> files = Files.walk(root.resolve(path))) {
            for (Path file : files.filter(Files::isRegularFile).map(root::relativize).toList()) {
                if (!file.startsWith("examples/node/node_modules")) {
                    Files.createDirectories(dir.resolve(file).getParent());
                    Files.copy(root.resolve(file), dir.resolve(file));
                }
            }
        }
    }

    private void run(Demo demo, String... command) throws Exception {
        Path log = dir.resolve(command[0] + ".log");
        ProcessBuilder pb = new ProcessBuilder(command).directory(dir.resolve("examples/node").toFile());
        pb.environment().put("BESH_URL", demo.base() + "/besh");
        Process p = pb.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean done = p.waitFor(180, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly().waitFor();
        }
        assertThat(done && p.exitValue() == 0).as(String.join(" ", command) + (done ? "\n" : " timed out after 180 s\n") + Files.readString(log, StandardCharsets.UTF_8)).isTrue();
    }

    private static boolean has(String program) {
        try {
            Process p = new ProcessBuilder(program, "--version").redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }
}
