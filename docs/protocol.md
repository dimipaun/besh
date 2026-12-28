# Besh client protocol (client spec v0.1)

This is the contract between a Besh server and any client. The server is `besh-http`; the JavaScript client is [besh-client](../client/README.md) (on npm), which transfers files in Node only; the example client is `examples/node/besh.mjs`. Where this document and [`server-side-shell/spec.md`](server-side-shell/spec.md) disagree, this one wins (it applies the reconciliation findings cited as D/F numbers). The conformance cases are the twenty-one fixtures in [`protocol/fixtures/`](protocol/fixtures); every status code and event below appears in one (except those under Outside the conformance table).

The protocol is stateless. Each request is one `POST` carrying a script; the server keeps nothing between requests, except the ids of recent ones that ran (see Request ids). The client is the session store: it sends variables back (F27).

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
- A request with an `Origin` header is refused with 403 unless the host allow-lists that origin (F36, F40). Native clients send no `Origin`. Browsers also send `Origin` on a same-origin `POST`, so a host that serves its own page allow-lists its own origin. A credentialed (cookie) request from an allowed origin also needs `Access-Control-Allow-Credentials: true` in the response, and that header is never sent with a wildcard origin (see CORS). More than one `Origin` header (even in a different case) is a 403, and more than one `Content-Type` header is a 400: the handler sees every value in `ProtocolHandler.headers`, and a repeated value is refused rather than picked from. HTTP header names are case-insensitive: `origin` and `ORIGIN` are the same header, and the map a transport gives the handler is case-insensitive (`ProtocolHandler.headers`), so the guard cannot be skipped by a change of case.
- The body is UTF-8: a header block, one **mandatory blank line** (even when there are no headers), then the script exactly as typed (F40). A body without the blank line is a 400.

### Body framing

- **Line ends.** In the header block a line ends with LF or CRLF, mixed freely; the blank line is therefore `LF LF` or `CRLF CRLF`. A single trailing CR is dropped from each header line; nothing else is trimmed.
- **`Name: value`.** The space after `:` is required (`Var:x=1` is a 400). The value is everything after that one space, verbatim: whitespace after it, leading or trailing, is part of the value and is not trimmed.
- **BOM.** A body that starts with a UTF-8 byte-order mark is a 400. Invalid UTF-8 is a 400.
- **Script.** The script is every byte after the blank line, exactly as sent, including any trailing newline and any CR. The server neither adds nor strips a newline. Fixtures hold a script without a trailing newline.
- **Duplicates.** A repeated `Set`, `Confirm`, `Render`, `Complete` or `Detach` header, and a repeated `File` path, is a 400 (a repeated `Var` name already is). Put several flags in one `Set` line.
- **Values.** An unquoted `File` path must not start with `"` (a quoted path is a JSON string). A path that contains a space or a non-ASCII character MUST be sent as a JSON string; an unquoted one is a 400 with `where` = `header`. A path with a control character is a 400 even as a JSON string. An unknown `Set` flag is a 400. A `Render` value other than `text` is a 400. A `Complete` offset below 0, above the script length, or between the two halves of a surrogate pair is a 400.
- **Positions.** A 400 for a script that does not parse reports `line` and `column` relative to the **script text**: line 1 is the first script line (not a body line), and the column counts UTF-16 code units from 1. A 400 for a header reports them, when it has them, relative to the **body**: line 1 is the first header line; a header error with no position (a wrong `Content-Type`, an invalid `File` handle) omits both. Every 400 body carries `"where"`: `"header"` (the request framing or a header, so `line` counts from the body) or `"script"` (the script text, so `line` counts from the script), which tells the two `line` bases apart. A header error's `error` text names the header (`duplicate Var: limit`).
- Authentication reads only transport credentials (HTTP headers or cookies), never the body (F11). Authentication is host-defined and outside this protocol.

### Request ids

A client should send the HTTP header `Besh-Request-Id` with a new random value for every `POST`, also for one that answers a 428. Only a retry after a 401 keeps the value of the refused request: that 401 may be the answer to a repeat of a request that ran. The value is 1 to 64 characters of `A-Z a-z 0-9 _ -`. A browser may send a `POST` again by itself when the connection breaks before the answer starts, and the page does not learn of it. By the id the server recognises the second one, so the script does not run twice (F120).

