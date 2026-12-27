package io.github.dimipaun.besh.http.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.BaseCommand;
import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService;
import io.github.dimipaun.besh.engine.exec.VirtualThreadExecutor;
import io.github.dimipaun.besh.http.Besh;
import io.github.dimipaun.besh.http.protocol.request.RequestOptions;
import io.github.dimipaun.besh.record.RecordJson;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.Authenticator;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.ContextPropagator;
import io.github.dimipaun.besh.spi.Detacher;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.spi.ParsePolicy;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * Compiles and runs the Java shown in README.md, docs/embedding.md and docs/agents.md. A snippet is the code between
 * {@code // snippet: name} and {@code // end snippet} lines in this file (dedented); every fenced java block in the
 * three docs must equal one snippet, and every snippet must appear in a doc, so neither side drifts.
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

    // snippet: confirmwhen
    @Command(name = "company", description = "Show or remove companies")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.TEXT)
    public static class Company implements ShellCommand, ConfirmWhen {
        @Option(names = "--remove") boolean remove;
        @Option(names = "--dry-run") boolean dryRun;
        @Parameters(arity = "1..*") List<String> ids;

        @Override
        public Optional<String> confirmPrompt() {
            return remove && !dryRun ? Optional.of("Remove " + String.join(", ", ids) + "?") : Optional.empty();
        }

        @Override
        public int run(Input in, Output out, Context ctx) {
            ids.forEach(id -> out.print((remove && !dryRun ? "removed " : "company ") + id));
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

    // snippet: parsepolicy
    /** Keeps the option spellings the users of the old shell type. */
    static class OldSpellings implements ParsePolicy {
        @Override
        public void configure(CommandLine commandLine) {
            commandLine.setCaseInsensitiveEnumValuesAllowed(true); // -t info for the constant INFO
            commandLine.setOverwrittenOptionsAllowed(true);        // the last --name wins
        }

        private static final Map<String, String> OLD_NAMES = Map.of("-dry-run", "--dry-run");

        /** Replaces the old option names; everything after a literal "--" stays as it is. */
        @Override
        public List<Object> rewrite(CommandSpec spec, List<Object> args) {
            List<Object> result = new ArrayList<>(args); // not List.copyOf: an argument may be null
            for (int i = 0; i < result.size() && !"--".equals(result.get(i)); i++) {
                if (result.get(i) instanceof String s) {
                    result.set(i, OLD_NAMES.getOrDefault(s, s));
                }
            }
            return result;
        }

        /** Names an unknown option; other errors, and text that could be a value, keep "invalid arguments". */
        @Override
        public String describe(CommandLine.ParameterException error) {
            return error instanceof CommandLine.UnmatchedArgumentException e && e.getUnmatched().get(0).matches("--[a-z][a-z-]*")
                    ? "unknown option " + e.getUnmatched().get(0) : null;
        }
    }
    // end snippet

    enum Level { INFO, WARN }

    /** A host command with a built-in's name and an alias (not shown in the docs). */
    @Command(name = "group", aliases = "grp")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.TEXT)
    public static class HostGroup implements ShellCommand {
        @Option(names = "-t") Level level;
        @Option(names = "--name") String name;
        @Option(names = "--dry-run") boolean dryRun;
        @Parameters(arity = "0..*") List<String> rest = List.of();

        @Override
        public int run(Input in, Output out, Context ctx) {
            out.print(level + " " + name + " " + dryRun + " " + rest);
            return 0;
        }
    }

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
        return postBody(port, "\n" + script);
    }

    private static String postBody(int port, String body) throws Exception {
        HttpRequest r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/besh"))
                .header("Content-Type", "application/x-besh").header("Authorization", "Bearer change-me")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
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

    @Test
    void embeddingParsePolicyAndRename() throws Exception {
        assertThat(javaBlocks("docs/embedding.md")).contains(snippets().get("parsepolicy"), snippets().get("rename"));
        Authorizer authorizer = AllowListAuthorizer.of("group", "group-by", "echo");
        // snippet: rename
        Shell shell = Shell.builder()
                .command(HostGroup.class)            // @Command(name = "group", aliases = "grp")
                .renameBuiltin("group", "group-by")
                .parsePolicy(new OldSpellings())
                .authorizer(authorizer)              // sees "group" and "group-by", never "grp"
                .build();
        // end snippet
        try (Besh besh = Besh.http(shell).authenticator(h -> Optional.of("alice"))) {
            int port = besh.start();
            assertThat(post(port, "group -t info --name a --name b -dry-run x")).contains("INFO b true [x]");
            assertThat(post(port, "grp -- -dry-run")).contains("null null false [-dry-run]");
            assertThat(post(port, "group --name=-dry-run")).contains("null -dry-run false []");
            assertThat(post(port, "group -- -name -t")).contains("null null false [-name, -t]");
            assertThat(post(port, "group -name x")).as("not an old name, so not turned into --name")
                    .contains("group: invalid arguments");
            assertThat(post(port, "grp --bogus")).contains("group: unknown option --bogus");
            assertThat(post(port, "grp --bogus=hidden")).contains("group: invalid arguments").doesNotContain("hidden");
            assertThat(post(port, "grp -t nope")).contains("group: invalid arguments").doesNotContain("nope");
            assertThat(post(port, "echo {\"r\": \"a\"} | group-by r")).contains("\"count\":1");
        }
    }

    /** The cases of the table in embedding.md, "Confirmation that depends on the options". */
    @Test
    void embeddingConfirmWhen() throws Exception {
        assertThat(javaBlocks("docs/embedding.md")).contains(snippets().get("confirmwhen"));
        String generic = "company: arguments are computed while running; it may need confirmation";
        AllowListAuthorizer rules = AllowListAuthorizer.of("echo")
                .allowing("company", args -> !args.contains("7"));
        Shell shell = Shell.builder().command(Company.class).authorizer(rules).build();
        try (Besh besh = Besh.http(shell).authenticator(h -> Optional.of("alice"))) {
            int port = besh.start();
            assertThat(post(port, "company 5; company --remove --dry-run 5")).contains("\"status\":0");
            assertThat(post(port, "company --remove 5")).contains("\"prompt\":\"Remove 5?\"");
            assertThat(post(port, "company --remove $(echo 5)")).contains("\"prompt\":\"Remove <computed>?\"");
            assertThat(post(port, "company --remove ...$(echo 5)")).contains("\"prompt\":\"" + generic + "\"");
            assertThat(post(port, "company --remove 7")).contains("\"prompt\":\"company: it may need confirmation\"");
            assertThat(post(port, "company $(echo --remove) 5"))
                    .contains("an argument computed while running must not start with '-'").contains("\"status\":125");
        }
    }

    // snippet: jobs
    /** Your storage for finished jobs. */
    interface JobStore {
        void save(String id, String user, String output, int status); // status -1: the run failed without a result
    }

    /**
     * Runs detached scripts, two at a time. Waiting jobs are only in memory, so a restart loses them. It does NOT refuse
     * duplicates: a request that a client repeats without the same request id becomes a second job. It has no limit per
     * user either: one user can fill the queue, and everyone else then gets a 500.
     */
    static class BackgroundJobs implements Detacher, AutoCloseable {
        private final ShellService shell; // same commands, policy and authorizer as the shell that serves the requests
        private final JobStore store;
        private final ExecutorService workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(100)); // when it is full, detach throws and the client gets a 500

        BackgroundJobs(ShellService shell, JobStore store) {
            this.shell = shell;
            this.store = store;
        }

        @Override
        public String detach(String user, String script, Map<String, Object> vars, Set<String> flags) {
            String id = UUID.randomUUID().toString();
            workers.execute(() -> {
                JobOutput output = new JobOutput();
                try {
                    // confirmed = true is right only because besh handed this exact script to detach
                    shell.run(user, script, vars, Map.of(), flags, true, output);
                } finally {
                    Thread.interrupted(); // a cancelled run leaves the flag set, which could break the save
                    store.save(id, user, output.text.toString(), output.status);
                }
            });
            return id;
        }

        @Override
        public void close() {
            workers.shutdownNow(); // drops the waiting jobs and interrupts the running ones
        }
    }

    /** Keeps the first million characters of a job's output and drops the rest; the job itself goes on. */
    static class JobOutput implements ResultSink {
        private static final int MAX_CHARS = 1_000_000;
        final StringBuilder text = new StringBuilder();
        int status = -1;

        private void add(String line) {
            int room = MAX_CHARS - text.length();
            text.append(line, 0, Math.min(line.length(), room));
            if (text.length() < MAX_CHARS) {
                text.append('\n');
            }
        }

        @Override
        public boolean record(Record record) {
            add(RecordJson.toJson(record));
            return true;
        }

        @Override
        public void error(String message) {
            add("error: " + message);
        }

        @Override
        public void file(String name, String downloadUrl) {
            // never called: a detached script cannot use @path
        }

        @Override
        public void end(int status, Map<String, Object> variables) {
            this.status = status;
        }
    }
    // end snippet

    private record Saved(String id, String user, String output, int status) {
    }

    @Test
    void embeddingBackgroundJobs() throws Exception {
        assertThat(javaBlocks("docs/embedding.md")).contains(snippets().get("jobs"), snippets().get("jobwiring"));
        Authorizer authorizer = AllowListAuthorizer.of("company");
        Authenticator authenticator = h -> Optional.of("alice");
        var saved = new CompletableFuture<Saved>();
        JobStore store = (id, user, output, status) -> saved.complete(new Saved(id, user, output, status));
        // snippet: jobwiring
        Function<Limits, Shell> shells = limits -> Shell.builder() // one recipe, so the two differ only in their limits
                .command(Company.class)
                .authorizer(authorizer)
                .limits(limits)
                .build();
        Shell shell = shells.apply(DefaultLimits.defaults());
        Shell jobShell = shells.apply(DefaultLimits.builder().maxExecutionTime(Duration.ofHours(2)).build());
        BackgroundJobs jobs = new BackgroundJobs(jobShell, store);
        Besh besh = Besh.http(shell).authenticator(authenticator).detacher(jobs);
        // end snippet
        try (besh; jobs) {
            int port = besh.start();
            String asked = postBody(port, "Var: id=5\nDetach: true\n\ncompany --remove $id");
            assertThat(asked).contains("\"prompt\":\"Remove 5?\"");
            String token = asked.replaceAll("(?s).*\"token\":\"([^\"]+)\".*", "$1");
            assertThat(saved).isNotDone();
            String queued = postBody(port, "Var: id=5\nDetach: true\nConfirm: " + token + "\n\ncompany --remove $id");
            Saved job = saved.get(40, TimeUnit.SECONDS);
            assertThat(queued).contains("{\"type\":\"detached\",\"id\":\"" + job.id() + "\"}").doesNotContain("removed");
            assertThat(job).isEqualTo(new Saved(job.id(), "alice", "{\"line\":\"removed 5\"}\n", 0));
        }
    }

    @Test
    void theQueueOfTheExampleIsBoundedAndACancelledJobIsSavedWithoutTheInterrupt() throws Exception {
        var running = new CountDownLatch(2);
        ShellService untilInterrupted = new ShellService() {
            @Override
            public void run(String user, String script, Map<String, Object> vars, Map<String, String> files,
                    Set<String> flags, boolean confirmed, ResultSink sink) {
                running.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); // as Shell.run leaves it
                }
            }

            @Override
            public Prepared prepare(String user, String script, Map<String, Object> vars, Map<String, String> files,
                    Set<String> flags, boolean confirmed) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Completion complete(String user, String line, int cursor, Map<String, Object> vars) {
                throw new UnsupportedOperationException();
            }
        };
        var interruptedInSave = new LinkedBlockingQueue<Boolean>();
        try (var jobs = new BackgroundJobs(untilInterrupted,
                (id, user, output, status) -> interruptedInSave.add(Thread.currentThread().isInterrupted()))) {
            for (int i = 0; i < 102; i++) { // two run and a hundred wait
                jobs.detach("alice", "x", Map.of(), Set.of());
            }
            assertThatThrownBy(() -> jobs.detach("bob", "x", Map.of(), Set.of()))
                    .isInstanceOf(RejectedExecutionException.class);
            assertThat(running.await(40, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(interruptedInSave.poll(40, TimeUnit.SECONDS)).isFalse();
        assertThat(interruptedInSave.poll(40, TimeUnit.SECONDS)).isFalse();
    }

    @Test
    void theJobOutputOfTheExampleIsBounded() {
        JobOutput output = new JobOutput();
        for (int i = 0; i < 5; i++) {
            assertThat(output.record(Record.text("x".repeat(300_000)))).isTrue();
            output.error("y".repeat(300_000));
        }
        assertThat(output.text).hasSize(1_000_000);
    }

    // snippet: roleauthorizer
    /** Your existing permission model, seen through one method. It must answer from memory (a cache), not a remote call. */
    interface PermissionDirectory {
        Set<String> commandsFor(String user); // the command names this user's roles grant; empty if unknown
    }

    static final class RoleAuthorizer implements Authorizer {
        private final PermissionDirectory directory;

        RoleAuthorizer(PermissionDirectory directory) {
            this.directory = directory;
        }

        /** Plan-time: is the command allowed for this user at all? Also filters completion. */
        @Override
        public boolean mayRun(String user, String command) {
            if (user == null || command == null) {
                return false;
            }
            try {
                return directory.commandsFor(user).contains(command);
            } catch (RuntimeException e) {
                return false; // deny by default
            }
        }

        /**
         * Asked while planning, when the arguments are known then, and always before the command runs. Gets the RAW
         * tokens after expansion, options included (`head -n 2` arrives as ["-n", "2"]). Values can be String, Integer,
         * Long, Double, Boolean, null, Map or List; accept only the types you expect. A command's own options are its
         * contract; this is where you enforce per-user limits. No rule: denied.
         */
        @Override
        public boolean mayRun(String user, String command, List<Object> args) {
            if (args == null || !mayRun(user, command)) {
                return false;
            }
            try {
                return ARGS.getOrDefault(command, a -> false).test(args);
            } catch (RuntimeException e) {
                return false;
            }
        }

        // One rule per command; write the rule each command needs. Here: greet takes one plain word, head takes -n and 1-2 digits.
        private static final Map<String, Predicate<List<Object>>> ARGS = Map.of(
                "greet", a -> a.size() <= 1 && a.stream().allMatch(x -> x instanceof String s && s.matches("\\w{1,64}")),
                "head", a -> a.size() == 2 && "-n".equals(a.get(0))
                        && (a.get(1) instanceof String || a.get(1) instanceof Integer)
                        && String.valueOf(a.get(1)).matches("\\d{1,2}"));
    }
    // end snippet

    @Test
    void agentGuideAuthorizer() throws Exception {
        assertThat(javaBlocks("docs/agents.md")).contains(snippets().get("roleauthorizer"), snippets().get("agentwiring"),
                snippets().get("authorizertest"));
        // snippet: authorizertest
        Authorizer authorizer = new RoleAuthorizer(user -> "alice".equals(user) ? Set.of("greet", "echo", "head") : Set.of());
        assertThat(authorizer.mayRun("alice", "greet")).isTrue();
        assertThat(authorizer.mayRun("alice", "echo", List.of("hi"))).isFalse(); // allowed by name, but no argument rule
        assertThat(authorizer.mayRun("alice", "report")).isFalse(); // not granted
        assertThat(authorizer.mayRun("alice", "greet", List.of("-rf"))).isFalse(); // fails greet's rule
        assertThat(authorizer.mayRun("alice", "greet", List.of("there"))).isTrue();
        assertThat(authorizer.mayRun("alice", "greet", null)).isFalse(); // null arguments
        assertThat(authorizer.mayRun("alice", "head", List.of("-n", "2"))).isTrue();
        assertThat(authorizer.mayRun("alice", "head", List.of("-n", 2))).isTrue(); // a number from a variable
        assertThat(authorizer.mayRun("alice", "head", List.of("-n", 2.0))).isFalse(); // only String and Integer pass
        assertThat(authorizer.mayRun("alice", "head", List.of("-n", Map.of("k", 1)))).isFalse(); // a record
        assertThat(authorizer.mayRun("alice", "head", List.of("-n", List.of(2)))).isFalse(); // a list
        assertThat(authorizer.mayRun("alice", "head", List.of("-n", new StringBuilder("2")))).isFalse(); // a type nobody expects, whose toString looks right
        assertThat(authorizer.mayRun(null, "greet")).isFalse(); // no user
        assertThat(authorizer.mayRun("mallory", "greet")).isFalse(); // unknown user
        Authorizer broken = new RoleAuthorizer(user -> {
            throw new IllegalStateException("directory down");
        });
        assertThat(broken.mayRun("alice", "greet")).isFalse(); // a failing lookup denies
        // end snippet
        PermissionDirectory directory = user -> "alice".equals(user) ? Set.of("report") : Set.of();
        Authenticator hostAuth = h -> Optional.of("alice"); // stands in for your real authentication
        // snippet: agentwiring
        Shell shell = Shell.builder()
                .command(Greet.class)
                .authorizer(new RoleAuthorizer(directory))
                .build();
        Besh besh = Besh.http(shell).authenticator(hostAuth);
        int port = besh.start();
        // end snippet
        try (besh) {
            String denied = post(port, "greet");
            assertThat(denied).doesNotContain("\"status\":0");
            assertThat(denied.replace("greet", "X")).as("denied looks like unknown")
                    .isEqualTo(post(port, "nosuchcmd").replace("nosuchcmd", "X"));
        }
    }


    @Test
    void agentGuideAuthorizerThroughTheRealShell() throws Exception {
        PermissionDirectory directory = user -> "alice".equals(user) ? Set.of("greet", "head", "echo") : Set.of();
        Shell shell = Shell.builder().command(Greet.class).authorizer(new RoleAuthorizer(directory)).build();
        try (Besh besh = Besh.http(shell).authenticator(h -> Optional.of("alice"))) {
            int port = besh.start();
            String ok = post(port, "greet there | head -n 2");
            assertThat(ok).as(ok).contains("hello there").contains("\"status\":0");
            String word = post(port, "greet \"hello world\"");
            assertThat(word).as(word).doesNotContain("\"status\":0").contains("not available");
            String noRule = post(port, "echo hi");
            assertThat(noRule).as(noRule).doesNotContain("\"status\":0").contains("not available");
            String tooMany = post(port, "greet there | head -n 200");
            assertThat(tooMany).as(tooMany).doesNotContain("\"status\":0").contains("not available");
            String num = postBody(port, "Var: limit=2\n\ngreet there | head -n $limit"); // a JSON number: not a String
            assertThat(num).as(num).contains("hello there").contains("\"status\":0");
            String big = postBody(port, "Var: limit=200\n\ngreet there | head -n $limit");
            assertThat(big).as(big).doesNotContain("\"status\":0").contains("not available");
        }
    }

    @Test
    void clientGuideNamesExistInTheProtocol() throws Exception {
        String agents = Files.readString(ROOT.resolve("docs/agents.md"));
        String guide = agents.substring(agents.indexOf("## 9. Build the client"), agents.indexOf("## 10. Reference"));
        String protocol = Files.readString(ROOT.resolve("docs/protocol.md"));
        // events, request headers and 428 kinds the guide names; each must be in the guide AND in the protocol
        for (String name : List.of("out", "err", "end", "file", "candidate", "localFile", "ping", "Var", "File", "Set",
                "Confirm", "Render", "Complete", "Detach", "detached", "variable", "confirm", "end.vars")) {
            assertThat(guide).as("guide names " + name).contains("`" + name + "`");
            assertThat(protocol).as("protocol has " + name).contains("`" + name + "`");
        }
        // every identifier-like backticked token in the guide must also be a backticked token of the protocol, so an
        // invented header or event fails; the only exceptions are platform and example-client names, listed here.
        Set<String> platform = Set.of(
                "fetch", "credentials", "redirect", "EventSource", "ReadableStream", "TextDecoder", "response.body", "innerHTML", // browser/JS platform
                "BESH_URL", "besh.mjs", // the example client's env var and file
                "besh-client", // the published client's package name
                "__proto__", "false", "y", "yes", // a refused JS key, a Java literal, the accepted prompt answers
                "localhost", "localtest.me", // example hostnames
                "besh", "Name", "RequestOptions"); // the client's marker prefix `besh: server asks:`; the placeholder in the `Name: value` header form
        Set<String> protocolTokens = new java.util.HashSet<>();
        Matcher pm = Pattern.compile("`([A-Za-z_][A-Za-z0-9_.-]*)`").matcher(protocol);
        while (pm.find()) {
            protocolTokens.add(pm.group(1));
        }
        // also the leading name of a `Name: value` fragment (a header), so an invented header fragment fails
        Matcher gm = Pattern.compile("`([A-Za-z_][A-Za-z0-9_.-]*)(?:`|: )").matcher(guide);
        while (gm.find()) {
            assertThat(protocolTokens.contains(gm.group(1)) || platform.contains(gm.group(1)))
                    .as("`" + gm.group(1) + "` in the client guide is neither in protocol.md nor a listed platform name").isTrue();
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
        for (String doc : List.of("README.md", "docs/embedding.md", "docs/agents.md")) {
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
