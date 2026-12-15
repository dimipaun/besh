# Besh client protocol (client spec v0.1)

This is the contract between a Besh server and any client. The server is `besh-http`; the example client is `examples/node/besh.mjs`. Where this document and [`server-side-shell/spec.md`](server-side-shell/spec.md) disagree, this one wins (it applies the reconciliation findings cited as D/F numbers). The conformance cases are the thirteen fixtures in [`protocol/fixtures/`](protocol/fixtures); every status code and event below appears in one.

The protocol is stateless. Each request is one `POST` carrying a script; the server keeps nothing between requests. The client is the session store: it sends variables back (F27).

## Request

```
POST <endpoint> HTTP/1.1
Content-Type: application/x-besh
<transport credentials, host-defined, e.g. Authorization or a cookie>

Var: limit=2
Set: errexit

users | head -n $limit
```

- The method is `POST` and `Content-Type` is exactly `application/x-besh`. A different content type is a 400. The type forces a CORS preflight, so a hostile web page cannot run commands as a cookie-authenticated user (F36).
- A request with an `Origin` header is refused with 403 unless the host allow-lists that origin (F36, F40). Native clients send no `Origin`.
- The body is UTF-8: a header block, one **mandatory blank line** (even when there are no headers), then the script exactly as typed (F40). A body without the blank line is a 400.
- Authentication reads only transport credentials (HTTP headers or cookies), never the body (F11). Authentication is host-defined and outside this protocol.

### Headers

One header per line, `Name: value`, all UTF-8 (D15, D20, F24). Names are case-sensitive. An unknown header name is a 400.

| Header | Value | Rules |
| --- | --- | --- |
| `Var` | `name=<json>` | `name` matches `[A-Za-z_][A-Za-z0-9_]*`; the value is one line of JSON (string, number, boolean, null, list or record). A duplicate name is a 400. Values are data and are never re-parsed as script (F40). Nesting depth counts against the server's limits. |
| `File` | `<path>=<handle>` | `path` is the name used after `@` in the script. A path holding `=`, a space or non-ASCII is written as a JSON string: `File: "my file=1.csv"=<handle>`. `<handle>` is an upload URL taken from a 428 `upload` field, sent back verbatim. The reserved handle `/dev/null` discards the `> @path` output and needs no upload. |
| `Set` | space-separated flags | `errexit`, `nounset`, `pipefail`, as in bash `set`. |
| `Confirm` | `<token>` | A token from a 428 `confirm` item (see Confirmation). |
| `Render` | `text` | The server renders the result as a text table; each line arrives as a text record `{"line": "..."}` (D20). Without it, records arrive raw. |
| `Complete` | `<offset>` | Makes this a completion request (see Completion). `<offset>` is the cursor position in the script, counted from 0 in UTF-16 code units (a JavaScript or Java string index). |

## Responses

The status is sent before any output.

| Status | Meaning | Body |
| --- | --- | --- |
| 200 | Accepted and started. Not success: the `end` event carries the result. | NDJSON events, `Content-Type: application/x-ndjson`, chunked |
| 400 | Malformed request, or a script that does not parse. | `{"error": "...", "line": n, "column": n}`; `line` and `column` (1-based, within the body) are present when the error has a position in the body, as for a syntax error or a bad header |
| 401 | No or invalid credentials. | `{"error": "..."}` |
| 403 | Origin not allowed, or at least one denied command. | `{"error": "..."}`; for commands also `"denied": ["name", ...]` |
| 428 | Something is missing; nothing ran. | `{"missing": [...]}` |

Error and 428 bodies are one JSON object, `Content-Type: application/json`.

**Denied commands.** A script with any denied command runs nothing and gets a 403 listing every denied command in script order (F40): `"error": "not available: drop-db, frobnicate"`. An unknown command and a denied one are indistinguishable: both are "not available: <name>" (F50). This is decided before any 428, so a denied script never receives upload targets.

### 428: missing items

```json
{"missing": [
  {"kind": "file", "name": "./users.csv", "upload": "https://host/stage/<signed>"},
  {"kind": "variable", "name": "limit"}
]}
```

| Kind | Fields | Meaning |
| --- | --- | --- |
| `file` | `name`, `upload` | The script reads `@name` and no `File` header covers it. PUT the file to `upload`, then repost with `File: name=<upload>`. |
| `variable` | `name` | The script reads `$name` under `Set: nounset` and no `Var` covers it. |
| `confirm` | `name`, `prompt`, `token` | The command `name` needs the user's confirmation. |

A `confirm` item appears only once no file and no variable is missing (D12, F38): the handles are then stable, and the token covers them. So a response never mixes `confirm` with the other kinds.

### Confirmation

Ask the user each `prompt` of the `confirm` items. If every one is accepted, repost the identical request with `Confirm: <token>` added. There is one token for the whole script; it covers every `confirm` item (F17). The token is bound to the user, the script and the `Var`, `Set` and `File` headers, so changing any of them needs a new confirmation (F44). It expires after 60 seconds. Replaying the identical request inside that window is accepted (F44). A client must never send `Confirm` before the server has asked.

## Events

A 200 body is newline-delimited JSON: one object per line, each with a `type`.