- A request whose id the same user already sent is a 409, while the first is being served and for 10 minutes after its script ran or was handed over. **A 409 does not say that nothing ran**: the first request may have run, and its answer is lost. Check before sending the script again.
- When nothing ran (any 4xx other than that 409, or a completion), the server forgets the id. After a 500 it may keep it.
- The id alone decides; the server does not compare the scripts. It is not a secret and gives no rights.
- Without the header nothing is checked. A malformed or repeated header is a 400 with `where` = `header`.
- It is an HTTP header, not a line of the body, because the server needs it before it counts the user's concurrent requests. A server before 0.3.0 ignores it, but refuses it in the preflight of a page on another origin.
- A repeat that gets another refusal first, such as a 401 or a proxy's own 403 or 429, does not reach this check, so the client then cannot know that the first request ran.
- The ids are kept in the memory of one server process, at most 100,000 for all users together, the oldest dropped first. After a restart, or on another node behind a load balancer, a repeat is not recognised.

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
| `Detach` | `true` | Asks the host to run the script in the background (see Background runs). Any other value, or `Detach` with `Complete` or `Render`, is a 400. |

## Responses

The status is sent before any output.

| Status | Meaning | Body |
| --- | --- | --- |
| 200 | Accepted and started, or queued (see Background runs). Not success: the `end` event carries the result. | NDJSON events, `Content-Type: application/x-ndjson`, chunked |
| 400 | Malformed request, a script that does not parse or has a bad argument, or a `File` handle the server rejects. | `{"error": "...", "where": "header" or "script", "line": n, "column": n}`; `line` and `column` (1-based, UTF-16 code units; see Positions) are present together when the error has a position. A rejected `File` handle also has `"file": "<path>"`, the `File` header's path, JSON-escaped |
| 401 | No or invalid credentials. Carries `WWW-Authenticate` (the scheme is host-defined). | `{"error": "..."}` |
| 403 | Origin not allowed, or at least one denied command. | `{"error": "..."}`; for commands also `"denied": ["name", ...]` |
| 409 | A request with the same `Besh-Request-Id` was already received (see Request ids). Its script may have run. | `{"error": "..."}` |
| 413 | The request body exceeds the server's limit. | `{"error": "..."}` |
| 428 | Something is missing; nothing ran. | `{"missing": [...]}` |
| 429 | The user has too many concurrent requests (F45). Carries `Retry-After`. | `{"error": "..."}` |

**Precedence.** When several statuses apply, the first of these wins: `Origin` not allowed (403) -> method (405) -> wrong `Content-Type` (400) -> 401 -> malformed `Besh-Request-Id` (400) -> 409 -> 429 -> 413 -> header or framing error (400) -> invalid `File` handle (400) -> script that does not parse, or an `&` that is refused (400) -> denied command (403) -> any other script error, such as a bad argument (400) -> missing file or variable (428) -> missing confirmation (428) -> run. A completion request (see Completion) is routed after the header check, so it skips the `File` handle, script-parse, denied-command and 428 steps. Two details: a plan error (a `where` script 400 raised by planning, not by the parser, such as a bad argument or planning that exceeds the time limit) comes after the 403 for a denied command, because denial is decided before any plan error other than a parse error (a plan error also comes before the 428 steps); and `script too long` is raised while the headers are parsed, so it comes before the `File` handle check. A 400 never names a command the user may not run (F50).

**Outside the conformance table.** Two more statuses exist that no fixture checks: 405 with `Allow: POST` for a method other than `POST` and `OPTIONS` (`OPTIONS` is the CORS preflight), and 500 for an unexpected server failure before the stream starts. The protocol handler sends `{"error": "internal error"}`; a transport-level 500 may be plain text with no CORS headers, so a client must not rely on a 500 body. A failure after the 200 started surfaces as a missing `end` event (see Events).

**Error texts.** Of an error body, only `where`, `file`, `denied`, `line` and `column` are stable. The `error` text is informational: a client must not parse it.

