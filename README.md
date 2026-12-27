# besh

Backend Shell 🐚: embed a small, safe shell in your Java application and let authenticated users script it over HTTP. A script is a pipeline of commands you registered (`users | head -n 2`), run as the caller, streamed back as NDJSON.

- **Deny by default.** Nothing runs until you allow-list it; every command is checked at plan time and again at run time with its resolved arguments.
- **Bounded.** Script size, pipeline depth, loop iterations, output bytes and per-user staging are limited over HTTP, and reaching a limit gives an error. Execution time is limited too, but by default a command must cooperate to be stopped ([details](docs/embedding.md#limits)).
- **Stateless.** One `POST` per script; the client carries variables between requests.
- **Built-ins.** Text/record conversion, filtering and logic commands ship with the core.

Requires Java 21. Maven artifacts (group `io.github.dimipaun`): `besh-core` (shell, API) and `besh-http` (HTTP server, JDK `HttpServer`, no servlet container).

## Embed in five minutes

Register a command (a picocli `@Command` that implements `ShellCommand`):

```java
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
```

Allow it and start serving. `AllowListAuthorizer` allows commands by name for every authenticated user (it ignores the user); it is the quickstart and simple case. A real host implements the `Authorizer` interface against its own permission model: see [docs/agents.md](docs/agents.md) or [docs/embedding.md](docs/embedding.md#authorization).

```java
Shell shell = Shell.builder()
        .command(Greet.class)
        .authorizer(AllowListAuthorizer.of("greet"))
        .build();
Besh besh = Besh.http(shell)
        .authenticator(h -> h.getOrDefault("Authorization", List.of()).contains("Bearer change-me")
                ? Optional.of("alice") : Optional.empty());
int port = besh.start();
```

(Imports omitted; everything is under `io.github.dimipaun.besh`, plus `picocli.CommandLine`. Import `api.Record` by name, not `api.*`: a wildcard makes `Record` ambiguous with `java.lang.Record`.) Then:

```
curl -N -H 'Content-Type: application/x-besh' -H 'Authorization: Bearer change-me' \
     --data-binary $'\ngreet there' http://127.0.0.1:PORT/besh
```

Notes, honestly:

- `Besh.http(...).authenticator(...)` is **required**: there is no default, and `start()` throws without one, so a server never starts unauthenticated. Replace the token check above with your real authentication.
- Without a configured authorizer the shell denies every command (including the built-ins). Unknown and denied commands look the same to the caller, apart from the echoed command name.
- By default the server binds to loopback on an ephemeral port at `/besh`; `start()` returns the port. Use `.transport(...)` to change that.
- The staging endpoint (`/staging`, for `@file` uploads and `> @file` downloads) serves an in-memory stager and is **test-grade**. For real file transfer, give the shell your own `FileStager`. See [docs/embedding.md](docs/embedding.md).
- The body is a header block, a blank line (mandatory), then the script, hence the leading `\n` above.

## Where next

- Integrating with an AI coding agent: hand it [docs/agents.md](docs/agents.md).
- [docs/embedding.md](docs/embedding.md): host interfaces, authorization, audit, limits, thread context, multi-node, proxies, migrating a picocli REPL.
- [docs/protocol.md](docs/protocol.md): the wire protocol and its conformance fixtures.
- [docs/api.md](docs/api.md): what each public interface guarantees.
- [client](client/README.md): `besh-client`, the JavaScript client for Node and browsers. Install it with `npm install besh-client`. In Node it can also transfer files.
- [examples/node](examples/node): an example terminal client on `besh-client` (Node 22.13+, unpublished).
