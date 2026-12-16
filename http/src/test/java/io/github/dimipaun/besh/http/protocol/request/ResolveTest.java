package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.http.wire.Event;
import java.util.List;
import org.junit.jupiter.api.Test;

class ResolveTest {
    private final Harness h = new Harness();

    private static String file(String path, String handleOrUrl) {
        return "File: " + path + "=" + handleOrUrl + "\n\ncat @" + path;
    }

    @Test
    void missingFileBecomes428WithMintedUploadAndNoStoreHeaders() {
        h.service.prepare = c -> new Prepared.Missing(List.of(new Item(Item.Kind.UPLOAD, "./a.csv", null),
                new Item(Item.Kind.VARIABLE, "limit", null)));
        Harness.Result r = h.post("\ncat @./a.csv");
        assertThat(r.status()).isEqualTo(428);
        assertThat(r.contentType()).isEqualTo("application/json");
        assertThat(r.headers()).containsEntry("Cache-Control", "no-store").containsEntry("Referrer-Policy", "no-referrer");
        var missing = r.json().get("missing");
        assertThat(missing.get(0).get("kind").asText()).isEqualTo("file");
        assertThat(missing.get(0).get("name").asText()).isEqualTo("./a.csv");
        String url = missing.get(0).get("upload").asText();
        assertThat(url).startsWith("https://host/stage/");
        assertThat(h.stager.validate("alice", io.github.dimipaun.besh.spi.FileStager.Direction.UPLOAD,
                url.substring(url.lastIndexOf('/') + 1))).isTrue();
        assertThat(missing.get(1).toString()).isEqualTo("{\"kind\":\"variable\",\"name\":\"limit\"}");
    }

    @Test
    void uploadedHandleIsPassedToPrepareAsAHandleNotAUrl() {
        String url = h.stager.mintUpload("alice").url();
        String handle = h.upload(url);
        assertThat(h.post(file("./a.csv", url)).status()).isEqualTo(200);
        assertThat(h.service.lastPrepare.files()).isEqualTo(java.util.Map.of("./a.csv", handle));
    }

    @Test
    void handleWhoseUploadHasNotLandedIsDroppedSoTheServiceAsksAgain() {
        String url = h.stager.mintUpload("alice").url();
        h.service.prepare = c -> c.files().isEmpty()
                ? new Prepared.Missing(List.of(new Item(Item.Kind.UPLOAD, "./a.csv", null))) : new Prepared.Ready();
        Harness.Result r = h.post(file("./a.csv", url));
        assertThat(r.status()).isEqualTo(428);
        assertThat(h.service.lastPrepare.files()).isEmpty();
        assertThat(r.json().get("missing").get(0).get("upload").asText()).isNotEqualTo(url);
    }

    @Test
    void unknownForeignWrongDirectionAndMalformedHandlesAre400WithFile() {
        String bobUrl = h.stager.mintUpload("bob").url();
        String download = h.stager.mintDownload("alice", "out.csv").url();
        for (String v : List.of("https://host/stage/not-minted", bobUrl, download, "ftp://host/x", "/etc/passwd",
                "file:///etc/passwd", "https://host", "https://host/", "relative/path", "https://host/a%zz", "")) {
            Harness.Result r = h.post(file("./a.csv", v));
            assertThat(r.status()).as(v).isEqualTo(400);
            assertThat(r.json().toString()).as(v).isEqualTo(
                    "{\"error\":\"invalid file handle for ./a.csv\",\"where\":\"header\",\"file\":\"./a.csv\"}");
        }
        assertThat(h.service.prepareCalls).isZero();
    }

    @Test
    void handleIsTheLastNonEmptySegmentIgnoringQueryAndFragment() {
        String url = h.stager.mintUpload("alice").url();
        String handle = h.upload(url);
        assertThat(h.post(file("./a.csv", url + "/?x=1#frag")).status()).isEqualTo(200);
        assertThat(h.service.lastPrepare.files().get("./a.csv")).isEqualTo(handle);
    }

    @Test
    void theHandlerNeverFetchesTheUrl() {
        // an unreachable host: a fetch would hang or throw; the answer is just a 400
        assertThat(h.post(file("./a.csv", "http://127.0.0.1:1/stage/x")).status()).isEqualTo(400);
        assertThat(h.post(file("./a.csv", "http://169.254.169.254/latest/meta-data/")).status()).isEqualTo(400);
    }

    @Test
    void deniedBeatsMissing() {
        h.service.prepare = c -> new Prepared.Denied(List.of("drop-db", "frobnicate"));
        Harness.Result r = h.post("\ncat @./x.csv | drop-db; frobnicate");
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.json().toString()).isEqualTo(
                "{\"error\":\"not available: drop-db, frobnicate\",\"denied\":[\"drop-db\",\"frobnicate\"]}");
    }

    @Test
    void invalidScriptIs400WithScriptPosition() {
        h.service.prepare = c -> new Prepared.Invalid("unterminated single quote", 1, 14);
        assertThat(h.post("\nusers | grep 'oops").json().toString()).isEqualTo(
                "{\"error\":\"unterminated single quote\",\"where\":\"script\",\"line\":1,\"column\":14}");
    }

    @Test
    void headerErrorBeatsDenied() {
        h.service.prepare = c -> new Prepared.Denied(List.of("x"));
        assertThat(h.post("Var: 1x=1\n\nx").status()).isEqualTo(400);
        assertThat(h.service.prepareCalls).isZero();
    }

    @Test
    void unauthenticatedGets401WithChallengeBeforeAnythingElse() {
        Harness.Result r = h.post(java.util.Map.of("Content-Type", List.of("application/x-besh")), "\nusers");
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.headers()).containsEntry("WWW-Authenticate", "Bearer");
        assertThat(h.service.prepareCalls).isZero();
        // a bad body is not even read: 401 outranks 413 and 400
        assertThat(h.post(java.util.Map.of("Content-Type", List.of("application/x-besh")), "garbage").status()).isEqualTo(401);
    }

    @Test
    void authenticatorSeesOnlyTransportHeaders() {
        // a Var named like a credential grants nothing: the user comes from the Authorization header alone
        h.post("Var: user=\"bob\"\nVar: Authorization=\"Bearer bob-token-not-secret\"\n\nusers");
        assertThat(h.service.lastPrepare.user()).isEqualTo("alice");
    }

    @Test
    void serviceFailureIs500WithoutEcho() {
        h.service.prepare = c -> {
            throw new IllegalStateException("secret detail");
        };
        Harness.Result r = h.post("\nusers");
        assertThat(r.status()).isEqualTo(500);
        assertThat(r.body()).doesNotContain("secret");
    }

    @Test
    void readyRunsAndSendsEnd() {
        h.post("Var: a=1\n\nusers");
        assertThat(h.sink.events()).containsExactly(new Event.End(0, java.util.Map.of("a", 1)));
    }
}