**Transport 413.** The HTTP transport may answer the size limit before the protocol handler runs: a backstop that sends `413` with `Content-Type: application/json`, `{"error": "request body too large"}` and no CORS headers. The precedence list applies to the protocol handler. A deployment should set the transport cap above the handler's cap, so that the handler's 413 normally wins.

**Malformed framing.** The transport may refuse malformed HTTP framing (invalid, signed or conflicting `Content-Length` / `Transfer-Encoding`) with a 400 JSON body `{"error":"bad request","where":"header"}`, no CORS headers and `Connection: close`, before the protocol handler runs; the JDK's own HTTP layer may answer some malformed framing first with its own non-JSON 400 or 501.

**Echoed variables.** Every `end.vars` entry the server emits is a valid `Var` under the server's own limits, so a client that echoes them back never locks itself into 400s. If a 400 with `where` = `header` still names a `Var` (an `invalid Var` or `duplicate Var` error), the client may drop that header (the one at the reported body `line`) and post again, or report the variable and stop, in both cases without reading the `error` text. Stopping is safer: without `nounset` a dropped variable is an empty string, and the script runs with it (D34).

Error and 428 bodies are one JSON object, `Content-Type: application/json`.

**Denied commands.** A script with any denied command runs nothing and gets a 403 listing every denied command in script order (F40): `"error": "not available: drop-db, frobnicate"`. An unknown command and a denied one are indistinguishable: both are "not available: <name>" (F50). This is decided before any 428, so a denied script never receives upload targets.

### 428: missing items

```json
{"missing": [
  {"kind": "file", "name": "./users.csv", "upload": "https://host/stage/<signed>"},
  {"kind": "variable", "name": "limit"}
]}
```

`missing[]` is in script order.

| Kind | Fields | Meaning |
| --- | --- | --- |
| `file` | `name`, `upload` | The script reads `@name` and no `File` header covers it. PUT the file to `upload`, then repost with `File: name=<upload>`. |
| `variable` | `name` | The script reads `$name` or `${name.field}` under `Set: nounset` and no `Var` covers it. |
| `confirm` | `name`, `prompt`, `token` | The command `name` needs the user's confirmation. |

A `confirm` item appears only once no file and no variable is missing (D12, F38): the handles are then stable, and the token covers them. So a response never mixes `confirm` with the other kinds.

### File handles (F9)

- The server never dereferences a `File` value: it does not fetch it, open it or follow it. The value must be `/dev/null` or an upload URL the server minted.
- The handle is the last non-empty segment of the URL's path, percent-decoded; the query and fragment are ignored. A value that is not an absolute `http` or `https` URL, has no path segment, or is a download URL (its handle has the wrong direction), is a 400. `FileStager.validate` takes that handle.
- A handle that is unknown, expired, minted for another user or not minted by this server is a 400 (`invalid file handle for ./users.csv`); one message covers all four so it is no oracle. The 400 body carries `"file": "<path>"`, so a client drops its cached handle for that path without reading the `error` text, then reposts without the `File` header, which yields a fresh 428 `file` item.
- A valid handle whose `PUT` has not landed (nothing was uploaded, or the upload is incomplete) is a 428 `file` item with a fresh upload URL, as if no `File` header were sent. This keeps the resolve loop a single path: every 428 `file` item means "upload this, then repost".

### Confirmation

Ask the user each `prompt` of the `confirm` items. If every one is accepted, repost the identical request with `Confirm: <token>` added. There is one token for the whole script; it covers every `confirm` item (F17). The token is bound to the user, the script and the `Var`, `Set`, `File` and `Detach` headers, so changing any of them needs a new confirmation (F44). It expires after 60 seconds. Replaying the identical request inside that window is accepted (F44), unless it has the same `Besh-Request-Id`. A client must never send `Confirm` before the server has asked.

