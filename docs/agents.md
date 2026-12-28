# Integrating besh into a project (instructions for an AI coding agent)

You were told to "integrate besh into this project". Follow this page. Read it, then read [README.md](../README.md) and [embedding.md](embedding.md) before you write code; consult [api.md](api.md) for what each interface guarantees. If you also build the client, read section 9 and [protocol.md](protocol.md). This page is for release 0.3.0; its coordinates resolve once that release is published.

## 1. What besh is

besh embeds a small, deny-by-default shell in a Java 21 application: authenticated users POST a script (a pipeline of commands the host registered, `users | head -n 2`) and get NDJSON back. It is not a general remote shell, not a REST framework, and not a substitute for the host's own API.

Do not use it if the project is not on Java 21, if callers cannot be authenticated, or if the user only needs a few fixed endpoints.

## 2. Decide with the user BEFORE coding

Ask these and wait for answers. Never guess them.

1. **Which commands to expose.** List the candidates you found in the codebase and ask which, with what arguments. Start with the fewest.
2. **How callers authenticate.** Which existing mechanism (session cookie, bearer token, mTLS header...) identifies the user? If a browser will call it, with cookies or a bearer token, and including a page the host itself serves, list only origins you own in the CORS allow-list (section 9, rule 8) (`RequestOptions.withOrigins(origins, credentials)`, exact origins, no wildcard) and pass `credentials` true only if you need it.
3. **The permission model.** Which existing roles, ACLs or scopes decide who may do what? The `Authorizer` you write will consult it.
4. **Where the audit log goes.** The default writes to the `besh.audit` logger; ask whether that is enough.

## 3. Add the dependencies

Group `io.github.dimipaun`, artifacts `besh-core` (shell, API) and `besh-http` (HTTP server, depends on core), version `0.3.0`. Requires Java 21.

```kotlin
dependencies {
    implementation("io.github.dimipaun:besh-core:0.3.0")
    implementation("io.github.dimipaun:besh-http:0.3.0")
}
```

```xml
<dependency>
  <groupId>io.github.dimipaun</groupId>
  <artifactId>besh-core</artifactId>
  <version>0.3.0</version>
</dependency>
<dependency>
  <groupId>io.github.dimipaun</groupId>
  <artifactId>besh-http</artifactId>
  <version>0.3.0</version>
</dependency>
```

## 4. Implement the commands

