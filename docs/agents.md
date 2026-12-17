# Integrating besh into a project (instructions for an AI coding agent)

You were told to "integrate besh into this project". Follow this page. Read it, then [README.md](../README.md) and [embedding.md](embedding.md) (read these first); consult [api.md](api.md) for what each interface guarantees and [protocol.md](protocol.md) only if you write a client. The first release is 0.1.0; its coordinates resolve once that release is published.

## 1. What besh is

besh embeds a small, deny-by-default shell in a Java 21 application: authenticated users POST a script (a pipeline of commands the host registered, `users | head -n 2`) and get NDJSON back. It is not a general remote shell, not a REST framework, and not a substitute for the host's own API.

Do not use it if the project is not on Java 21, if callers cannot be authenticated, or if the user only needs a few fixed endpoints.

## 2. Decide with the user BEFORE coding

Ask these and wait for answers. Never guess them.

1. **Which commands to expose.** List the candidates you found in the codebase and ask which, with what arguments. Start with the fewest.
2. **How callers authenticate.** Which existing mechanism (session cookie, bearer token, mTLS header...) identifies the user?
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
- `mayRun(user, command, args)`: the **run-time** check, just before the command executes, with the **resolved** arguments (after expansion). A variable value starting with `-` reaches the command as an option, so validate the arguments here.

Rules for your implementation:

- Deny by default: return true only on a positive match.
- Null-safe: `user`, `command` and `args` may be null; deny.
- Never throw. (An exception from an `Authorizer` is treated as a deny by the shell, but do not rely on that.)
- Never block. There is no plan-time deadline and the same check serves completion; a slow or hung lookup pins one of the user's request permits. Answer from a local cache, not a remote call.
- The `user` is whatever your `Authenticator` returned; it never comes from script variables.
- Unknown and denied commands look identical to the caller. Do not add messages that tell them apart.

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

    /** Run-time: the resolved arguments, after expansion. */
    @Override
    public boolean mayRun(String user, String command, List<Object> args) {
        return args != null && mayRun(user, command) && args.stream().allMatch(RoleAuthorizer::argumentOk);
    }

    // Example policy: plain values only, none that look like an option. Write the rule each command needs.
    private static boolean argumentOk(Object arg) {
        return arg instanceof String s && s.length() <= 200 && s.matches("[\\w@./:][\\w@./:-]*");
    }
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
- Never bind beyond loopback, or put besh behind a reverse proxy, without reading [embedding.md "Proxies and buffering"](embedding.md#proxies-and-buffering-u5). The default binds to loopback; `.transport(...)` changes that.
- Never expose a command that shells out, reads or writes files, or runs queries built from its arguments, unless the arguments are validated against a bounded set.
- Never use the in-memory file stager for real file transfer; it is test-grade. Supply a `FileStager` over real storage ([embedding.md](embedding.md#files-and-the-staging-endpoint)).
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
Authorizer authorizer = new RoleAuthorizer(user -> "alice".equals(user) ? Set.of("greet") : Set.of());
assertThat(authorizer.mayRun("alice", "greet")).isTrue();
assertThat(authorizer.mayRun("alice", "report")).isFalse(); // not granted
assertThat(authorizer.mayRun("alice", "greet", List.of("-rf"))).isFalse(); // option-like value
assertThat(authorizer.mayRun(null, "greet")).isFalse(); // no user
assertThat(authorizer.mayRun("mallory", "greet")).isFalse(); // unknown user
Authorizer broken = new RoleAuthorizer(user -> {
    throw new IllegalStateException("directory down");
});
assertThat(broken.mayRun("alice", "greet")).isFalse(); // a failing lookup denies
```

   Then, against the running endpoint, send a command the user is not granted and a command that does not exist, and assert the two responses are the same apart from the command name echoed back.
3. **Audit.** The default `LoggingAuditor` writes one request entry per request and one command entry per executed command through `System.Logger` named `besh.audit` at INFO (entries vanish if that logger is set above INFO). A throwing authorizer logs a WARNING on `besh.authorizer` (exception class only). See [embedding.md](embedding.md#audit).

## 9. Reference

- [README.md](../README.md): the five-minute example. Read first.
- [embedding.md](embedding.md): host interfaces, authorization, audit, limits, proxies. Read second.
- [api.md](api.md): what each public interface guarantees.
- [protocol.md](protocol.md): the wire protocol; only for client authors.
