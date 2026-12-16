package io.github.dimipaun.besh.http.docs;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.BaseCommand;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.engine.exec.VirtualThreadExecutor;
import io.github.dimipaun.besh.http.Besh;
import io.github.dimipaun.besh.http.protocol.request.RequestOptions;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.ContextPropagator;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/**
 * Compiles and runs the Java shown in README.md and docs/embedding.md. A snippet is the code between
 * {@code // snippet: name} and {@code // end snippet} lines in this file (dedented); every fenced java block in the
 * two docs must equal one snippet, and every snippet must appear in a doc, so neither side drifts.
 */
class DocSnippetsTest {
    private static final Path ROOT = Path.of(System.getProperty("besh.repoRoot"));
    private static final String SELF = "http/src/test/java/io/github/dimipaun/besh/http/docs/DocSnippetsTest.java";

    // snippet: greet
    @Command(name = "greet", description = "Say hello")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.RECORDS)
    public static class Greet implements ShellCommand {
        @Parameters(defaultValue = "world")
        String who;

        @Override
        public int run(Input in, Output out, Context ctx) {
            out.emit(Record.of("greeting", "hello " + who));
            return 0;
        }
    }
    // end snippet

    // snippet: report
    @Command(name = "report", description = "Print a line and a record")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.ANY)
    public static class Report extends BaseCommand {
        @Override
        protected int execute() {
            out("user %s", context.user());
            emit(Record.of("ok", true));
            return 0;
        }
    }
    // end snippet

    // snippet: auditor
    static class StdoutAuditor implements Auditor {
        @Override
        public void request(RequestEntry e) {
            System.out.printf("request user=%s status=%d%n", e.user(), e.status());
        }

        @Override
        public void command(CommandEntry e) {
            System.out.printf("command user=%s %s status=%d%n", e.user(), e.command(), e.status());
        }
    }
    // end snippet

    static ThreadLocal<String> probe; // the test's tenant, read by Probe (not shown in the docs)

    @Command(name = "tenant", description = "Print the propagated tenant")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.RECORDS)
    public static class Probe implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            out.emit(Record.of("tenant", String.valueOf(probe.get())));
            return 0;
        }
    }

    private static final byte[] KEY = "doc-snippet-key-not-secret-0123456789".getBytes(StandardCharsets.UTF_8);

    private static String post(int port, String script) throws Exception {
        HttpRequest r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/besh"))
                .header("Content-Type", "application/x-besh").header("Authorization", "Bearer change-me")
                .POST(HttpRequest.BodyPublishers.ofString("\n" + script)).build();
        return HttpClient.newHttpClient().send(r, HttpResponse.BodyHandlers.ofString()).body();
    }

    @Test
    void readmeQuickStart() throws Exception {
        assertThat(javaBlocks("README.md")).contains(snippets().get("quickstart"), snippets().get("greet"));
        // snippet: quickstart
        Shell shell = Shell.builder()
                .command(Greet.class)
                .authorizer(AllowListAuthorizer.of("greet"))
                .build();
        Besh besh = Besh.http(shell)
                .authenticator(h -> h.getOrDefault("Authorization", List.of()).contains("Bearer change-me")
                        ? Optional.of("alice") : Optional.empty());
        int port = besh.start();
        // end snippet
        try (besh) {
            assertThat(post(port, "greet")).contains("hello world").contains("\"status\":0");
            assertThat(post(port, "greet there")).contains("hello there");
            assertThat(post(port, "t2r")).as("not allow-listed commands are denied").doesNotContain("\"status\":0");
        }
    }

    @Test
    void embeddingWiring() throws Exception {
        // snippet: authorizer
        AllowListAuthorizer authorizer = AllowListAuthorizer.of("greet")
                .allowing("report", args -> args.isEmpty());
        // end snippet
        // snippet: limits
        DefaultLimits limits = DefaultLimits.builder()
                .maxExecutionTime(Duration.ofSeconds(5))
                .maxOutputBytes(1 << 20)
                .build();
        // end snippet
        // snippet: propagator
        ThreadLocal<String> tenant = new ThreadLocal<>();
        ContextPropagator propagator = task -> {
            String captured = tenant.get(); // runs on the request thread
            return () -> {
                tenant.set(captured);
                try {
                    task.run();
                } finally {
                    tenant.remove();
                }
            };
        };
        // end snippet
        // snippet: wiring
        Shell shell = Shell.builder()
                .command(Report.class)
                .authorizer(authorizer)
                .auditor(new StdoutAuditor())
                .limits(limits)
                .contextPropagator(propagator)
                .executor(new VirtualThreadExecutor(propagator, 64))
                .build();
        // end snippet
        // snippet: confirmkey
        byte[] key = KEY; // the same 32+ bytes on every node, from your secret store
        RequestOptions options = RequestOptions.defaults().withConfirmKey(key);
        // end snippet
        Besh besh = Besh.http(shell).options(options)
                .authenticator(h -> Optional.of("alice"));
        try (besh) {
            int port = besh.start();
            // the handler thread is the request thread: the authenticator runs there, so it sets the tenant
            probe = tenant;
            Shell probing = Shell.builder().command(Probe.class).authorizer(AllowListAuthorizer.of("tenant"))
                    .contextPropagator(propagator).executor(new VirtualThreadExecutor(propagator, 64)).build();
            try (Besh probeBesh = Besh.http(probing).authenticator(h -> {
                tenant.set("t1");
                return Optional.of("alice");
            })) {
                int probePort = probeBesh.start();
                assertThat(post(probePort, "tenant")).contains("\"tenant\":\"t1\"").doesNotContain("null");
            }
            String body = post(port, "report");
            assertThat(body).contains("user alice").contains("\"ok\":true").contains("\"status\":0");
            assertThat(post(port, "report extra")).as("args predicate").doesNotContain("\"ok\":true");
        } finally {
            tenant.remove();
            probe = null;
        }
    }

    // ---- extraction ----

    private static final Pattern MARK = Pattern.compile("^\\s*// snippet: (\\w+)\\s*$");

    private static Map<String, String> snippets() throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(ROOT.resolve(SELF));
        for (int i = 0; i < lines.size(); i++) {
            Matcher mm = MARK.matcher(lines.get(i));
            if (!mm.matches()) {
                continue;
            }
            List<String> body = new ArrayList<>();
            for (i++; !lines.get(i).strip().equals("// end snippet"); i++) {
                body.add(lines.get(i));
            }
            assertThat(m.put(mm.group(1), dedent(body))).as("duplicate snippet " + mm.group(1)).isNull();
        }
        return m;
    }

    private static String dedent(List<String> lines) {
        int indent = lines.stream().filter(l -> !l.isBlank()).mapToInt(l -> l.length() - l.stripLeading().length()).min().orElse(0);
        return String.join("\n", lines.stream().map(l -> l.isBlank() ? "" : l.substring(indent)).toList());
    }

    private static List<String> javaBlocks(String doc) throws IOException {
        List<String> blocks = new ArrayList<>();
        Matcher m = Pattern.compile("(?s)```java\\n(.*?)\\n```").matcher(Files.readString(ROOT.resolve(doc)));
        while (m.find()) {
            blocks.add(m.group(1));
        }
        return blocks;
    }

    @Test
    void everyJavaBlockInTheDocsIsASnippetAndEverySnippetIsShown() throws Exception {
        Map<String, String> snippets = snippets();
        List<String> shown = new ArrayList<>();
        for (String doc : List.of("README.md", "docs/embedding.md")) {
            List<String> blocks = javaBlocks(doc);
            assertThat(blocks).as(doc + " has java blocks").isNotEmpty();
            for (String b : blocks) {
                assertThat(snippets.values()).as(doc + " block matches no snippet:\n" + b).contains(b);
                shown.add(b);
            }
        }
        assertThat(shown).containsAll(snippets.values());
    }
}