A command is a picocli `@Command` class that implements `ShellCommand` (or extends `BaseCommand`), with `@Accepts` and `@Emits`. It needs a no-argument constructor. Besh also creates and binds instances before the script runs, so keep side effects and lookups out of constructors, setters and converters ([embedding.md "What runs before the script"](embedding.md#what-runs-before-the-script)). See the README "Embed in five minutes" and [embedding.md](embedding.md#migrating-an-existing-picocli-repl-d4); do not copy them here. Import `io.github.dimipaun.besh.api.Record` by name: a wildcard `api.*` makes `Record` ambiguous with `java.lang.Record` and fails to compile. Write to `Output`, never `System.out`. Wrap existing service code; do not reimplement it.

Ask the user which commands, and which options, are destructive. `@Confirm("...")` on the class asks for confirmation every time; for some options only, implement [`ConfirmWhen`](embedding.md#confirmation-that-depends-on-the-options).

If some scripts run longer than a client should wait, ask the user whether they should run in the background. Only then implement a `Detacher`: read its Javadoc and [embedding.md "Background runs"](embedding.md#background-runs), and pass `confirmed` = true only for a script received through it.

If the host's commands come from an older shell, read [embedding.md "Names and option spellings"](embedding.md#names-and-option-spellings) first:

- Old option spellings, enum values in any case or repeated options: write a `ParsePolicy` and set it with `Shell.builder().parsePolicy(...)`. Do not change the commands for it.
- `@Command(aliases = ...)` works. A name or alias that equals another one fails `build()`. For a clash with a built-in, call `renameBuiltin("group", "group-by")`; every built-in except `each` can be renamed. Then review the authorizer rules of both names with the user: a rule that allowed the built-in now allows the host's command. `time` is a keyword, not a built-in: `build()` accepts a host command of that name, but scripts must call it as `'time'` ([embedding.md](embedding.md#names-and-option-spellings)), so ask the user whether to rename it.
- An `interactive = true` option never prompts; it needs its value in the script, where it is audited. Do not expose a command that asks for a password this way.

## 5. Implement `Authorizer` against the host's permission model

Do **not** ship `AllowListAuthorizer` for a real host. It allows commands by name for every authenticated user and ignores the `user` argument. Use it only for demos, tests, or when every authenticated user is meant to have the same powers. Implement the `Authorizer` interface instead. It has two methods:

- `mayRun(user, command)`: the **plan-time** check by name. It runs for every command in a script (including inside blocks and substitutions) and also filters completion.
- `mayRun(user, command, args)`: the **argument** check, just before the command executes, with the **resolved** arguments (after expansion). It is also asked at plan time for arguments known then, several times per request, so it must have no side effects. The caller writes both the script and the variables, so an option smuggled in a variable gives them nothing they could not type directly; only a confirmation could be skipped that way, so a `ConfirmWhen` command refuses an option computed while running (status 125). This check exists for per-user ARGUMENT rules (for example "bob may run `users` only with `-n <= 10`"); a host that must forbid a given option refuses it here. The arguments are the raw tokens, options included (`head -n 2` arrives as `["-n", "2"]`), and the values are typed: a String for literals, quoted text, `--x=y` and `pre$n`; an Integer for `$n` (a Long or BigInteger when large, a Double, a Boolean or null for those JSON values); an unmodifiable Map for a `Var` record; a List for `$l` or `[1, 2]` (a spread gives the individual elements); `$(...)` gives a String for a one-line capture and a List of text records for several lines. Non-String values reach the command as their JSON text, while `String.valueOf` gives Java's `toString` (`{k=1}`, `[1, x]`), so a rule built on `String.valueOf` can check different text from what the command receives. Accept only String, Integer and Long where you expect them, and deny every other type. A command's own declared options and values are its contract; the rule you write per command is where a host narrows it.

Rules for your implementation:

- Deny by default: return true only on a positive match.
- Null-safe: `user`, `command` and `args` may be null; deny.
- Never throw. (An exception from an `Authorizer` is treated as a deny by the shell, but do not rely on that.)
- Never block. Do not count on the time limit to interrupt a check that hangs, and the same check serves completion; a slow or hung lookup pins one of the user's request permits. Answer from a local cache, not a remote call. The cost: a cached grant outlives a revocation until the cache refreshes, so keep the TTL short; a revocation takes effect at the next command after the refresh. Many request threads call the directory at once, so it must be thread-safe.
- Match the exact arguments you expect; do not search for the option you refuse, because one word can hold several ([embedding.md](embedding.md#authorization), "Rules that look for an option").
- Write rules for canonical command names: an alias is resolved before the authorizer is asked. With a `ParsePolicy`, `args` are the rewritten ones, so write the rule for the new option names. If the policy allows repeated options, check every occurrence, `--company=2` included, because the last one before a literal `--` wins; if it accepts enum values in any case, compare ignoring case.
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
3. **Audit.** The default `LoggingAuditor` writes one request entry per request (two for a detached script: one with status 0 when it is ready to be handed over, which stays if the `Detacher` then fails, and one for its later run) and one command entry per executed command through `System.Logger` named `besh.audit` at INFO (entries vanish if that logger is set above INFO). A throwing authorizer logs a WARNING on `besh.authorizer` (exception class only). See [embedding.md](embedding.md#audit).

## 9. Build the client

Only if the user wants a client. **For JavaScript or TypeScript, in Node or a browser, use `besh-client`**, and follow [its README](../client/README.md). Install it with `npm install besh-client`. It implements the protocol; from the rules below you still need 1, the first two points of 8, a `confirm` callback that asks the human (6), its README's rules for showing server text, and a smoke test against your real server (9). A Node host that needs `@path` uploads or `> @path` downloads also uses `besh-client/files`, which follows the file rules of 5: give it a folder that holds nothing the script's user must not read or change, and an overwrite callback that asks the human.

Follow all the rules below only for a client in another language, or one that transfers files in a browser, which `besh-client` does not. Two sources show how: `besh-client` itself ("the Node client" below; its source is in `client/src`), and `examples/node/besh.mjs` ("the example client"), a terminal program built on it that shows the prompts. The example is **unpublished**: copy its patterns, do not depend on it.

1. **Ask first.** What is the client: a browser UI, a CLI, or a backend job? Does it need `@file` uploads (`cat @./a.csv`) and `> @file` downloads? If not, skip every file rule below, send no `File` header, and refuse any 428 `file` item and any `file` event.
2. **Do not invent the protocol.** Read [protocol.md](protocol.md). The fixtures in `docs/protocol/fixtures` are the executable spec: replay them against your client as its test, as `client/test/fixtures.test.mjs` does against a fake server and `client/test/e2e/demo.test.mjs` against a real one (both use `client/test/cases.mjs`). A replay drops `ping` events and binds the `<upload-url>`, `<download-url>` and `<token>` placeholders ([protocol.md](protocol.md), "Fixture format").
3. **Stay stateless.** One `POST` is one script; the server keeps nothing but the ids of recent requests. Send each variable as a line of the body's header block, not an HTTP header: `Var: name=<one line of JSON>` (the Node client sends an unchanged variable back with the server's own text for each number, because JavaScript rounds large integers). After a 200 `end` event, **replace** your variables with `end.vars`. Keep the old ones on a 4xx or a stream with no `end`. Never apply `end.vars` from a completion request (it is `{}`). Send back only variable names matching `[A-Za-z_][A-Za-z0-9_]*`, and refuse `__proto__`, for the `end.vars` names and for a 428 `variable` name: a name with a line break would inject lines into your next body.
4. **Shape the request.** `POST` with `Content-Type: application/x-besh` (exactly; anything else is a 400) and the host's credentials (a header or cookie). The body is UTF-8: header lines (`Var`, `File`, `Set`, `Confirm`, `Render`, `Complete`, `Detach`; one `Name: value`, with the space), then a **mandatory blank line**, then the script. `Render` takes only the value `text`. A `File` path containing `=`, `"`, whitespace or any character outside printable ASCII (the Node client's test) is sent as a JSON string (a control character in a path is a 400 even then): `File: "my file=1.csv"=<upload>`. Do not follow redirects. A 200 is not success: read the NDJSON events and the `end` status. Handle by `type`:
   - `out` (`record`): show it. `err` (`message`): show it. `end` (`status`, `vars`): the result, see 3.
   - `file` (`name`, `download`): a `> @name` result, see 5.
   - `candidate` (`text`, `description`) and `localFile`: completion only, see 7.
   - `detached` (`id`): after you sent `Detach: true`, and also after a script that ends in `&`, which a user can type at any time. The script was queued, not run: always show the `id`. If the answer is lost, do not resend by yourself; it may start a second job. The example client never sends `Detach`.
   - `ping`: ignore. Ignore any unknown `type`.
   - A stream that stops without `end` was cut off: report it, trust no partial result.
   - Decode the stream with `TextDecoder` and `{stream: true}`, so a multi-byte character split across chunks stays whole.
   - Non-200: 400, 401, 403 (Origin, or `denied` commands), 405, 409, 413, 429 (`Retry-After`), 500. Send a new random `Besh-Request-Id` HTTP header with every `POST` (a retry after a 401 keeps it); a 409 means that this request already arrived and may have run, so ask the user before running the script again. Of an error body only `where`, `file`, `denied`, `line` and `column` are stable: never parse the `error` text, and do not rely on a 500 body being JSON; the transport may also answer a non-JSON 400 or 501.
   - A 400 with a `file` field: drop your cached handle for that path and post again. A 400 with `where` = `header` that names a bad `Var` at the body `line`: you may drop that header and post again, or report the variable and stop. Prefer to stop, as `besh-client` does: without `nounset` a dropped variable is an empty string, and the script runs with it.
   - 428 carries `missing[]` items of kind `file` (PUT the file to `upload`, repost with `File: <name>=<upload>`), `variable` (ask the human for the value, send it as `Var`) or `confirm` (see 6). Ignore a `confirm` item that arrives together with a `file` or `variable` item (the server sends it only once none is missing).
5. **Treat all server text as untrusted.**
   - Browser UI: HTML-escape every server string (output, errors, prompts, file names); never use `innerHTML`. Bidi override characters can reorder displayed text: strip them or isolate each value (`<bdi>`).
   - CLI: replace terminal control characters before printing, as `clean()` in `client/src/text.ts` does: it replaces C0 (except TAB and LF), DEL and C1, ESC, OSC and BEL included, and the bidi embedding, override and isolate characters with `?`. It keeps LF, so for a single-line context (a confirm prompt) also collapse whitespace to one line, as `oneLine()` beside it does.
   - Staging URLs (the `upload` and `download` values) are bearer secrets and an SSRF vector. Follow only `http` or `https`, refuse a URL that carries a username or password, and send the `PUT` and `GET` with **no redirects** (`redirect: 'error'`; a redirect would bypass the host check) and **no credentials**: use a bare `fetch` that sets no `Authorization` or other credential header (never through a helper that adds one; `client/src/files.ts` calls bare `fetch`). In a browser also pass `credentials: 'omit'`, which stops cookies but not a header you set yourself. Refuse these hosts, also with trailing dots, unless the URL has the same origin (scheme, host, port) as the endpoint: `localhost` and `*.localhost`; loopback, private, link-local and unspecified addresses (`0.0.0.0`, `::`); `100.64.0.0/10`, `198.18.0.0/15`, `192.0.0.0/24`, multicast, reserved and broadcast (`224.0.0.0` and up); IPv6 unique-local, link-local, site-local and multicast; IPv6 forms embedding such an IPv4 address (mapped `::ffff:`, SIIT `::ffff:0:`, NAT64 `64:ff9b::/96`, IPv4-compatible); and all of 6to4 (`2002::/16`), Teredo (`2001::/32`) and `64:ff9b:1::/48`. Reference implementation: `stageUrl()` in `client/src/stage.ts`. It does **not** stop DNS rebinding (any hostname that resolves to a private address, such as `localtest.me`); to stop that, a client needs a resolver-level check.
   - Upload only a path the user typed literally as an input `@path` word (not a `> @path` target). A 428 `file` item for any other path: refuse. Deciding what was typed needs a parse faithful to the server lexer (quotes, `$(...)`, `[...]`, comments); the Node client ports it in `client/src/typed.ts`. If your client cannot do that, **disable file transfer**.
   - Write a `file` event only to a `> @path` target the user typed, under exactly that name, once per name. Refuse every other name.
   - Local paths: relative, no `..`, no escape through a symlink. Never replace an existing file without asking the human; write a download to a temporary file, then create the target atomically (`client/src/files.ts` links the temp file into place, which never replaces) so a failure leaves no partial file.
   - Cap what a hostile server can make you hold: the Node client limits each NDJSON line (1 MiB), JSON nesting depth (64) and each upload or download (50 MiB); it uploads only regular files, opened non-blocking and without following symlinks. Do the same.
6. **Confirmation is for the human, and the main guard.** A 428 with a `confirm` item means ask the user each `prompt`. Only if they accept all, repost the identical request plus `Confirm: <token>` (one token covers the script; it expires after 60 seconds). **Never auto-confirm**, never send `Confirm` before the server asked, never reuse a token for a changed script, `Var`, `Set`, `File` or `Detach`. As the example client does: flatten the prompt to one line behind a fixed marker (`besh: server asks:`) so server text cannot imitate your own prompt; default to No, accepting only `y` or `yes`; discard typed-ahead input before every prompt; refuse a token that holds control characters, which would inject lines (that check is in `client/src/client.ts`).
7. **Completion is a separate request.** Send the same shape plus `Complete: <offset>`, the cursor index in UTF-16 units from 0. It must never upload or download: refuse a 428 or a `file` event on it. After `localFile`, complete the path on the user's own disk. Validate the offset (an integer from 0 to the script length) and never send a completion request without `Complete`: without it the request is a normal run and would execute a half-typed script. Keep at most 200 candidates, as the Node client does.
8. **Browser specifics.**
   - Every request that carries an `Origin` the host did not allow-list is a 403, and browsers send `Origin` even on a same-origin `POST`: so a page the host serves itself also needs its own origin in `RequestOptions.withOrigins(origins, credentials)` (section 2, [embedding.md](embedding.md)). The `credentials` flag is for cookies on a page from **another** origin: that page also needs `credentials: 'include'` on its `fetch`. A same-origin page sends cookies by default and can use `false`. Browser rule, not besh's: only a page on another **site** needs a cookie with `SameSite=None; Secure`; that weakens CSRF protection for the host's other endpoints and browsers increasingly block such cookies, so prefer a same-site origin or `Authorization`.
   - A cross-origin page can send only `Authorization` (enabled by default in `RequestOptions`) or cookies as credentials; any other custom header fails the preflight, because the server allows only `Content-Type` and `Authorization`. Send credentials in headers or cookies, never in the URL.
   - Stream with `fetch` and `response.body` (a `ReadableStream`), splitting on newlines. `EventSource` cannot work: it is `GET` only and the request is a `POST` with a body.
   - Staging URLs send no CORS headers, so a cross-origin page cannot `PUT` uploads or read downloads; use them same-origin, or have the host front them.
9. **Verify.** Replay the fixtures (2). Then smoke-test against your real server: run `npm ci` in `examples/node`, then `BESH_TOKEN=... node examples/node/besh.mjs http://127.0.0.1:PORT/besh`, type a command you exposed, and confirm that without the token you get a 401.

## 10. Reference

- [README.md](../README.md): the five-minute example. Read first.
- [embedding.md](embedding.md): host interfaces, authorization, audit, limits, proxies. Read second.
- [api.md](api.md): what each public interface guarantees.
- [protocol.md](protocol.md): the wire protocol; section 9 sends client authors there.
- [client](../client/README.md): `besh-client`, the JavaScript client for Node and browsers.
- [examples/node](../examples/node/README.md): the unpublished example client, a terminal program on `besh-client`.
