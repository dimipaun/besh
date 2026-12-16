package io.github.dimipaun.besh.http.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Hitting the output limit ends the stream cleanly with the limit's err line: truncation must not break the chunked body. */
class OutputLimitE2ETest {

    @Test
    void outputLimitEndsTheStreamWithAnErrLine() throws Exception {
        for (long limit : new long[] {130, 150, 170, 200}) {
            try (Demo demo = Demo.start(DefaultLimits.builder().maxOutputBytes(limit).build(), Duration.ofMillis(100))) {
                HttpResponse<String> res = HttpClient.newHttpClient().send(
                        HttpRequest.newBuilder(URI.create(demo.base() + "/besh"))
                                .header("Authorization", Demo.TOKEN).header("Content-Type", "application/x-besh")
                                .POST(HttpRequest.BodyPublishers.ofString("\nusers"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(res.statusCode()).as("limit " + limit).isEqualTo(200);
                List<String> lines = res.body().lines().filter(l -> !l.isBlank()).toList();
                assertThat(lines.getLast()).as("limit " + limit + ": " + res.body())
                        .isEqualTo("{\"type\":\"err\",\"message\":\"output limit exceeded\"}");
            }
        }
    }
}