| Type | Fields | Meaning |
| --- | --- | --- |
| `out` | `record` | One record from the end of the pipeline. A text line is `{"line": "..."}`. |
| `err` | `message` | One message from the error channel, in order with the output. |
| `file` | `name`, `download` | A `> @name` result is ready; `name` is the target as the user typed it and `download` is a capability URL to `GET` (F42). Sent before `end`. |
| `candidate` | `text`, `description` | One completion candidate. |
| `localFile` | none | Completion after `@`: the client completes a path on its own machine. |
| `ping` | none | Sent after 5 s of silence so that a dropped client is detected (F21). Ignore it. |
| `end` | `status`, `vars` | Sent exactly once, last. `status` is the exit status; `vars` holds **all** script-level variables, which the client sends back as `Var` headers with its next command (F27). |

- Ignore unknown `type` values (F21); the set can grow within v0.x.
- A response that stops without `end` was cut off. Report it as such and do not trust partial results.
- A non-zero `status` is a script failure, not a protocol failure.

## Completion

A request with `Complete: <offset>` asks for completions at that offset in the script; `Var` and the other headers apply as usual. The response is a 200 stream of `candidate` events and then `end` (F24). The server offers only commands the user may run.

When the cursor is directly after `@`, the stream has no `candidate` events and carries one `{"type":"localFile"}` event, then `end`. The server cannot list the client's files, so the client completes the path on its own disk.

## Cancellation

To cancel, close the connection. The server cancels the running pipeline (F21). A client has nothing else to send.

## Staging wire

File bytes never pass through the script endpoint (F47, F44).

- **Upload.** The 428 `upload` value is a capability URL: its path holds a signed handle that binds the user, the direction (upload) and an expiry (F39). The client sends a raw `PUT` with the file bytes as the body and **no credentials** (no `Authorization`, no cookies). It is write-once; a second `PUT` is refused. Any 2xx is success. The client then reposts with `File: <path>=<that same upload URL>`.
- **Download.** The `file` event's `download` is a capability URL for a `GET`, again with no credentials.
- A handle minted for another user, for the other direction, or past its expiry is refused by the server.

### What a client must refuse (F48)

A hostile server must not make a client read or write arbitrary local files.

- **Upload.** Upload only `@` paths that the user typed literally in the script. If a 428 `file` item names any other path, refuse it and do not upload.
- **Download.** Write a `file` event only to a `> @path` target the user typed literally in the script, and only the name exactly as typed. Refuse any other `name`, including a `../` path, an absolute path or a different spelling.

## Fixture format

A fixture is a UTF-8 text file in `docs/protocol/fixtures/`. It holds one or more exchanges, each a request and the response the server must give, replayed in order.

```
# comment lines come only before the first request
>>> POST /besh
Content-Type: application/x-besh
Authorization: Bearer test-token-not-secret
<blank line: ends the HTTP headers>
Var: limit=2
<blank line: ends the Besh headers; mandatory even when there are none>
users | head -n $limit
<<< 200
Content-Type: application/x-ndjson
<blank line>
{"type":"out","record":{"name":"alice"}}
{"type":"end","status":0,"vars":{"limit":2}}
```

- A request starts with a line beginning `>>> ` (column 0) followed by the method and path, then HTTP headers, a blank line, and the body (Besh headers, a blank line, the script). A response starts with `<<< ` followed by the status, then HTTP headers, a blank line, and the body. Trailing blank lines are ignored.
- Requests that expect success carry `Authorization: Bearer test-token-not-secret`; transport authentication is host-defined and the value is a dummy. Fixture 10 omits it on purpose.
- Compare a response by status, then by JSON value line by line, not by text. A fixture never contains `ping`: pings are timing-dependent, so a replay drops `ping` events before comparing.
- **Placeholders** stand for values the server mints: `<upload-url>`, `<download-url>` and `<token>`. They appear only as a whole JSON string value in a response (`"upload":"<upload-url>"`) and as a whole header value or the whole handle after `=` in a request (`Confirm: <token>`, `File: ./users.csv=<upload-url>`). On replay, a response placeholder matches any non-empty string and **binds** to the value received; the binding lasts to the end of the fixture, and each placeholder name is bound once per fixture. A later request substitutes the bound value. A placeholder used in a request before a response bound it is a fixture error. These three are the only placeholders.
- **`!disconnect`** is a line that may end the last response. The replayer reads the response lines before it, then closes the connection, and the server must cancel the pipeline; no `end` line is expected (fixture 08).
- Fixture commands (`users`, `t2r`, `head`, `cat`, `purge`, `slow-count`) come from the demo host. `purge` carries a confirmation; `drop-db` and `frobnicate` are denied or unknown.

| Fixture | Covers |
| --- | --- |
| `01-run` | 200 stream, `Var`, `Set`, `err`, `end` with `vars` |
| `02-missing-file` | 428 `file`, upload URL, repost with `File` |
| `03-missing-var` | 428 `variable` under `nounset` |
| `04-confirm` | `confirm` only after the file resolves, `Confirm` token |
| `05-syntax-error` | 400 with line and column |
| `06-render-text` | `Render: text` |
| `07-complete` | `candidate` events, `localFile` after `@` |
| `08-cancel` | `!disconnect` |
| `09-download` | `file` event with `download`; `File: ...=/dev/null` |
| `10-unauthenticated` | 401 |
| `11-denied` | 403 listing every denied command, before any 428 |
| `12-bad-var` | 400 for a duplicate and an invalid `Var` name |
| `13-cross-origin` | 403 for a foreign `Origin`; 400 for a wrong content type |