- **Identical** means the same parsed values: the same script text and the same `Var` names and JSON values (numbers by exact decimal value: a `BigDecimal` comparison that ignores trailing zeros, so `1.0` equals `1` but `9007199254740993` differs from `9007199254740992`), `Set` flags (as a set), `File` path-to-handle pairs and the presence of `Detach`. `cmd &` and `cmd` with `Detach: true` are the same request (see Background runs), so a token for one is good for the other, but never for `cmd` in the foreground. Header order, spacing inside a JSON value and the `Authorization` credential's form do not matter.
- A `Confirm` that is invalid, expired, minted for another user or request, or not asked for is **ignored**, as if absent. The server then resolves the request normally and, if a confirmation is needed, issues a fresh 428 `confirm` with a new token. It fails closed: nothing a bad token says can run a script.
- There is one item per place in the script, so a command in a loop asks once. A command may ask for some of its options only. When its arguments are computed while the script runs, the `prompt` may show `<computed>` in place of a value, or say only that the command may need confirmation.
- **Bad arguments.** Arguments that are known before the run are checked before anything runs, in the whole script: a bad one is a 400 at the position of its command. One that is computed while the script runs is checked then, and gives an `err` event.
- **Status 125.** While the script runs, the server refuses a command that turns out to need a confirmation nobody was asked for, or that gets an option from a computed value. It sends an `err` event, and the command's status is 125. The script goes on unless `errexit` is set.

## Background runs

With `Detach: true` the server checks the script like any other, 403 and 428 included, but then hands it to the host instead of running it. The answer is a 200 with a `detached` event, whose `id` is the host's name for the job, and an `end` with `status` 0 and the request's variables unchanged. That status says only that the job was accepted. How to follow or cancel a job is up to the host, normally through commands.

A script that ends in `&`, such as `cmd &`, is the same request as `cmd` with `Detach: true`, so a user can start a job by typing it. Blank lines and comments may follow the `&`. A client must therefore expect a `detached` event also when it did not send `Detach`.

