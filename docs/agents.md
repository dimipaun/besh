# Integrating besh into a project (instructions for an AI coding agent)

You were told to "integrate besh into this project". Follow this page. Read it, then read [README.md](../README.md) and [embedding.md](embedding.md) before you write code; consult [api.md](api.md) for what each interface guarantees. If you also build the client, read section 9 and [protocol.md](protocol.md). The first release is 0.1.0; its coordinates resolve once that release is published.

## 1. What besh is

besh embeds a small, deny-by-default shell in a Java 21 application: authenticated users POST a script (a pipeline of commands the host registered, `users | head -n 2`) and get NDJSON back. It is not a general remote shell, not a REST framework, and not a substitute for the host's own API.

Do not use it if the project is not on Java 21, if callers cannot be authenticated, or if the user only needs a few fixed endpoints.

## 2. Decide with the user BEFORE coding

Ask these and wait for answers. Never guess them.

1. **Which commands to expose.** List the candidates you found in the codebase and ask which, with what arguments. Start with the fewest.
2. **How callers authenticate.** Which existing mechanism (session cookie, bearer token, mTLS header...) identifies the user? If browsers will call it with cookies, list only origins you own in the CORS allow-list (`RequestOptions.withOrigins(origins, credentials)`, exact origins, no wildcard) and pass `credentials` true only if you need it.
3. **The permission model.** Which existing roles, ACLs or scopes decide who may do what? The `Authorizer` you write will consult it.
4. **Where the audit log goes.** The default writes to the `besh.audit` logger; ask whether that is enough.

## 3. Add the dependencies

Group `io.github.dimipaun`, artifacts `besh-core` (shell, API) and `besh-http` (HTTP server, depends on core), version `0.1.0`. Requires Java 21.

```kotlin
dependencies {
    implementation("io.github.dimipaun:besh-core:0.1.0")
    implementation("io.github.dimipaun:besh-http:0.1.0")
}
```

```xml
<dependency>
  <groupId>io.github.dimipaun</groupId>
  <artifactId>besh-core</artifactId>
  <version>0.1.0</version>
</dependency>
<dependency>
  <groupId>io.github.dimipaun</groupId>
  <artifactId>besh-http</artifactId>
  <version>0.1.0</version>
</dependency>
```

## 4. Implement the commands

