# A published JavaScript client for besh

Owner: Dimi Paun. Date: 2026-12-27. Written against besh 0.2.0 (`285ee65`).

## Why

`examples/node/besh.mjs` proves that the protocol can be implemented, but it is an unpublished example. It is one file that mixes the protocol with a terminal REPL and local file access, it imports `node:` modules, and it never sends `Detach`. A host that has both a command-line tool and a web terminal must therefore write the protocol twice, including the parts that are easy to get wrong: the confirmation loop, streaming, and what to do when an answer is cut off.

This package is the protocol only, in one tested place. The user interface stays with the host.

**Done looks like this:** a command-line tool on Node 20 and a React page can each run a script, stream its output, ask for confirmation and start a background job with fewer than 60 lines of their own code, and neither contains any protocol parsing.

## Scope

In the first version:

- run a script and stream its events
- the 428 loop for `confirm` and `variable` items
- `Detach`
- completion
- variables carried from one run to the next
- cancelling

Not in the first version:

- **File transfer** (`@path` uploads and `> @path` downloads). It needs a local file system, a port of the server's lexer and the staging-URL guards, and it does not work across origins in a browser. The client sends no `File` header and refuses `file` items and events. It can come later as a separate entry point, `besh-client/files`, for Node only.
- A REPL, a terminal renderer, React components or a command-line binary.
- React Native, whose `fetch` does not stream response bodies.

## The package

- Name: `besh-client` (question 1). Folder: `client/`. Licence and author as in the rest of the repository.
- TypeScript source with published type declarations. **No runtime dependencies.**
- One build for Node 20 or later and current browsers. It uses only `fetch`, `AbortSignal`, `TextDecoder` and web streams, and imports no `node:` module.
- It works with both `import` and `require`, because command-line tools compiled to CommonJS still run on Node 20 releases that cannot `require` an ES module.
- `package.json` has `main` and `types` beside `exports`, because TypeScript projects with `moduleResolution: node` do not read `exports`.
- No side effects on import and nothing written to the console.

## API

The names are a proposal. The behaviour below is the requirement.

```ts
import { BeshClient, clean } from 'besh-client';

const client = new BeshClient({
  endpoint: 'https://example.com/besh',
  headers: async ({ unauthorized }) => ({ Authorization: `Bearer ${await token({ refresh: unauthorized })}` }),
});

const result = await client.run('company --remove 101', {
  set: ['errexit', 'nounset', 'pipefail'],
  signal: controller.signal,
  onOut: (record) => print(record),
  onErr: (message) => printError(message),
  confirm: async (items) => askTheUser(items),   // [{ command, prompt }], returns true or false
  variable: async (name) => askForValue(name),   // a JSON value, or undefined to give up
});
```

### Options of the client

| Option | Meaning |
| --- | --- |
| `endpoint` | Absolute URL, or in a browser a path on the same origin. |
| `headers` | An object, or a function (it may be async) called **before every POST**, so that a token can be refreshed between the question and the confirmed request. |
| `credentials` | Passed to `fetch`. Default `same-origin`. |
| `fetch` | A replacement for the global `fetch`, for tests and for hosts that wrap it. |
| `vars` | Starting variables. |
| `limits` | Longest NDJSON line (default 1 MiB), JSON depth (64), error body (64 KiB). |

### Options of `run`

`set`, `render: 'text'`, `detach: true`, `signal`, and the callbacks above. `onOut` and `onErr` may return a promise. The client waits for it before it reads on, so a slow consumer slows the stream down and does not fill memory.

### What `run` returns

`run` resolves with exactly one of these. It throws only for wrong use (a bad option, a second run while one is going) and when a callback of the caller throws. In that case it closes the connection first.

| `kind` | Fields | When |
| --- | --- | --- |
| `end` | `status`, `vars` | The script ran. A non-zero `status` is a script failure, not an error of the client. |
| `detached` | `id` | The host queued the script. |
| `refused` | `httpStatus`, `error`, `where`, `line`, `column`, `denied`, `retryAfter`, `body` | A 4xx or 5xx: the script did not run. |
| `declined` | `items` | The user said no, there is no callback for the item, or `variable` returned `undefined`. Nothing ran. |
| `unsupported` | `items` | The server asked for a file. Nothing ran. |
| `cancelled` | `started` | The caller's `signal` was aborted. |
| `cutOff` | `started`, `reason` | A network error, or a stream that stopped without `end`. |

- `started` is false only when it is certain that nothing ran: the request was never sent, or the last answer was a 428. In every other case it is true, meaning "may have run".
- `body` is the raw text of the error answer. A host often puts its own login filter in front of besh, which answers with its own JSON. The caller must be able to read that, so a body that is not besh JSON is not an error. The besh fields are then absent.

`client.vars` reads and replaces the variables. `client.complete(script, offset, { signal })` returns `{ candidates, localFile }`, or the same `refused`, `cancelled` and `cutOff` results.

## Rules the client must keep

`docs/protocol.md` is the contract. These are the rules where a mistake does harm.

