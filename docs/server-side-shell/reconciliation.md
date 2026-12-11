# Besh: reconciliation of the design notes against the repository

Checked against `origin/main` at `a6d2e1e` (Initial commit) on 2026-12-10. Owner: Dimi Paun.

This document amends [`spec.md`](spec.md). **Where the two disagree, this document wins.** Decisions are `D1`–`D23`, findings `F1`–`F50`, unverified items `U1`–`U6`; no numbers were in use before this block.

## What the repository already has

The repository is greenfield. It holds three files: `README.md` ("# besh / Backend Shell 🐚"), `LICENSE` (Apache License 2.0) and a Java `.gitignore` that ignores `*.jar` and lacks `build/` and `.gradle/` (F34). It has no build, no source, no CI and no rules file (`CLAUDE.md`, `AGENTS.md`). Every module below is new.

| Spec concept | What the repository has |
| --- | --- |
| Existing REPL, ~50 picocli commands, `out`, common base class | Nothing: it lives in the author's host application, not here (F1) |
| Name "Besh" | The repository is already named `besh`, and the README says "Backend Shell" (F2) |
| Apache 2.0 license file | `LICENSE` is already Apache 2.0 (F2) |
| Gradle multi-module build, CI, Maven Central publishing | Nothing |

## Capability map (approved, D2, amended by D19)

| Module id | Responsibility | Depends on |
| --- | --- | --- |
| `build` | Gradle multi-module skeleton (`core`, `http`), Java 21 toolchain, CI build workflow | none |
| `record` | The JSON/NDJSON codec and the text-table and JSON renderers (the `Record` interface and its small default `OrderedRecord` ship with the public API) | build |
| `language` | Lexer and parser with token positions, the AST, quoting and expansion syntax, record literals, comments | build |
| `security` | Default Authorizer, Auditor and Limits behind the host interfaces | build |
| `engine` | The command interface, annotations, registry, planner type-check, sync and virtual-thread executors, queues, cancellation, exit status, lists, variables and flow control | record, language, security |
| `toolbox` | Built-in commands and the filter-expression language | engine |
| `staging` | FileStager default (in memory), handle minting and validation, `@file` and redirect resolution | engine |
| `protocol` | Request headers and script, the 428 resolve loop, the NDJSON event stream, server-side rendering, completion | engine, staging |
| `http` | The default transport: a neutral handler plus a JDK `HttpServer` adapter | protocol |
| `client-spec` | The versioned client protocol document, the fixtures the server tests replay, and one unpublished Node example client | protocol |
| `release` | Maven Central publishing, the tag workflow, owner-run signing and secrets | build |
| `how`, `mcp` | Follow-on slices with no tasks in this plan (D3) | engine, toolbox |

Gradle modules (published artifacts): `besh-core` (record, language, security, engine, toolbox, staging, the completion engine) and `besh-http` (protocol, http). `mcp` comes later. There is no client artifact (D19).

## Assumptions

- A1. "Besh" means this repository's library. The host application in "Starting Point" is a separate code base and the library's first embedder.
- A2. "Server" means the JVM that embeds Besh. "Client" means any program that speaks the wire protocol.
- A3. `main` is the default and release branch. Releases are cut from version tags on it.
- A4. The spec's "first version" (Bash Feature Scope) is the v1 this plan builds. Its "Phases" list describes the order for the host application and does not bind the library's build order.
- A5. One embedding JVM serves a request from start to finish. No request state is shared across nodes, except the confirmation key in F17.
- A6. Command names and options come from picocli annotations on the host's classes. Besh does not invent a second declaration format beyond `@Accepts` and `@Emits`.

## Findings

