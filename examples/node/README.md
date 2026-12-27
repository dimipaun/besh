# Besh example client (Node)

This is an **example** client for the Besh protocol in [`docs/protocol.md`](../../docs/protocol.md). It is **unpublished**: no package, no releases, no support promise. It exists to prove that a third party can build a client from the document, and to show the F48 guards a client must have. Copy it if it helps.

For your own project, use [`besh-client`](../../client/README.md) instead; it can be installed from npm once 0.1.0 is published. This example stays because it transfers files, which `besh-client` does not do yet.

- One file, `besh.mjs`. Node 22+ standard library only (imports `node:` modules only). No dependencies.
- Interactive: one script per line. `node examples/node/besh.mjs <endpoint-url>` (or set `BESH_URL`). Set `BESH_TOKEN` to send `Authorization: Bearer <token>` to the script endpoint (never to upload or download URLs).
- Options: `--raw` (do not send `Render: text`), `--set "errexit pipefail"`, `--max-bytes N` (cap on each upload and download, default 50 MiB).
- It carries `vars` between commands, uploads only `@path` words you typed as inputs, writes a `file` event only to a `> @path` target you typed, asks before overwriting or confirming, and never prints a capability URL in full.

Local paths must be relative, without `..`, and may not leave the working directory through a symlink. A download never overwrites an existing file unless you confirm, and never follows a symlink.

Which `@` words count as typed is decided by a port of the server lexer (quotes with backslash escapes in double quotes, `$(...)`, `${...}`, `[...]`, `{"..."}`, comments, word breaks on space, tab, CR, LF, control characters and `|;&<>` only). A path inside any of those constructs, mid-word, or in a script the port finds malformed is never typed. Uploads open the file non-blocking, refuse anything but a regular file, and read at most the cap.

Upload and download URLs must be http(s). A URL whose host is `localhost` (any case, trailing dots, subdomains), loopback, link-local, private, unspecified, IPv6 unique-local, link-local, site-local (`fec0::/10`) or multicast, IPv4 multicast, reserved and broadcast (224.0.0.0 and up), `198.18.0.0/15`, `192.0.0.0/24`, or an IPv6 form embedding such an IPv4 address (mapped, NAT64, IPv4-compatible) is refused without connecting, unless it has the same origin (scheme, host, port) as the script endpoint. This does not stop ANY hostname that resolves to a private address (DNS rebinding): `.local` names, the machine's own hostname, `localtest.me` and `127.0.0.1.nip.io` all reach loopback or the LAN. 6to4, Teredo, SIIT and `64:ff9b:1::/48` forms are not refused either. A real client needs a resolver-level check.

A completion request (`complete`) never uploads or downloads: a 428 or a `file` event on one is refused. Server text in a confirm prompt is flattened to one line behind a fixed `besh: server asks:` marker, and input typed ahead is discarded before any prompt (the client prints `discarded N lines`). The typed-ahead queue holds at most 1,000 lines or 1 MiB (counted in bytes), and one line at most 64 KiB. On overflow the client discards the whole queue (not just the oldest lines, so nothing runs without what the dropped ones set up) and prints `besh: discarded N lines of typed-ahead input` before the next prompt; a newline-less paste is read in full by readline before the cap applies. Only the `besh>` prompt consumes queued typed-ahead lines; variable, confirm and overwrite prompts discard them first. Once anything is lost, every further line is dropped too until that notice is printed, so the lines after an over-long one of the same paste never run or answer a prompt. At a prompt the outcomes differ: an empty line is an empty value (variable) or a decline (confirm), a lost or overflowed read stops the command (a variable prompt prints `input ended before the variable was provided`), and EOF stops it the same way. A fragment typed ahead WITHOUT Enter (e.g. `y`) is not discarded: the terminal holds it in line mode, out of the client's reach (the client does not own the terminal, so it cannot clear the partial line), and pressing Enter at a later `[y/N]` prompt then answers `y`. This is inherent to terminal line mode; do not type ahead before a destructive command. A paste still arriving in later chunks after the notice cannot be told from new typing and is accepted. Lines already queued when input ends (EOF) still run before the client exits. A malformed `BESH_TOKEN` (CR, LF, NUL or a non-Latin-1 character) is refused with a fixed message that omits the value.

Every piece of server text that reaches the terminal (output, errors, candidates and their descriptions, error bodies and their positions, prompts, file names) passes through `clean()`, which replaces C0 and C1 control characters, ESC, OSC and BEL included. Server fields are coerced to text without `String()` (a body like `{"toString":1}` cannot throw), any unexpected error ends the client with a fixed `besh: internal error`, and at most 200 completion candidates are kept. A 400 that names a bad `Var` header is handled by dropping the `Var` at the body's `line` (with a one-line notice), never by reading the `error` text. An error body that is not a JSON object (`null`, an array, a number) is treated as empty. A variable named `__proto__` is refused. A 400 position prints only `header` or `script` (else `?`) and integer line and column.

Prompts: an empty line answers a variable prompt with the empty string; end of input does not answer it. On EOF the client stops with "input ended before the variable was provided" and posts nothing, so `nounset` is not defeated. EOF at a confirm or overwrite prompt declines. The overwrite prompt (`<name> exists. Overwrite? [y/N]`, asked when a download would replace an existing file) discards queued typed-ahead lines first, like any prompt; only `y` or `yes` overwrites. A confirm token holding a control character or newline is refused.

`Client.complete(script, offset)` requires an integer `offset` from 0 to `script.length` (UTF-16 units) and throws a `TypeError` otherwise: without a `Complete` header the request would run the script.

Known gaps, left as follow-ups: bidi override characters are not neutralised, `vars` integers above 2^53 lose precision, an overwrite does not reset the file mode, and there is no hardlink fallback where `link` is unsupported.

## Tests

```
node --test 'examples/node/*.test.mjs'
```

The tests replay the fixtures in `docs/protocol/fixtures` against an in-test fake server on `127.0.0.1`. With `BESH_URL` set, the fixture cases run against that real server instead (a server running the demo host; the fake-only F48 tests still use the fake).