A command is a picocli `@Command` class that implements `ShellCommand` (or extends `BaseCommand`), with `@Accepts` and `@Emits`. It needs a no-argument constructor and is created fresh per invocation. See the README "Embed in five minutes" and [embedding.md](embedding.md#migrating-an-existing-picocli-repl-d4); do not copy them here. Write to `Output`, never `System.out`. Wrap existing service code; do not reimplement it.

## 5. Implement `Authorizer` against the host's permission model

Do **not** ship `AllowListAuthorizer` for a real host. It allows commands by name for every authenticated user and ignores the `user` argument. Use it only for demos, tests, or when every authenticated user is meant to have the same powers. Implement the `Authorizer` interface instead. It has two methods:

- `mayRun(user, command)`: the **plan-time** check by name. It runs for every command in a script (including inside blocks and substitutions) and also filters completion.
- `mayRun(user, command, args)`: the **run-time** check, just before the command executes, with the **resolved** arguments (after expansion). The caller writes both the script and the variables, so an option smuggled in a variable gives them nothing they could not type directly. This check exists for per-user ARGUMENT rules (for example "bob may run `users` only with `-n <= 10`"); a host that must forbid a given option refuses it here. The arguments are the raw tokens, options included (`head -n 2` arrives as `["-n", "2"]`), and the values are typed: a String for literals, quoted text, `--x=y` and `pre$n`; an Integer for `$n` (a Long or BigInteger when large, a Double, a Boolean or null for those JSON values); an unmodifiable Map for a `Var` record; a List for `$l` or `[1, 2]` (a spread gives the individual elements); `$(...)` gives a String for a one-line capture and a List of text records for several lines. Non-String values reach the command as their JSON text, while `String.valueOf` gives Java's `toString` (`{k=1}`, `[1, x]`), so a rule built on `String.valueOf` can check different text from what the command receives. Accept only String, Integer and Long where you expect them, and deny every other type. A command's own declared options and values are its contract; the rule you write per command is where a host narrows it.

Rules for your implementation:

- Deny by default: return true only on a positive match.
- Null-safe: `user`, `command` and `args` may be null; deny.
- Never throw. (An exception from an `Authorizer` is treated as a deny by the shell, but do not rely on that.)
- Never block. There is no plan-time deadline and the same check serves completion; a slow or hung lookup pins one of the user's request permits. Answer from a local cache, not a remote call. The cost: a cached grant outlives a revocation until the cache refreshes, so keep the TTL short; a revocation takes effect at the next command after the refresh. Many request threads call the directory at once, so it must be thread-safe.
- The `user` is whatever your `Authenticator` returned; it never comes from script variables.
- Unknown and denied commands look identical to the caller, apart from the echoed command name, at plan time (HTTP 403, audited as status 126). Do not add messages that tell them apart. A run-time denial looks different: a 200 stream with an `err` line `position: not available: name` and `end.status` 127, which does not stop the script unless errexit is set (`greet no; echo after` still ends with status 0). It only happens for a command the user is already allowed by name, so it reveals nothing about which commands exist.

A complete example. `PermissionDirectory` stands for the host's existing permission model; replace it with the real thing:

```java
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
     * Run-time: the RAW tokens after expansion, options included (`head -n 2` arrives as ["-n", "2"]). Values
     * can be String, Integer, Long, Double, Boolean, null, Map or List; accept only the types you expect. A
     * command's own options are its contract; this is where you enforce per-user limits. No rule: denied.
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
```

Wire it in, with your real authenticator (section 6):

```java
Shell shell = Shell.builder()
        .command(Greet.class)
        .authorizer(new RoleAuthorizer(directory))
        .build();
Besh besh = Besh.http(shell).authenticator(hostAuth);
int port = besh.start();
```

## 6. Authentication

`Besh.http(shell).authenticator(...)` is mandatory: there is no default, and `start()` throws `IllegalStateException` without one. Pass the host's real authentication (an `Authenticator`: transport headers in, `Optional<String>` user out, empty if not authenticated). Never hard-code a token outside tests. Do not read the user from the script.

## 7. NEVER

- Never start the server unauthenticated.
- Never expose the built-in transport beyond loopback directly: it is plain HTTP (the JDK `HttpServer`, no TLS), so bearer tokens and data would travel in cleartext. Put a TLS-terminating proxy in front.
- Never bind beyond loopback, or put besh behind a reverse proxy, without reading [embedding.md "Proxies and buffering"](embedding.md#proxies-and-buffering-u5). The default binds to loopback; `.transport(...)` changes that.
- Never expose a command that shells out, reads or writes files, or runs queries built from its arguments, unless the arguments are validated against a bounded set.
- Never use the in-memory file stager for real file transfer; it is test-grade. Supply a `FileStager` over real storage ([embedding.md](embedding.md#files-and-the-staging-endpoint)).
- Never run several nodes with a random confirmation key: behind a load balancer give every node the same `RequestOptions.withConfirmKey(key)` (32+ bytes, from your secret store; [embedding.md](embedding.md#confirmation-key-on-several-nodes-o1)).
- Never raise a limit without a reason you can state to the user ([embedding.md](embedding.md#limits)).
- Never log or audit secrets. Scripts are logged as typed and resolved arguments verbatim by the default `LoggingAuditor`; supply your own `Auditor` if arguments may carry secrets.
- Never allow-list a command because it looks harmless. Allow the minimum.

## 8. Verify

1. **Smoke test** against the real endpoint (`PORT` is what `start()` returned; use your real credentials):

   ```
   curl -N -H 'Content-Type: application/x-besh' -H 'Authorization: Bearer YOUR-TOKEN' \
        --data-binary $'\ngreet there' http://127.0.0.1:PORT/besh
   ```

   The body is a header block, a blank line, then the script, hence the leading `\n`. Also run a request without credentials and confirm it is refused.
2. **Authorizer unit tests.** Test the authorizer on its own:

```java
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
```

   Then, against the running endpoint, send a command the user is not granted and a command that does not exist, and assert the two responses are the same apart from the command name echoed back. Also run real scripts (`greet there | head -n 2`, a quoted string, a number from a `Var:` header) and assert the argument rules allow what they should.
3. **Audit.** The default `LoggingAuditor` writes one request entry per request and one command entry per executed command through `System.Logger` named `besh.audit` at INFO (entries vanish if that logger is set above INFO). A throwing authorizer logs a WARNING on `besh.authorizer` (exception class only). See [embedding.md](embedding.md#audit).

## 9. Build the client

Only if the user wants a client. The Node example (`examples/node/besh.mjs`, README beside it) is an **unpublished example** with known gaps (its README "Known gaps"): copy its patterns, do not depend on it. It needs Node 22+.

1. **Ask first.** What is the client: a browser UI, a CLI, or a backend job? Does it need `@file` uploads (`cat @./a.csv`) and `> @file` downloads? If not, skip every file rule below, send no `File` header, and refuse any 428 `file` item and any `file` event.
2. **Do not invent the protocol.** Read [protocol.md](protocol.md). The fixtures in `docs/protocol/fixtures` are the executable spec: replay them against your client as its test, as `examples/node/besh.test.mjs` does (its cases run against a fake server, or against a real demo-host server when `BESH_URL` is set). A replay drops `ping` events and binds the `<upload-url>`, `<download-url>` and `<token>` placeholders ([protocol.md](protocol.md), "Fixture format").
3. **Stay stateless.** One `POST` is one script; the server keeps nothing. Send each variable as a header line `Var: name=<one line of JSON>` (the Node client writes `JSON.stringify(value)`). After a 200 `end` event, **replace** your variables with `end.vars`. Keep the old ones on a 4xx or a stream with no `end`. Never apply `end.vars` from a completion request (it is `{}`).
4. **Shape the request.** `POST` with `Content-Type: application/x-besh` (exactly; anything else is a 400) and the host's credentials (a header or cookie). The body is UTF-8: header lines (`Var`, `File`, `Set`, `Confirm`, `Render`, `Complete`; one `Name: value`, with the space), then a **mandatory blank line**, then the script. Do not follow redirects. A 200 is not success: read the NDJSON events and the `end` status. Handle by `type`:
   - `out` (`record`): show it. `err` (`message`): show it. `end` (`status`, `vars`): the result, see 3.
   - `file` (`name`, `download`): a `> @name` result, see 5.
   - `candidate` (`text`, `description`) and `localFile`: completion only, see 7.
   - `ping`: ignore. Ignore any unknown `type`.
   - A stream that stops without `end` was cut off: report it, trust no partial result.
   - Non-200: 400 (bad request; `where` and `line`/`column` are stable, the `error` text is not), 401, 403 (Origin, or `denied` commands), 413, 429 (`Retry-After`). 428 carries `missing[]` items of kind `file` (PUT the file to `upload`, repost with `File: <name>=<upload>`), `variable` (ask the human for the value, send it as `Var`) or `confirm` (see 6). Never parse `error` text.
5. **Treat all server text as untrusted.**
   - Browser UI: HTML-escape every server string (output, errors, prompts, file names); never use `innerHTML`.
   - CLI: strip terminal control characters (C0, C1, ESC, OSC, BEL) before printing, as the Node client's `clean()` does. Its known gap: bidi override characters are **not** neutralised; neutralise them in yours and tell the user.
   - Never send credentials to an upload or download URL, and never auto-follow one that is not `http` or `https`. Also refuse hosts that are `localhost`, loopback, link-local or private, unless same origin as the endpoint (SSRF); the Node client does this by address and still misses DNS rebinding, so a real client needs a resolver-level check.
   - Upload only a path the user typed literally as an input `@path` word (not a `> @path` target). A 428 `file` item for any other path: refuse. Deciding what was typed needs a parse faithful to the server lexer (quotes, `$(...)`, `[...]`, comments); the Node client ports it. If your client cannot do that, **disable file transfer**.
   - Write a `file` event only to a `> @path` target the user typed, under exactly that name, once per name. Refuse every other name.
   - Local paths: relative, no `..`, no escape through a symlink. Never overwrite an existing file without asking the human.
6. **Confirmation is for the human.** A 428 with a `confirm` item means show each `prompt` to the user. Only if they accept all, repost the identical request plus `Confirm: <token>` (one token covers the script; it expires after 60 seconds). **Never auto-confirm**, never send `Confirm` before the server asked, never reuse a token for a changed script, `Var`, `Set` or `File`. Show the server's prompt as untrusted text (5).
7. **Completion is a separate request.** Send the same shape plus `Complete: <offset>`, the cursor index in UTF-16 units from 0. It must never upload or download: refuse a 428 or a `file` event on it. After `localFile`, complete the path on the user's own disk.
8. **Browser specifics.**
   - Cookies need the server's CORS allow-list: `RequestOptions.withOrigins(origins, true)` (section 2, [embedding.md](embedding.md)). Any request with an `Origin` the host did not allow-list is a 403, and browsers send `Origin` even on a same-origin `POST`, so a host serving its own page allow-lists its own origin. Use `fetch` with `credentials: 'include'`.
   - Send credentials only in headers or cookies; the server reads nothing else.
   - Stream with `fetch` and `response.body` (a `ReadableStream`), splitting on newlines. `EventSource` cannot work: it is `GET` only and the request is a `POST` with a body.
   - Staging URLs send no CORS headers, so a cross-origin page cannot `PUT` uploads or read downloads; use them same-origin, or have the host front them.
9. **Verify.** Replay the fixtures (2). Then smoke-test against your real server: `BESH_TOKEN=... node examples/node/besh.mjs http://127.0.0.1:PORT/besh`, type a command you exposed, and confirm that without the token you get a 401.

## 10. Reference

- [README.md](../README.md): the five-minute example. Read first.
- [embedding.md](embedding.md): host interfaces, authorization, audit, limits, proxies. Read second.
- [api.md](api.md): what each public interface guarantees.
- [protocol.md](protocol.md): the wire protocol; section 9 sends client authors there.
- [examples/node](../examples/node/README.md): the unpublished Node example client and its known gaps.