| # | Class | Module | Finding | Consequence |
| --- | --- | --- | --- | --- |
| F1 | Wrong | engine | "Starting Point" (the REPL, ~50 commands, `out`, the base class, "the existing endpoint" for completion) describes code that is not in this repository. | D4: migrating the host is out of scope. Besh ships an optional `BaseCommand` with `out()` forwarding to `print` and `emit()` beside it, plus a migration note. Spec Phase 2 is not planned here. |
| F2 | Exists | build | `LICENSE` is already Apache 2.0, and the repository and README already use the name besh / Backend Shell. | "Add the license file" is done; each module's POM metadata still names the license. The spec's name question is settled, though the sound-alike note stays as a non-blocking remark. |
| F3 | Wrong | toolbox | The protocol example `grep --where 'role == $owner.role'` expands `$owner` inside single quotes, which "Quoting and Expansion Rules" says are fully literal. | D8: the expression language resolves `$name` and `$name.field` from the context. Single quotes stay literal, and values are never spliced into expression text. |
| F4 | Open | engine | Variables: "Variables and Flow Control" leans towards "a list of records", while "Record Literals" and the `Var` header say any JSON value. | D9: any JSON value. `$(cmd)` yields a string when the command emits exactly one text record, and otherwise a list of records. |
| F5 | Gap | language | "Probably never: arrays" conflicts with lists in variables and with `...$ids`. | Resolution: lists are JSON values (D9) with spread `...`. There is no bash array syntax (`a[0]`, `${a[@]}`, `declare -a`). |
| F6 | Gap | language | Here documents appear in Shell Grammar and Phase 5, but Bash Feature Scope puts them in the second round. | Resolution: second round. They are not in this plan (D3). |
| F7 | Gap | toolbox | Converter names vary: `t2r`/`r2t` versus `from-csv`, `to-csv` and `parse`. `split` is called both a command and an operator. | Resolution: `t2r` and `r2t` are canonical. `from-csv`, `to-csv` and `parse` are not in v1. `split` is a built-in command, and `...$(split ',' "$csv")` spreads its output. |
| F8 | Gap | security | Audit is per pipeline in Security but per command in the extension table. | D10: one entry per request plus one per executed command with resolved arguments. |
| F9 | Gap | staging | `File: ./users.csv=https://…` lets a client name any URL for the server to fetch, which is server-side request forgery. | Resolution: the server accepts only handles its own FileStager minted, plus the reserved `/dev/null`. The stager validates every handle before resolving it. Anything else gets a 400. |
| F10 | Gap | security | The Authorizer decides on "given arguments", but variables and command substitution make arguments unknown at plan time. | Resolution: authorize twice. At plan time by command name, for every command in the script, so a denied script runs nothing; the same filter serves completion. At run time with resolved arguments, just before each command executes. |
| F11 | Gap | protocol | The client carries the session as `Var` headers, so any variable can be forged. | Resolution: variables are user data and never grant authority. The Authenticator reads only transport credentials, and Context exposes the authenticated user separately from variables. |
| F12 | Gap | build | No Java version is named; virtual threads need 21. | D5: Java 21. |
| F13 | Gap | record | No JSON library is named. | D6: Jackson, pinned in the version catalog. |
| F14 | Gap | http | "Single HTTP endpoint" names no server stack. | D7: a framework-neutral protocol handler plus a JDK `com.sun.net.httpserver` adapter. |
| F15 | Gap | engine | The registry default "classpath scanning" needs a library or a framework. | D17: explicit registration plus `java.util.ServiceLoader`. |
| F16 | Open | staging | Local output redirection syntax is open. | D11: `> @./out.log` is local, and a plain `> name` is a server-side object. `File: ./x=/dev/null` discards. |
| F17 | Open | protocol | Confirmation prompts are open. | D12: a 428 entry `{"kind":"confirm","prompt":…,"token":…}`, answered by a `Confirm: <token>` header. Resolution, amended in review round 2 (F44): the token is an HMAC over the user, the script, the `Var`, `Set` and `File` headers and an expiry, under a host-supplied key. A `confirm` item is only issued once files and variables resolve (F38), so the handles are already stable. The default key is random per process, so on several nodes the host must supply one (U3). |
| F18 | Open | engine | Thread-bound host state does not follow stages onto threads. | D13: an explicit Context plus a `ContextPropagator` hook. A host transaction does not span stage threads; this is documented. |
| F19 | Open | engine | Failure mid-pipe and dry-run are open. | D14: a failing stage cancels all stages, and side effects are not undone. No dry-run in v1. |
| F20 | Open | protocol | Header names and name/value syntax are open. | D15: `Var: name=<json>`. `File: <path>=<handle>`, with a JSON-string path when it holds `=`, a space or non-ASCII. `Set:` takes space-separated flags. UTF-8. |
| F21 | Gap | http | The JDK `HttpServer` sees a client disconnect only when a write fails, so a silent long command would never notice control-C. | Resolution: after N seconds of silence (default 5) the server writes `{"type":"ping"}`. Clients ignore event types they do not know. A failed write cancels the pipeline. The I-wire test proves this (U4). |
| F22 | Open | http | Proxy buffering and an event-stream alternative are open. | Resolution: chunked NDJSON only in v1, with no SSE. The ping lines also keep idle proxies from timing out (U5). |
| F23 | Gap | protocol | With clients in any language, table rendering would be re-implemented in each one. | D20: `Render: text` makes the server render. The default stays raw records. |
| F24 | Gap | protocol | Completion "builds on the existing endpoint", but the protocol has a single endpoint and none exists here. | Resolution, fixed in C-wire: the same endpoint with a `Complete: <cursor offset>` header. The response is `{"type":"candidate",…}` lines, then `end`. |
| F25 | Gap | security | The spec limits pipeline depth, output size and time, but the request itself is an untrusted input. | Resolution: `Limits` also bounds body size, header count, script length, literal nesting depth, loop iterations, buffered table rows (D20) and staged-object size. Every limit fails closed with a clear error. Execution time is enforced by the executor, output bytes by the response writer, and regex matching runs over a deadline-checked character sequence so a pathological pattern cannot outlive the time limit. |
| F26 | Gap | engine | Pipefail is "an optional mode" with no name. | Resolution: `Set: pipefail`, beside `errexit` and `nounset`. |
| F27 | Gap | protocol | "The final values of the variables" does not say which ones. | Resolution: all script-level variables, because the client is the session store. The total counts against the output limit. |
| F28 | Gap | engine | "A specific record shape" is a possible declaration. | Resolution: v1 kinds are `NONE`, `TEXT`, `RECORDS` and `ANY`. Shapes come later, as the spec allows ("start coarse"). |
| F29 | Gap | toolbox | `describe`, `test`, `each` and `split` are adopted in passing; `date` appears only in an example. | Resolution: the v1 toolbox is echo, cat, t2r, r2t, split, describe, select, get, sort, uniq, head, tail, count, group, grep (where), test and each. `date` is not built in. |
| F30 | Gap | build | No success criteria and no build or test commands. | The plan's acceptance lines and commands carry them (`./gradlew build`, `./gradlew :core:test --tests …`). Done means every example in `spec.md` that is in v1 scope runs as an end-to-end test in T20 or I1. |
| F31 | Gap | client-spec | With no shipped client (D19), nothing proves a third party can build one from the document. | D19 and D21: fixtures replayed by the server tests, plus a one-file Node example client smoke-tested against a real server in I-wire. |
| F32 | Gap | release | The release steps were "written from memory". | U1 and U2. The steps are owner-run, and T25 checks them against the current guides. |
| F33 | Gap | how, mcp | `how` appears in no phase; MCP is "later". | D3: both are follow-on slices with no tasks here. |
| F34 | Gap | build | The inherited `.gitignore` ignores `*.jar`, which would drop `gradle/wrapper/gradle-wrapper.jar`, and it does not ignore `build/` or `.gradle/`. | T1 amends `.gitignore`. |
| F35 | Gap | toolbox | `cat FILE` ("reads a file or staged object") and plain `> name` would read and write the server's own filesystem. | D22: in v1 the built-ins reach only FileStager objects. Server files are reached through host-written commands the host chooses to allow. |
| F36 | Gap | protocol | The protocol is a POST with the headers in the body, so a cross-origin `fetch` with a `text/plain` body is a CORS "simple" request: a hostile page can run commands as a cookie-authenticated user. | Resolution: requests must carry `Content-Type: application/x-besh`, which forces a preflight. A request with an `Origin` header is refused unless the host allow-lists that origin. |
| F37 | Wrong | language | The spec's "expected value after ':' at column 28" counts from zero and points at the `:` itself. | Resolution: columns are 1-based. The error points at the offending token (the `}`, column 31) and names the `:` it follows. |
| F38 | Gap | engine | D12 settles how a confirmation travels, but nothing says which commands need one. | Resolution: a `@Confirm("prompt")` annotation on a command. The planner turns each annotated command in the script into a `confirm` item, issued only after every file and variable resolves. |
| F39 | Gap | staging | Staged handles are not bound to anything, so user B could resolve a handle minted for user A, or pass a download handle as input. | Resolution: each handle binds the user, the direction (upload or download) and an expiry. `FileStager` takes the user; a cross-user, wrong-direction or expired handle is refused. |
| F40 | Gap | protocol | The edge cases of `Var` headers and of a partly denied script are unspecified. | Resolution: names match `[A-Za-z_][A-Za-z0-9_]*`. A duplicate name is a 400, and value nesting depth counts against `Limits`. Values are data and are never re-parsed as script. The blank line is mandatory even with no headers. A script with any denied command runs nothing and gets a 403 listing every denied command (F10). |
| F41 | Gap | language | `each { … }` needs a block syntax that the lexer rule ("a brace followed by a quoted key is a record literal") does not give. | Resolution: a brace at word start followed by a quoted key is a record literal; any other brace at word start opens a block. Plan-time and run-time authorization walk into blocks and substitutions. |
| F42 | Gap | protocol | `> @path` output has no event to deliver its download URL, and the in-memory stager's upload targets have no server. | Resolution: a `{"type":"file","name":…,"download":…}` event precedes `end`. A test-grade HTTP endpoint serves the in-memory stager's upload and download targets (T27). |
| F43 | Gap | engine | Nothing requires the command word to be literal: `c=drop-db; $c` would escape plan-time authorization (F10) and `@Confirm` detection. `cat @$f` has the same problem. | Resolution: the command word and the path after `@` must be literal; an expansion there is a parse-time error. Dynamic dispatch is not in v1. The planner's walk into blocks and substitutions covers confirm items too. |
| F44 | Gap | protocol | F17 as first written left `File` handles out of the confirm token, so a confirmed command could be resent with different staged content. | Resolution: the token covers the `File` headers (F17 amended). It expires after 60 s by default. Replaying an identical request inside that window is accepted, since it is the request the user confirmed; single-use tokens would need server state, against the stateless design. |
| F45 | Gap | security | Limits bound single values but not totals. | Resolution: `Limits` also bounds `$(…)` capture and variable size, rows buffered by sort, uniq, group and tail, staged objects per user (count and bytes, with expired objects evicted), and concurrent requests (per user and in total). The defaults are conservative because T26's quick start uses them. |
| F46 | Gap | engine | No rule says how non-string argument values (records, lists, spread elements, blocks) reach a picocli-bound command. | Resolution: arguments are JSON values. picocli binds strings: a string passes as-is, and anything else as compact JSON. `Context.rawArgs()` gives the typed values. A block arrives as an opaque `api.Block` handle, and `Context.runBlock` runs it. The AST stays internal. |
| F47 | Gap | protocol | The staging wire (method, body, authorization) is undefined. | Resolution: upload and download URLs are capability URLs whose path holds the signed handle, which binds the user, the direction and an expiry (F39). The upload is a raw `PUT` body and the download a `GET`, with no credentials. When a script references a handle, the server checks the handle's user against the request's user. |
| F48 | Gap | client-spec | A hostile server could send a `file` event naming any local path, such as `../../.bashrc`. | Resolution: a client writes a `file` event only to a `> @path` target the user typed literally, the mirror of the upload rule. C1 states it, and T24 enforces it. |
| F49 | Gap | language | Newline as a command separator is never named, and `>>` has no meaning. | Resolution: a newline separates commands like `;`, which multi-line scripts and `if`/`for` across lines need. `>>` (append) is not in v1; the spec's v1 list names only output and input redirection. |
| F50 | Gap | security | An unknown command (an error) and a denied one (a 403) answer differently, telling a caller that hidden commands exist, against the spec's "one filter everywhere". | Resolution: unknown and denied commands get the same 403 "not available: <name>". Plan-time authorization (403) is decided before any 428, so a denied script never gets upload targets. |