- The `&` runs one statement: a command, a pipeline, commands joined by `&&` or `||`, or a whole `if`, `for` or `while`. After several, as in `a; b &`, it is a 400 with `where` = `script` at the `&`. So is an `&` anywhere but at the end, as in `a & b`.
- `Render: text` is ignored when the script ends in `&`, because the answer has no output. `Detach: true` with `Render` stays a 400.
- A literal `&` must be quoted (`'a&'`): a backslash outside quotes does not escape it, so `echo a\&` runs `echo a\` in the background.
- A server whose host does not run scripts in the background answers 400: with `where` = `header` for `Detach`, and with `where` = `script` at the `&` for a script that ends in one.
- A script that uses `@path`, as input or as output, is a 400 with `where` = `script` at the first one: file handles expire before a job may start.
- After a 4xx other than 409 nothing was queued. After any other answer without a `detached` event, the client does not know whether the job was accepted. Sending the request again may start a second job, so ask the user first.

## Events

A 200 body is newline-delimited JSON: one object per line, each with a `type`.

| Type | Fields | Meaning |
| --- | --- | --- |
| `out` | `record` | One record from the end of the pipeline. A text line is `{"line": "..."}`. |
| `err` | `message` | One message from the error channel, in order with the output. It is not always an error: `time` in front of a pipeline sends the elapsed time as one, such as `real 12.345s`. |
| `file` | `name`, `download` | A `> @name` result is ready; `name` is the target as the user typed it and `download` is a capability URL to `GET` (F42). Sent before `end`. |
| `candidate` | `text`, `description` | One completion candidate. |
| `detached` | `id` | The script was handed to the host to run in the background (see Background runs). Sent before `end`. |
| `localFile` | none | Completion after `@`: the client completes a path on its own machine. |
| `ping` | none | Sent after 5 s of silence so that a dropped client is detected (F21). Ignore it. |
| `end` | `status`, `vars` | Sent exactly once, last, except after an output-limit cut-off or when `vars` does not fit the output limit (see below): then it is omitted. `status` is the exit status; `vars` holds **all** script-level variables, which the client sends back as `Var` headers with its next command (F27). Values may be `null`. |

- Ignore unknown `type` values (F21); the set can grow within v0.x.
- **Oversize `vars`.** When the writer cannot fit `end.vars` within that limit, it writes an `err` notice and then closes the stream without an `end` event. A client treats this as a cut-off stream and keeps its previous variables (the rule below). So `end` is written exactly once, except in this case and after an output-limit cut-off (the writer sends no `end` once it has truncated output), where it is omitted.
- A response that stops without `end` was cut off. Report it as such and do not trust partial results.
- A non-zero `status` is a script failure, not a protocol failure.
- **Variables.** On a 200 `end`, the client **replaces** its variables with `end.vars`, so a variable the script unset disappears. The exception is a completion request (below): its `end.vars` is `{}` and the client must not apply it. On a 4xx, or a stream cut off before `end`, the client keeps the variables it had.

## Completion

A request with `Complete: <offset>` asks for completions at that offset in the script; `Var` and the other headers apply as usual. The response is a 200 stream of `candidate` events and then `end` (F24). The server offers only commands the user may run.

A completion request never gets 400 for a script that is partial or does not parse (the unparseable part just yields no candidates), never 403 for a denied command (it is not offered) and never 428 (missing files, variables and confirmations are ignored). It still gets 400 for a bad header or offset or a wrong `Content-Type`, 403 for a disallowed `Origin` (the CSRF and content-type checks run before `Complete` is routed), 401, 413 and 429. Its `end` carries `status` 0 and `vars` `{}`; the client must not replace its variables from it.

A candidate's `text` replaces the word that starts after the last whitespace character (space, tab, CR or LF), `|`, `;` or `&` before the cursor; text after the cursor is ignored. For a `$` completion the `text` is the whole word including the `$` (for example `$owner.role`). Offsets are UTF-16 units; an offset between the two halves of a surrogate pair is a 400 (see Values).

When the word before the cursor starts with `@` (the cursor directly after `@` or inside a longer `@` word, including a redirect target), and the cursor is not inside an open single or double quote or an unclosed `$(` or `[`, the stream has no `candidate` events and carries one `{"type":"localFile"}` event, then `end`. The server cannot list the client's files, so the client completes the path on its own disk. A `localFile` event carries no candidates.

## Cancellation

To cancel, close the connection. The server cancels the running pipeline (F21), but not a job that was already detached. A client has nothing else to send.

## Staging wire

File bytes never pass through the script endpoint (F47, F44).

- **Upload.** The 428 `upload` value is a capability URL: its path holds a signed handle that binds the user, the direction (upload) and an expiry (F39). The client sends a raw `PUT` with the file bytes as the body and **no credentials** (no `Authorization`, no cookies). It is write-once; a second `PUT` is refused. Any 2xx is success. The client then reposts with `File: <path>=<that same upload URL>`.
- **Download.** The `file` event's `download` is a capability URL for a `GET`, again with no credentials.
- **No CORS.** Staging endpoints send no CORS headers, so a browser on another origin cannot `PUT`, or read a `GET` response, from script: staging URLs are for non-browser or same-origin clients, or the host must front them.
- **Headers.** The test-grade staging endpoint sends `Cache-Control: no-store`, `Referrer-Policy: no-referrer` and `X-Content-Type-Options: nosniff` on every response; a download also sends `Content-Disposition: attachment` and `Content-Security-Policy: sandbox`.
- A handle minted for another user, for the other direction, or past its expiry is refused by the server (a 400, see File handles).

## CORS

For an allow-listed origin, the server answers `OPTIONS <endpoint>` with 204 and `Access-Control-Allow-Origin: <that origin>`, `Access-Control-Allow-Methods: POST`, `Access-Control-Allow-Headers: Content-Type, Besh-Request-Id` (plus `Authorization` when the host uses it), `Access-Control-Max-Age` and `Vary: Origin`. Every protocol-handler response to an allow-listed origin carries `Access-Control-Allow-Origin` and `Vary: Origin` (a transport-level 413, 500 or 404 carries no CORS headers). A preflight from any other origin is a 403 with no CORS headers. Origins are compared as exact strings. For credentialed requests the answer also carries `Access-Control-Allow-Credentials: true`, never together with a wildcard origin. Every response to an allow-listed origin also carries `Access-Control-Expose-Headers: Retry-After, WWW-Authenticate`; it is never sent without an allowed `Origin`. `Origin: null` never matches the allow-list, even if the list contains the text `null`. The wire `Response.start` takes the extra headers for this.

## Security notes

- A capability URL is a bearer secret until it expires: anyone holding it can use it. Neither side logs it. Every response that carries one or serves staged bytes (a 428 `file` item, a `file` event, the staging `PUT` and `GET`) sends `Referrer-Policy: no-referrer` and `Cache-Control: no-store`.
- A client accepts only `http` and `https` upload and download URLs.
- A 400 never names an unavailable command (F50).

### What a client must refuse (F48)

A hostile server must not make a client read or write arbitrary local files.

"Typed literally" means an `@` word outside any quotes in the script text the user typed, compared as written.

- **Upload.** Upload only input `@path` words (an argument such as `cat @./users.csv`). A `> @path` target is never an upload. If a 428 `file` item names any other path, refuse it and do not upload.
- **Download.** Write a `file` event only to a `> @path` target word the user typed literally, and only the name exactly as typed. Refuse any other `name`, including a `../` path, an absolute path or a different spelling. The server sends at most one `file` event per target; a client refuses a second one for the same name.
- **URLs.** A client follows an upload or download URL only if its scheme is `http` or `https`.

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
- Compare a response by status, then by JSON value line by line, not by text. A `ping` line in a fixture (17) only marks where one may appear: pings are timing-dependent, so a replay drops `ping` events from both sides before comparing.
- **Placeholders** stand for values the server mints: `<upload-url>`, `<download-url>` and `<token>`, each optionally numbered (`<upload-url:2>`) so one fixture can hold two of a kind; the numbered form is a separate name. They appear only as a whole JSON string value in a response, in the field of their kind (`"upload":"<upload-url>"`, `"download":"<download-url>"`, `"token":"<token>"`), and as a whole header value or the whole handle after `=` in a request (`Confirm: <token>`, `File: ./users.csv=<upload-url>`). On replay, a response placeholder matches any non-empty string and **binds** to the value received; the binding lasts to the end of the fixture, and each placeholder name is bound once per fixture. A later request substitutes the bound value. A placeholder used in a request before a response bound it is a fixture error. These three are the only placeholders.
- **`!disconnect`** is a line that may end the last response. The replayer reads the response lines before it, then closes the connection, and the server must cancel the pipeline; no `end` line is expected (fixture 08).
- Fixture commands (`users`, `t2r`, `head`, `cat`, `purge`, `company`, `slow-count`) come from the demo host. `purge` carries a confirmation, and `company` one for `--remove` only; the demo host limits a body to 64 bytes (fixture 15) and a user to one concurrent request (fixture 16); `drop-db` and `frobnicate` are denied or unknown. The demo host gives every detached script the id `job-1` and never runs it (fixtures 19 and 21).

| Fixture | Covers |
| --- | --- |
| `01-run` | 200 stream, `Var`, `Set`, `err`, `end` with `vars` |
| `02-missing-file` | 428 `file`, upload URL, repost with `File` |
| `03-missing-var` | 428 `variable` under `nounset` |
| `04-confirm` | `confirm` only after the file resolves, `Confirm` token |
| `05-syntax-error` | 400 with `where` = `script`, line and column relative to the script text |
| `06-render-text` | `Render: text` |
| `07-complete` | `candidate` events, `localFile` after `@` |
| `08-cancel` | `!disconnect` |
| `09-download` | `file` event with `download`; `File: ...=/dev/null` |
| `10-unauthenticated` | 401 |
| `11-denied` | 403 listing every denied command, before any 428 |
| `12-bad-var` | 400 for a duplicate and an invalid `Var` name; `where` = `header`, position relative to the body |
| `13-cross-origin` | 403 for a foreign `Origin`; 400 for a wrong content type |
| `14-invalid-handle` | 400 with the machine-readable `file` field, then the fresh 428 |
| `15-too-large` | 413 |
| `16-too-many` | 429 with `Retry-After` |
| `17-ping` | a `ping` event in a stream |
| `18-confirm-option` | a read without a `confirm`, the destructive form with one, and a 400 for a bad option before anything runs |
| `19-detach` | `Detach`: the `confirm` first, then the `detached` event, and a 400 for an `@path` |
| `20-repeat` | `Besh-Request-Id`: a repeated request is a 409 and does not run |
| `21-background` | a script that ends in `&`: the `confirm` first, then the `detached` event, a 400 after several statements, and a 400 for an `@path` |
