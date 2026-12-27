package io.github.dimipaun.besh.http.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Runs {@link DemoMain} as the process the JavaScript client's tests start. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD) // a blocked pipe read ignores interrupts
class DemoMainTest {
    private static final String ORIGIN = "http://localhost:1234";

    @Test
    void servesTheGivenOriginUntilStandardInputCloses() throws Exception {
        Process p = start("--origin", ORIGIN);
        try (BufferedReader out = p.inputReader()) {
            String url = url(out);
            assertThat(preflight(url, ORIGIN)).isEqualTo(204);
            assertThat(preflight(url, "http://localhost:4321")).isEqualTo(403);
            assertThat(p.isAlive()).isTrue();
            p.getOutputStream().close();
            assertThat(p.waitFor(20, TimeUnit.SECONDS)).as("exits when standard input closes").isTrue();
            assertThat(p.exitValue()).isZero();
            assertThat(out.readLine()).as("a second line").isNull();
        } finally {
            p.destroyForcibly();
        }
    }

    @Test
    void allowsNoOriginByDefault() throws Exception {
        Process p = start();
        try (BufferedReader out = p.inputReader()) {
            assertThat(preflight(url(out), ORIGIN)).isEqualTo(403);
        } finally {
            p.destroyForcibly();
        }
    }

    private static Process start(String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), DemoMain.class.getName()));
        command.addAll(List.of(args));
        return new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    private static String url(BufferedReader out) throws IOException {
        String line = out.readLine();
        assertThat(line).matches("BESH_URL=http://127\\.0\\.0\\.1:\\d+/besh");
        return line.substring("BESH_URL=".length());
    }

    private static int preflight(String url, String origin) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", origin).header("Access-Control-Request-Method", "POST").build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, BodyHandlers.discarding()).statusCode();
        }
    }
}