## Decisions

All answers were given on 2026-12-10 by Dimi Paun.

| # | Question | Recommendation | Answer |
| --- | --- | --- | --- |
| D1 | Who owns the spec? | Dimi Paun | **Dimi Paun.** The repository's author. |
| D2 | The capability map | Approve the 13 module ids | **Approved.** Amended by D19: `client` became `client-spec`. |
| D3 | How far the plan goes | v1 + release; how, MCP and second-round features as follow-ons | **v1 + release.** Ship sooner, and plan the rest against what v1 teaches. |
| D4 | Migrating the host app (F1) | Out of scope; ship `BaseCommand` and a note | **Out of scope.** That code lives in another repository. |
| D5 | Java baseline (F12) | 21 | **21.** For virtual threads, records and sealed types in the AST. |
| D6 | JSON library (F13) | Jackson | **Jackson.** |
| D7 | HTTP stack (F14) | Neutral handler + JDK server | **Neutral handler + JDK server.** No dependency; Servlet and Spring adapters come later. |
| D8 | `$var` in single-quoted expressions (F3) | The expression engine reads variables | **The expression engine reads `$vars`.** No splicing, so no injection. |
| D9 | Variable model (F4) | Any JSON value | **Any JSON value.** Matches the `Var` headers and literals. |
| D10 | Audit granularity (F8) | Per request + per command | **Per request + per command.** Resolved arguments must be recorded. |
| D11 | Local output redirect (F16) | `> @path` | **`> @./out.log`.** One rule for anything local. |
| D12 | Confirmation prompts (F17) | Reuse 428 | **Reuse 428** with a `confirm` kind and a `Confirm:` token header. |
| D13 | Thread context (F18) | Explicit Context + ContextPropagator | **Explicit Context + hook.** |
| D14 | Mid-pipe failure (F19) | Cancel all, no dry-run in v1 | **Cancel all, no dry-run in v1.** |
| D15 | Header syntax (F20) | Name as JSON when needed | **`Var: name=<json>`, with JSON-string file names when needed.** |
| D16 | Fugaro rigor for the plan | startup | **startup.** No project lists the repository; contracts decouple aggressively. |
| D17 | Command registry (F15) | Explicit + ServiceLoader | **Explicit + ServiceLoader.** |
| D18 | Maven coordinates | `io.github.dimipaun`, `besh-*` | **`io.github.dimipaun`**, with artifacts `besh-core` and `besh-http` and packages `io.github.dimipaun.besh.*`. |
| D19 | Client distribution | Runnable jar + launcher | **Not the recommendation.** No shipped client. Instead, a versioned client protocol spec, fixtures the server tests replay, and one unpublished example client. The owner proposed it; it follows the spec's own rule that clients may be in any language. |
| D20 | Who renders the table (F23) | The server, on request | **The server renders on `Render: text`.** Raw records stay the default. |
| D21 | Example client language | Node, one file | **Node, one file**, standard library only. **Amended after review:** the version moves from Node 20+ to Node 22+, because Node 20 reached end of life in April 2026 and `node --test <directory>` fails on Node 21+. The intent is kept. **Owner confirmed Node 22+ on 2026-12-10.** |
| D22 | What built-ins may reach (F35); asked after review round 1 | Staged objects only | **Staged objects only.** Server files are reached through host commands the host chooses to allow. |
| D23 | The spec's Extension Points make every moving part an interface. Must v1 expose the Pipe/Stage Connector, Script Interpreter and Transport? Raised in review round 3 as O5. | Keep them internal in v1 | **Keep them internal in v1**; O5 is closed. The transport seam stays `http`'s `ProtocolHandler`. Owner, 2026-12-10. |