1. **Never run a script twice by itself.** The client never resends after a network error, a cut-off stream, a 5xx or a 429. It posts again only after a 428 it has answered, and **once** after a 401, because a 401 proves that nothing ran. For that one retry it calls `headers` with `unauthorized: true`. A second 401 is a `refused`.
2. **Never confirm by itself.** `Confirm` is sent only with a token from this run's last 428, after `confirm` returned exactly `true`. Without a `confirm` callback the result is `declined`. There is no "yes to all" option.
3. **The confirmed request is identical** to the one that was asked about: same script, variables, flags and `Detach`. The client keeps its own copy, so that a caller who changes `client.vars` while the question is open does not change the request.
4. **An expired token asks again.** Tokens last 60 seconds. If the user takes longer, the server answers with a new 428 and `confirm` is called again. Such an item says `repeated: true`, so that the interface can explain why. After five 428 answers in one run the client gives up with `declined`.
5. **Variables.** On `end` the client replaces its variables with `end.vars`. In every other case it keeps the old ones, and it never takes them from a completion. Only names that match `[A-Za-z_][A-Za-z0-9_]*` are kept or sent, and `__proto__` is refused.
6. **Header injection.** Variable values are sent as one line of JSON. A flag, variable name or token that contains a control character is refused before anything is sent.
7. **Redirects** are not followed (`redirect: 'error'`).
8. **A 200 must be a besh answer.** A 200 whose content type is not `application/x-ndjson` is a `cutOff`. This happens with login pages and proxies.
9. **Decoding.** A multi-byte character split across two chunks stays whole. `ping` and unknown event types are ignored, and so is anything after `end`. A last line without a newline counts only if it is a complete event.
10. **Hostile server.** An over-long line, JSON that is nested too deeply, a line that is not JSON, or an event with the wrong field types ends the run with `cutOff`. The client keeps at most 200 completion candidates.
11. **One run at a time** per client, because each run replaces the variables. Completion may overlap a run. A host that wants parallel runs creates several clients.
12. **Cancelling** closes the connection, at any point: while `headers` is pending, during the POST, while a question is open, or during the stream. A cancelled run calls no further callbacks.
13. **`Detach` with a lost answer** is a `cutOff` with `started: true`. The documentation says to list the jobs before sending the script again.

## Showing server text safely

Records and messages are given to the caller unchanged, because a program may need the exact data. The package exports two functions, and the README shows both in use:

- `clean(text)`, for terminals. It replaces C0 characters except TAB and LF, DEL, and C1 with `?`, as the example does. It also replaces the bidirectional controls U+202A to U+202E and U+2066 to U+2069, which the example does not.
- `oneLine(text)`: `clean`, plus all white space collapsed to single spaces.

The `prompt` given to `confirm` has **already** been through `oneLine`, because a prompt that imitates the interface around it is the case that does real harm. The README tells browser users to insert server text as text and never as HTML.

## Tests

- **Fixtures.** Replay every file in `docs/protocol/fixtures` that does not need file transfer, against a fake server and against the demo host, as the example's tests do. The file fixtures (02, 04, 09 and 14) assert that the client answers `unsupported` or sends no `File` header. A test fails when a new fixture is added and not listed, so a protocol change cannot be missed.
- **One test for each numbered rule above**, each of which fails when the rule is removed. Count the POSTs the fake server receives in the tests of rules 1 and 2.
- **Streaming.** Output reaches `onOut` while the server is still sending. The same stream, delivered one byte at a time, gives the same events.
- **Packaging.** Install the output of `npm pack` into an empty project. Run it with `import` and with `require` on Node 20 and on the newest LTS, and type-check a small TypeScript consumer with `moduleResolution` set to `node`, `node16` and `bundler`.
- **Browser.** One test in a real headless browser against the demo host, from an allow-listed second origin: run, confirm, cancel. This is the only check of CORS and of streaming in a browser.
- `./gradlew build` does not start to depend on npm. The JavaScript checks are a CI job of their own.

## Versions and release

- The package has its own version, starting at `0.1.0`, and its own notes in `client/CHANGELOG.md`. The README says which besh versions it was tested with.
- Its tags are `client-vX.Y.Z`. They do not match the `v*` pattern of the Maven release, and the new workflow must not match `v*` either.
- Publish from GitHub Actions with npm trusted publishing and provenance, so that no npm token is stored. The first publish may have to be done by the owner by hand, because npm may require that the package exists before a trusted publisher can be set. Check this in the npm documentation first.
- As with the Maven release, the owner performs every step that touches the registry, and the workflow file goes to `docs/pending-workflows/` for the owner to copy.

## Documents

- `client/README.md`: install, a Node example with a confirmation, a browser example, the table of results, the text-safety section.
- `docs/agents.md`, section 9: use this package first, and write a client from the document only for another language or for file transfer.
- `docs/protocol.md` and the root `README.md`: link to the package.
- `examples/node` stays as it is, as the reference for file transfer. Its README links to the package.

## Order

1. The client with run, streaming, results and rules 1 to 12, with the fixtures. This is enough for a host to start against a packed tarball.
2. `Detach` and completion.
3. Packaging tests, the browser test, documents, release.

## Questions for the owner

1. **Name.** `besh-client` or a scoped name such as `@<your npm user>/besh-client`? On 2026-12-27 the registry answered 404 for both `besh` and `besh-client`, so both looked free. I recommend `besh-client`.
2. **Should the example be rebuilt on this package later,** so that the repository holds one implementation of the protocol and not two? I recommend yes, together with file transfer, and not in this version.
