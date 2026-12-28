# Embedding Besh

[README](../README.md) has the five-minute example. This page covers what a host has to decide. Signatures are in the Javadoc and guarantees in [api.md](api.md); imports are omitted below.

## What the host supplies

| You supply | Interface | Default in `Shell.builder()` |
| --- | --- | --- |
| Commands | `ShellCommand` classes via `.command(...)`, or a `CommandProvider` via `.commands(...)` / `.discoverProviders()` | none (only the built-ins) |
| How host commands' arguments are parsed | `ParsePolicy`, with `.parsePolicy(...)` ([below](#names-and-option-spellings)) | the strict parser |
| Who may run what | `Authorizer` | **deny everything** |
| Who the caller is | `Authenticator`, on `Besh.http(...)` | **none; required** |
| Audit | `Auditor` | `LoggingAuditor` (logger `besh.audit`) |
| Bounds | `Limits` | `DefaultLimits.defaults()` |
| Files | `FileStager` | in-memory, test-grade |
| Pipeline execution | `Executor` | `SyncExecutor` |
| Thread state | `ContextPropagator` | none (identity) |
| Who runs scripts in the background | `Detacher`, on `Besh.detacher(...)` ([below](#background-runs)) | none: `Detach`, or a script that ends in `&`, is a 400 |

## Authorization

The shipped authorizer denies everything. A real host implements the `Authorizer` interface against its own roles, ACLs or scopes; it has two methods and should deny by default. `mayRun(user, command)` runs at plan time for every command in a script, including inside blocks and substitutions, and also filters completion. `mayRun(user, command, args)` runs just before each command with the resolved arguments, and also at plan time for arguments known then ([below](#what-runs-before-the-script)). An authorizer that throws denies. The user comes from your `Authenticator`, never from script variables. [agents.md](agents.md) has a complete, compiling example.

`AllowListAuthorizer` is the simple case, for a quickstart, tests, or a host where every authenticated user has the same powers: it allows commands by name, for every user (it ignores the `user`), and can narrow one with a predicate over its resolved arguments:

```java
AllowListAuthorizer authorizer = AllowListAuthorizer.of("greet")
        .allowing("report", args -> args.isEmpty());
```

A refusal by its predicate (or by any `mayRun(user, command, args)`) is not reported at plan time: such a command still plans and is offered in completion, and the run refuses it. For per-user rules, implement `Authorizer` yourself.

**Keep the authorizer fast.** There is no deadline on `mayRun`. At plan time both checks run on the `besh-engine` thread (in `prepare` and again in `run`), the argument check runs again on the thread executing the command, and completion calls the plan-time check on the caller's thread. An authorizer that hangs holds that thread and one of the user's request permits (4 per user and 64 in total by default) until the request ends. Do not count on the time limit to interrupt it ([Limits](#limits)); cancelling the request does, unless it ignores interruption, and then the permit stays pinned. Make it non-blocking: no remote call without its own timeout, ideally a local cache. A cache means a cached grant outlives a revocation until it refreshes, so keep the TTL short; the authorizer is called from many request threads at once, so it must be thread-safe.

**Option-like variable values.** A variable value that starts with `-` reaches the command's option parser (picocli) as an option, as in bash (`x=-rf` then `cmd $x`); besh adds no `--` boundary. The caller writes both the script and the variables, so this gives them nothing they could not type directly. The exception is a confirmation it would skip, so a [`ConfirmWhen`](#confirmation-that-depends-on-the-options) command refuses an option that comes from a value computed while running. The argument check exists for per-user ARGUMENT rules: it receives the command's raw tokens after expansion (`List<Object>`, options included, so `head -n 2` is `[-n, 2]`, and a variable's value may be a number), and a host that must forbid a given option refuses it there (in `mayRun(user, command, args)` or the `AllowListAuthorizer` predicate), or validates in the command. A run-time denial reports status 127 (`not available`, with the script position), unlike the plan-time 126, and does not stop the script unless errexit is set.

**Rules that look for an option.** Accept only the exact arguments you expect, rather than searching for the ones you refuse: one word can hold several options, so `-na` switches on `-a` too. A value attached with `=` is only ever that option's value. When the parser would read it as an argument of its own (`--opt=--all`, `--opt=--`, or the name of a subcommand), the command is refused with `invalid arguments`, also when the option's value is optional.

## What runs before the script

Besh plans the whole script before its first command runs. Once every command name is allowed, it binds each command whose arguments are known: literals, and request variables that the script does not set itself. Arguments that hold `$(...)`, a spread, `@path`, `$?`, a variable the script sets or any variable inside a block are computed while running and checked then.

- **A bad argument is reported before anything runs**, as a 400 with the position of its command, also in a branch that would not run. Arguments your authorizer refuses are not checked; the run refuses them.
- **Do not look things up in a converter or a setter.** In `create-user bob; grant bob`, a converter of `grant` that looks up `bob` fails, because `create-user` has not run yet, and so the whole script is refused. Look it up in `run`.
- **No side effects in constructors, setters and converters.** They run while planning, several times for one request, and also for commands that never run. The same goes for `mayRun(user, command, args)`.

## Confirmation that depends on the options

`@Confirm` on a class asks every time. A command that is destructive only with some options implements `ConfirmWhen` instead:

```java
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
```

The question is asked before the script runs. What the user sees depends on what is known then:

| Script | Prompt |
| --- | --- |
| `company 5` | none, it runs |
| `company --remove 5` | `Remove 5?` |
| `company --remove $(echo 5)` | `Remove <computed>?` |
| `company --remove ...$(echo 5)` | `company: arguments are computed while running; it may need confirmation` |
| `company --remove 7`, when your authorizer refuses `7` | `company: it may need confirmation` |

- The text for computed arguments also appears when besh cannot be sure of yours: a computed value that does not bind as text (a number option), a prompt that shortens or changes the value, or a prompt that throws. If the class has `@Confirm` too, its text replaces both general texts.
- **The answer must depend on the bound options only.** It is asked several times, also on instances that never run, and `<computed>` may stand where a real value will be.
- **Status 125** means the command was refused while running: `needs confirmation` when it asks and the user was not asked (for example, it asks only above a limit and the number is computed), or `an argument computed while running must not start with '-'`. Words after a literal `--` may start with `-`, and so may the value in `--name=$x`, unless it reads as another option.
- **Not protected:** options declared without a leading `-`, and a computed word after an option that takes an optional or a variable number of values, where the prompt may be wrong. The `ConfirmWhen` Javadoc has the full list.

## Audit

One request entry per request (including requests refused at prepare, which the core audits) and one command entry per executed command, with its resolved arguments. A [detached](#background-runs) script has two request entries: one with status 0 when it is ready to be handed over, although nothing ran yet (it stays if your `Detacher` then fails), and one for its later run. The default `LoggingAuditor` writes them through `System.Logger` named `besh.audit` at INFO, escaping and truncating untrusted text; entries vanish if that logger is set above INFO, and resolved arguments are logged verbatim, so a host that passes secrets as arguments should supply its own:

```java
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
```

`status` is the shell exit status, not HTTP (0 success, 1 failure or missing items, 2 invalid, 124 deadline or cancel, 125 [not confirmed](#confirmation-that-depends-on-the-options), 126 denied at plan time, 127 not available at run time). An exception thrown by your auditor does not stop the command, which has already run; it fails the run (status 1, with a generic `command failed` or `internal error` message, never the exception text), so a host that needs guaranteed audit makes its auditor fail closed.

## Terminal and HTML output

Besh does not escape Unicode bidirectional controls (U+202A-202E, U+2066-2069) in output data. `TableRenderer` escapes only C0/C1 control characters and DEL; JSON output (`JsonRenderer`, and the `NdjsonEventWriter` lines, which also escape U+2028, U+2029 and U+0085) is escaped by Jackson, which escapes controls below U+0020 and leaves bidi characters as they are. The `LoggingAuditor` is the exception: it also escapes format characters, which include the bidi controls. A host or client that prints output to a terminal or inserts it into HTML must sanitise it itself.

## Limits

`DefaultLimits` holds conservative defaults (for example 1 MiB body, 64 KiB script, 30 s execution, 10 MiB output, 4 concurrent requests per user, 64 in total). Start from the builder:

```java
DefaultLimits limits = DefaultLimits.builder()
        .maxExecutionTime(Duration.ofSeconds(5))
        .maxOutputBytes(1 << 20)
        .build();
```

Pass the **one** limits object to `Shell.builder().limits(...)`. `Besh` reads it from the shell for the request handler, the response writer and the staging endpoint; if you build your own stager, give it the same object.

Over HTTP, reaching any limit but `maxExecutionTime` gives an error: the request or the pipeline is refused or cut off, or, in `t2r`, the single line is skipped. Two cases fall back instead: `Render: text` sends JSON lines after a notice when there are too many rows or the table is too large, and confirmation prompts that together pass `maxOutputBytes` become a general text. `maxLoopIterations` is one budget for the whole run, all loops and `each` elements together.

`Shell.run` called directly does not apply the limits on body, headers, total output and concurrent requests; your `ResultSink` must bound the output. The staged-object limits are enforced by the `FileStager`, so your own must do it.

**`maxExecutionTime`** needs more care:

- The run gets the full limit, and so does planning. One HTTP request plans twice, so it can take up to three times the limit.
- It is checked between commands, and when a command emits or calls `isCancelled()`. Under the default `SyncExecutor`, a command that does neither runs past the limit. `VirtualThreadExecutor` interrupts the command at the limit, and abandons it 5 s later if it ignores that (its own thread may go on). Use that executor, or put timeouts inside your commands.
- The limit does not interrupt a converter, a setter or an authorizer that hangs, while planning or just before a command (except inside a block under `VirtualThreadExecutor`). Cancelling the request does: interrupting the thread that called besh or, during the run, `ResultSink.cancelled()`, which over HTTP means that the client left.

## Thread context and transactions (D13)

A request runs on an engine thread (`besh-engine`) the core starts, not on the HTTP handler thread. Thread-bound host state (logging context, security context, tenant) is therefore not visible to your commands unless you carry it with a `ContextPropagator`, which wraps the work on the request thread and sets state up on the thread that runs it:

```java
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
```

Give it to the shell, and to `VirtualThreadExecutor` if you use it (the executor takes its own propagator and the pipe capacity; it runs one virtual thread per stage, wrapping each stage's work with the propagator on the engine thread that calls it, where the shell's propagator has already set your state):

```java
Shell shell = Shell.builder()
        .command(Report.class)
        .authorizer(authorizer)
        .auditor(new StdoutAuditor())
        .limits(limits)
        .contextPropagator(propagator)
        .executor(new VirtualThreadExecutor(propagator, 64))
        .build();
```

**Transaction caveat.** Propagating state copies it; it does not make a transaction span threads. With `VirtualThreadExecutor` every stage of a pipeline has its own thread, so a thread-bound transaction (JDBC connection, JPA session, Spring `@Transactional`) opened on the request thread does not cover the stages, and one transaction is never shared across them. Keep commands self-contained: open the transaction inside the command, or use the default `SyncExecutor`, which runs all stages on the one engine thread.

## Confirmation key on several nodes (O1)

A command annotated `@Confirm` makes the server answer with a confirmation item; the client repeats the request with an HMAC token bound to that request. The token key is `RequestOptions.confirmKey`, **random per process when you set none**, so behind a load balancer a token minted by one node fails on another. Supply the same key (at least 32 bytes, from your secret store) to every node:

```java
byte[] key = KEY; // the same 32+ bytes on every node, from your secret store
RequestOptions options = RequestOptions.defaults().withConfirmKey(key);
```

Then `Besh.http(shell).options(options)`. The same options carry the CORS allow-list (exact origins only; no wildcard) and `WWW-Authenticate` value. The key must be at least 32 bytes or construction fails.

## Repeated requests

A browser may send a request again by itself when its connection breaks, even a confirmed one. `besh-client` gives every request an id in the HTTP header `Besh-Request-Id`, and besh answers a repeat with 409 instead of running it again ([protocol.md](protocol.md), "Request ids"). There is nothing to configure, but:

- If a proxy, gateway or framework of yours answers the CORS preflight or filters request headers, let `Besh-Request-Id` through.
- The ids are kept for 10 minutes in the memory of one process, at most 100,000 for all users together. With several nodes, route a user to the same node (sticky sessions); otherwise a repeat that reaches another node runs again. The same is true after a restart.
- A client that sends no id gets no protection, so commands that must not run twice should still be safe to repeat.

## Files and the staging endpoint

`@file` uploads and `> @file` downloads go through the shell's `FileStager`. The default is in-memory and **test-grade**, and its URLs point at `http://localhost/staging`, which is wrong for a real server. For a demo, build an `InMemoryFileStager` whose public URL is your `http://host:port` plus `Besh`'s staging path (default `/staging`; see the `Besh` Javadoc). For production implement `FileStager` over your storage, hand out URLs from it, and `Besh` mounts no staging endpoint for a stager that is not the in-memory one (`.stagingPath(null)` also disables it). The check is `instanceof InMemoryFileStager`, so a host that wraps the in-memory stager gets a 404 on `/staging`: call `.stagingPath(null)` and hand out your own URLs.

## Mounting in an existing server

A host that already has a server, with its own TLS, token check and rate limits, serves besh on one of its paths with `Besh.handler()`. It returns the `ProtocolHandler` that `Besh.start()` would serve, wired the same way, and opens no port. It needs an authenticator, as `start()` does. Take the handler once, when the application starts, and share it between requests: one `Besh` gives either one handler or one server, and a second call throws.

In a servlet, override `service`, so that `OPTIONS` (the CORS preflight) reaches besh too:

```
private final Besh besh = Besh.http(shell).authenticator(authenticator).options(options);
private final ProtocolHandler handler = besh.handler();

@Override
protected void service(HttpServletRequest req, HttpServletResponse res) throws IOException {
    Map<String, List<String>> headers = new LinkedHashMap<>();
    for (String name : Collections.list(req.getHeaderNames())) {
        headers.put(name, Collections.list(req.getHeaders(name)));
    }
    handler.handle(req.getMethod(), ProtocolHandler.headers(headers), req.getInputStream(), (status, type, extra) -> {
        res.setStatus(status);
        res.setContentType(type);
        extra.forEach(res::addHeader);
        return res.getOutputStream();
    });
}

@Override
public void destroy() {
    besh.close();
}
```

- **Identity.** Besh ignores the container's principal. The `Authenticator` is given only the headers, and runs on the thread that calls `handle`: verify the credential there, or read a security context bound to that thread. Never trust a user name from a header that the client can send.
- **Headers** go through `ProtocolHandler.headers`, with every value of a repeated header. It makes the lookup case-insensitive; without it the `Origin` check could miss a header.
- **Flush after each event.** Besh calls `flush()` on the stream you return after every event, and that must send the bytes to the client. A filter that compresses or buffers the response holds the events back.
- **Let a write failure throw.** An `IOException` from the response stream is how besh learns that the client left, and it then cancels the run. Do not catch it in a wrapper around the stream.
- **The response is used from other threads.** Besh usually calls the response callback, and writes to its stream, from its own threads (the engine's or a ping's), not from the one that called `handle`. A response wrapper must not rely on thread-locals.
- **`handle` holds its thread for the whole run**, and longer when the client reads slowly. For a [detached](#background-runs) script it returns once your `Detacher` has and the answer is sent. Size the pool for it. `maxExecutionTime` does not always end it: see [Limits](#limits).
- **Interrupting that thread cancels the run**, with either executor: the interrupt is passed on to the command. A command that ignores it keeps `handle` waiting under `SyncExecutor`, and is abandoned after 5 s under `VirtualThreadExecutor`. Besh never interrupts your thread itself, and your interrupt is still set when `handle` returns.
- **Answer anything `handle` throws with a plain 500 and no text.** An `Error` from host code, such as your `Authenticator`, can escape `handle` with its message; do not let the container show it. When the response has already started, just end it: without an `end` event the client treats it as cut off.
- **Body size.** Besh reads at most `maxBodyBytes` plus one byte and answers a larger body with its own 413. `start()` raises the cap of its transport to allow that, but it cannot raise yours: allow at least `maxBodyBytes` + 1 bytes on this path, or the client gets your container's own error instead.
- **What `start()` would add is yours**: the exact path, the total number of connections, and header and body timeouts. The limits on concurrent requests in `Limits` still apply.
- **Staging is not mounted.** `stagingPath` has no effect on a handler. Use your own `FileStager`, whose URLs point at your storage, or serve the in-memory one yourself.
- **Closing.** Stop routing requests to besh, then call `close()`. Afterwards a request that would run or detach a script gets a 500 and no command runs, but the authorizer, the stager and the completers may still be called, so close besh before the resources they use. A run already going is not cancelled, but it gets no more pings, so a silent one no longer notices that its client left; it ends by itself, at the time limit where the executor can enforce it ([Limits](#limits)), or when you interrupt the thread that called `handle` and the command heeds it. Jobs your `Detacher` took are not affected: stop them yourself.

A host that calls `Shell.run` itself and wraps a `ResultSink` in its own class must forward `cancelled()` to the wrapped sink. The method has a default that returns false, so a wrapper without it compiles, but a silent run is then no longer cancelled when its client leaves.

## Background runs

A script that takes longer than a client should wait can run in the background. The client sends `Detach: true`, or the user ends the script in `&`, as in `cmd &`; besh checks and confirms the script as usual, then calls your `Detacher` instead of running it, and the client gets the id you return. You own the job from then on: its queue, status, output and cancelling, normally offered to users as ordinary commands. The two forms are the same request, and your `Detacher` gets the script without the `&`. Without a `Detacher` both are a 400.

**Read the `Detacher` Javadoc before you write one.** It says what the job must keep unchanged, why a request can arrive twice, and what happens when the client never gets the id. In short, your host must refuse a duplicate itself if running twice does harm, let users list their own jobs, and check again if rights change while jobs wait.

```java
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
        add("err: " + message);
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
```

Two shells give the jobs a longer time limit than the requests:

```java
Function<Limits, Shell> shells = limits -> Shell.builder() // one recipe, so the two differ only in their limits
        .command(Company.class)
        .authorizer(authorizer)
        .limits(limits)
        .build();
Shell shell = shells.apply(DefaultLimits.defaults());
Shell jobShell = shells.apply(DefaultLimits.builder().maxExecutionTime(Duration.ofHours(2)).build());
BackgroundJobs jobs = new BackgroundJobs(jobShell, store);
Besh besh = Besh.http(shell).authenticator(authenticator).detacher(jobs);
```

- **Same commands, `ParsePolicy` and authorizer in both shells.** The job is planned again by its own shell, and the confirmation covers whatever that plan asks. Share the `Auditor` too, and the `FileStager` if scripts write staged files (`> name`).
- **Limits.** The request is planned under the limits of the shell that serves it, and the job under those of its own. Set none of the job's lower, or a job can be refused after the client got its id. The job's call to `Shell.run` [does not limit output or concurrency](#limits): bound the output in the `ResultSink`, as above, and the number of waiting jobs, because a detached request stops counting against its user once `detach` returns. Limit the waiting jobs of each user too, or one user can fill the queue for all.
- **Cancelling.** Interrupt the thread that called `run`, for example with `cancel(true)` on the `Future` that `submit` returns, or return true from `ResultSink.cancelled()`. With `submit`, log what the job throws yourself; a job cancelled before it starts is never saved.
- **A command that ignores the interrupt goes on** under the default `SyncExecutor`, and `run` returns only when it ends. `VirtualThreadExecutor` abandons it after 5 s. A long command should check `isCancelled()`.
- **Thread state.** A [`ContextPropagator`](#thread-context-and-transactions-d13) captures the state of the thread that calls `run`, here a worker, not the request thread. Set up what the job needs, such as the tenant, on the worker first, and clear it in a `finally`: the next job on that thread may be another user's.

## Proxies and buffering (U5)

Responses are chunked NDJSON, one event per line, flushed as they are produced; the server sends a `ping` line after 5 s of silence. A reverse proxy or CDN that buffers response bodies delays everything until the end of the request and can time out an idle stream. The built-in transport is plain HTTP (the JDK `HttpServer`, no TLS): beyond loopback, put a TLS-terminating proxy in front, or bearer tokens and data travel in cleartext. Whether your infrastructure buffers is something only you can check; this has not been verified against any particular proxy. Turn response buffering off for the Besh path (for nginx, `proxy_buffering off;` on that location), raise the proxy's read timeout above the ping interval and your `maxExecutionTime`, and check with a slow command that events arrive as they are emitted. `Besh.pingAfter(...)` changes the silence before a ping.

## Names and option spellings

A host with an older shell can keep the names and spellings its users type.

**Parsing.** A `ParsePolicy` adjusts the parser for the host's own commands; built-ins ignore it. This one accepts enum values in any case, lets the last of a repeated option win, accepts `-dry-run` for `--dry-run`, and names an unknown option in the error:

```java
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
```

- `rewrite` runs before the argument check, so `mayRun(user, command, args)`, the audit entry, `rawArgs()` and the command all get the new spelling: a rule that refuses `--remove-all` also refuses an old name you rewrite to it.
- **Check the argument rules in your authorizer when you use these settings.** With repeated options allowed, a rule must check every occurrence, `--company=2` included. The last one before a literal `--` wins: `--company 1 --company 2` runs with 2, and so does `--company 2 -- --company 1`, where the words after `--` are not options. With enum values in any case, it must compare ignoring case: a rule that refuses `-t WARN` must also refuse `-t warn`.
- `rewrite` cannot tell an option from a value: a value spelled exactly like an old name is rewritten too, also one that comes from a variable. `--name=-dry-run` avoids it. So list the old names one by one; a general rule such as "add a dash" would let data switch options on.
- picocli's own message may echo an argument value. Without `describe`, or when it returns null, the user sees `invalid arguments`; return only text you would show.
- A policy cannot turn on `@file` expansion, abbreviated or case-insensitive option names, and a few other settings: besh sets them again after `configure`. Map loose option names in `rewrite` instead. The `ParsePolicy` Javadoc has the full list, what `rewrite` must not do, and the settings that change what your authorizer has to allow for.

**Interactive arguments.** An `interactive = true` option or parameter is always bound as an ordinary one that needs its value in the script, with or without a policy. Besh never prompts and never reads the server's standard input. Such a value is audited like any other argument, so do not ask for passwords this way. `build()` fails where picocli makes this impossible: in an `@ArgGroup`, in a repeatable subcommand, and in a few layouts of positional parameters and mixins that the `ParsePolicy` Javadoc lists. The message says what to change.

**Aliases.** `@Command(aliases = ...)` works. An alias is resolved first, so authorizer rules, the audit and completion see the canonical name only: write rules for `group`, never for `grp`. A denied alias looks like an unknown command.

**Clashes with a built-in.** Every name and alias must be unique, or `build()` fails. When your command has the name of a built-in, rename the built-in, in any order:

```java
Shell shell = Shell.builder()
        .command(HostGroup.class)            // @Command(name = "group", aliases = "grp")
        .renameBuiltin("group", "group-by")
        .parsePolicy(new OldSpellings())
        .authorizer(authorizer)              // sees "group" and "group-by", never "grp"
        .build();
```

The built-in is then known only by its new name, in rules, audit, completion, its errors and hints. `each` cannot be renamed, because its `{ ... }` block syntax is tied to the name.

**Review the authorizer rules of both names when you rename.** Rules go by name: one that allowed the harmless built-in `group` now allows your own `group`, and nothing allows `group-by` until you add it.

**`time` is a keyword**, like `if`. `time cmd | head` runs the pipeline and then sends one message with the elapsed time, such as `real 12.345s`, to the error channel; the output and the status stay those of the pipeline. `time a && b` times only `a`. No authorizer rule is needed for `time`: the commands behind it are checked as usual. `build()` accepts a host command named `time`, but users must call it in quotes, as `'time'`. Without arguments in front of a pipe, `'time' | head` is refused, as for every quoted name; `time'' | head` works.

## Migrating an existing picocli REPL (D4)

Besh does not migrate your application; that code is yours. A picocli command moves over with little change:

- Add `implements ShellCommand` (or extend `BaseCommand`), keep its `@Command`, `@Option` and `@Parameters`.
- Declare what it reads and writes: `@Accepts` and `@Emits` (`NONE`, `TEXT`, `RECORDS`, `ANY`; absent means `TEXT`).
- Replace writes to `System.out` with `Output`: `print` for text, `emit` for records, `err` for errors. Both `print` and `emit` return false once downstream wants no more; stop then.
- Every run gets a new instance, with options bound before `run`; commands need a no-argument constructor. Instances are also made and bound while planning, so [no side effects there](#what-runs-before-the-script).
- A command that asks "are you sure?" for some options: see [Confirmation that depends on the options](#confirmation-that-depends-on-the-options).
- Old option spellings, aliases, interactive options and names that clash with a built-in: see [Names and option spellings](#names-and-option-spellings).

`BaseCommand` keeps `input`, `output` and `context` in fields so a body written like a REPL command needs no plumbing. Implement `execute()`; `out(format, args...)` forwards to `print` and formats only when args are given, `emit(record)` forwards to `emit`:

```java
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
```

Built-in commands reach only the user's staged objects, never the host file system; do the same in your commands.