### Answers to the spec's own open questions

| Spec question | Answer |
| --- | --- |
| How patchy is the existing JSON output? | Not answerable here: it is host code (F1, D4). |
| Does output redirection use the `@` form? | Yes (D11). |
| Sync push or threaded stages by default? | Settled by the spec's extension table: sync by default, with the virtual-thread executor as an option. Both ship in v1. |
| The name | Besh, as the repository is already named (F2). |
| Session state | Settled by the spec: stateless; the client carries `Var` headers (F11, F27). |
| Thread context | D13. |
| Failure mid-pipe, dry-run | D14. |
| Interactivity: completion, confirmation | Completion F24; confirmation D12. |
| Variables: string-only or records? | D9. |
| Header names and syntax | D15. |
| Proxy buffering, event stream | F22, U5. |

## Open tensions

None. D19 departs from the recommendation but conflicts with no other answer. It removed JLine and the client distribution, and with them the need for a client-side renderer, which D20 then settled.

## Open items

- O1. The confirmation key on multiple nodes (F17, U3). The host must supply it, and the embedding guide (T26) says so.
- O2. Follow-on slices with no tasks (D3): `how`, the MCP adapter, the second-round bash features (subshells, functions, here documents, stderr redirect, default-value expansion, `case`, globbing over objects), Servlet and Spring adapters, a GCS/S3 FileStager, native client binaries, and dry-run (D14).
- O3. The spec's "survey existing libraries (picocli, JLine, Spring Shell and similar) before committing" step. It is the owner's call before the first release, and not agent work.

## UNVERIFIED

- U1. Whether the Maven Central namespace `io.github.dimipaun` is registered and the `besh-*` artifact names are free, and whether other GitHub repositories named besh exist. The owner settles this on the Central portal and GitHub (T25, owner-run).
- U2. The current Central publisher-portal flow and the Vanniktech Maven Publish plugin's configuration and version. T25 checks both against their current documentation.
- U3. Whether a per-process confirmation key is acceptable for the owner's own deployments. The owner decides when embedding.
- U4. That JDK `HttpServer` flushes each chunk on `flush()` and surfaces a disconnect as an `IOException` on the next write. The I-wire test proves or disproves it.
- U5. Whether proxies in front of embedders buffer chunked NDJSON. The embedders' infrastructure decides; it is documented as a deployment note in T26.
- U6. That "Jash" is taken by a JBang library. Not checked; it is irrelevant once the name is Besh.
