# JavaScript client: reconciliation of the spec against the code

Checked against `origin/main` at `5a6c5ae` on 2026-12-27, by reading the code and by probes on Node 20.9.0, 22.12.0, 22.13.0 and 24.19.0 and TypeScript 5.9.3, 6.0.3 and 7.1.2. Owner: Dimi Paun.

This document amends [`spec.md`](spec.md). **Where the two disagree, this document wins.** It continues the numbering of [`../host-control/reconciliation.md`](../host-control/reconciliation.md): decisions `D33`–`D40`, findings `F87`–`F120`, unverified `U10`–`U14`, open items `O10`–`O14`, assumptions `A11`–`A14`. Lower numbers refer to the earlier documents.

The spec is one capability (one package, one consumer interface), so there is no capability map.

## What the repository already has

| Spec concept | What the repository has |
| --- | --- |
| The client | `Client` in `examples/node/besh.mjs`: the 428 loop, the stream reader, `clean`. It mixes in files and a terminal, as the spec says. |
| Fixture replay | `parseFixture` and `fake` in `examples/node/besh.test.mjs`; `Fixture` and `FixtureReplayTest` in Java. |
| The demo host | `Demo` in `http/src/test`: a class that tests start. It has no `main` and allows no origin. |
| Rules for a client | Section 9 of `docs/agents.md`, checked by `DocSnippetsTest`. |
| Release | `release.yml` on `v*`, a manual last step on the Central portal, workflow files through `docs/pending-workflows/`. |

## Assumptions

- A11. "Current browsers" means Chrome 114, Firefox 135, Safari 18.4 or later (F97).
- A12. The rigor stays startup (D16).
- A13. The rules apply to a completion too, where they make sense: the single 401 retry, redirects, limits, cancelling.
- A14. The caller's own code is trusted; the server, and anything between it and the client, is not.

## Findings

| # | Class | Finding | Consequence |
| --- | --- | --- | --- |
| F87 | Rule | D19 ruled "no shipped client". | This spec, by the same owner, replaces D19. The example stays (D38). |
| F88 | Rule | D21 moved the example to Node 22+ because Node 20 reached end of life on 2026-04-30. The spec asks for Node 20. | D39: Node 22.12 or later, ES module only. |
| F89 | Wrong | "`started` is false [when] the last answer was a 428." If the confirmed POST is sent and its answer is lost, the last answer is still the 428, but the script may have run. | `started` is false only when every POST that was sent got a 4xx answer (or none was sent). It becomes true when a POST is handed to `fetch`, and false again when a 4xx arrives. |
| F90 | Wrong | "A 4xx or 5xx: the script did not run." A proxy's 502 or 504 can arrive while the script runs, and `protocol.md` (Background runs) promises "nothing was queued" only after a 4xx. | `refused` gains `started`: false for a 4xx, true ("may have run") for a 5xx. |
| F91 | Rule | `protocol.md` (Echoed variables) tells a client to drop a `Var` the server rejects and post again. Rule 1 forbids that. | D34. |
| F92 | Wrong | "The server asked for a file. Nothing ran" is false for `> @path`: the server runs the script and sends a `file` event (fixture 09). | D36. `unsupported` is only for a 428. |
| F93 | Gap | The spec limits an error body to 64 KiB but does not say what a longer one becomes. | A body over `limits.errorBody` is cut there; `body` holds the cut text and the besh fields are absent. A body that breaks off while it is read counts as empty: the status decides, and a 401 still gets its one retry. |
| F94 | Gap | A 428 body can pass 64 KiB: prompts are bounded in total only by `maxOutputBytes` (10 MiB by default). | A 428 is read up to `limits.line` (1 MiB), not `limits.errorBody`. |
| F95 | Gap | A 428 the client cannot use: no `missing` array, an empty one, wrong field types, a bad variable name, a token with a control character, more than the size limit. | `refused` with `httpStatus` 428 and `started: false`. Nobody is asked anything. `body` is empty for every 428, here and in F105: the raw text can hold a token or an upload URL. |
| F96 | Gap | A 428 with several kinds or an unknown kind. | Any `file` or unknown kind: `unsupported` at once, listing those items, without asking the user. Otherwise variables first; a `confirm` item beside a `variable` is ignored, as `agents.md` says, because the server asks again. |
| F97 | Gap | JavaScript rounds integers above 2^53, and the server keeps them exact (`RecordJson`). A variable sent back would change silently. | D35. `JSON.parse` with the reviver's `context.source` and `JSON.rawJSON` keep the exact text (probed on 22.12.0), so no scanner is needed. Numbers stay exact; record keys that look like integers move to the front, as in any JavaScript object. They exist from Chrome 114, Firefox 135, Safari 18.4 and Node 21. The constructor throws a clear error where they are missing. |
| F98 | Gap | With D35, `client.vars = { ...client.vars, x: 1 }` would write rounded numbers back. | The setter keeps the stored text of every variable whose new value serialises the same as the value the getter showed. The getter returns a fresh copy; changing that copy changes nothing. `result.vars` is such a copy too. A host that saves variables itself and gives them to a new client loses the exact text. And setting a variable to exactly the rounded number the getter showed is not seen as a change: remove the variable first, then set it. Both are documented. A value from the `variable` callback always replaces. |
| F99 | Gap | `JSON.stringify` turns `NaN` and `Infinity` into `null` and drops `undefined`. | A variable value that is not JSON throws a `TypeError`: `undefined`, a function, a `BigInt`, a number that is not finite, at any depth. A number in `end.vars` that JavaScript reads as infinite (`1e400`) makes the event invalid, so `get()` never shows one; the besh server refuses such numbers too (`HeaderParser`). |
| F100 | Gap | `__proto__` matches the name pattern, so the pattern alone does not refuse it. | Given by the caller: `TypeError`. In a 428: F95. In `end.vars`: dropped, like any name that does not match. |
| F101 | Gap | A static `headers` object cannot refresh a token. | The 401 retry happens only when `headers` is a function. Otherwise the first 401 is `refused`; fixture 10 has one exchange. The retry is once per run, not once per POST. |
| F102 | Gap | `Content-Type` must be exactly `application/x-besh`. | The client sets it last; a caller's own is overridden. |
| F103 | Gap | `render` or completion together with `Detach` is a 400 in the protocol. | `run` throws a `TypeError` for `detach` with `render`. |
| F104 | Gap | A detached job whose `detached` event arrived but whose `end` was lost **was** accepted. An `end` without `detached` says nothing about the job. | The run resolves with `detached` as soon as that event arrives. A detached run that ends without it is `cutOff` with `started: true`. A `detached` event in a normal run is ignored like an unknown type. `client.vars` stays as it was. |
| F105 | Gap | The result of `complete` has no `kind`, so callers cannot tell it from the other results in the same way. | `{ kind: 'candidates', candidates, localFile }`. A completion never runs anything, so its `started` is always false. A 428 on it is `refused`; a `file` event is ignored; it never calls a callback of a run. A bad offset throws. |
| F106 | Gap | "After five 428 answers the client gives up." | The fifth 428 is not asked about: `declined` with its items. Rounds for variables count. `repeated` is true for every item once `confirm` has been called before in the same run. |
| F107 | Gap | `command` in a confirm item is server text too. | It goes through `oneLine`, like `prompt`. |
| F108 | Gap | A content type may carry parameters or capitals. A status that is neither 200, 4xx nor 5xx is not covered. | The media type is compared without parameters and case. Any other status is `cutOff` with `started: true`. |
| F109 | Gap | A login redirect, a refused origin and a failed CORS preflight all reach the client as a plain `TypeError`, so they show as `cutOff` with `started: true` though nothing ran. | Accepted: the client cannot tell them apart. The README lists them under `cutOff`. |
| F110 | Gap | The per-user slot is released after the stream closes (`DefaultProtocolHandler.handle`), and a completion during a run takes a second slot. A host that allows one request per user (the default is 4) can answer 429 to either. | Nothing to build: it is a `refused` with `retryAfter`, never resent (rule 1). The README says so. |
| F111 | Gap | A slow `onOut` holds the server's stream, and the script's `maxExecutionTime` (30 s by default) keeps counting. | README: do slow work after the run, or collect. |
| F112 | Gap | Nothing ends a connection that died silently (a laptop that slept). The server pings every 5 s, but the spec has no idle limit. | Considered and declined: `signal` covers it, and nobody asked. O11. |
| F113 | Gap | "Replay every fixture" is impossible for some requests: a duplicate or invalid `Var` (12), a wrong content type (the second exchange of 13), a `File` header (the second of 02, the second and third of 04, the second of 09, the first of 14). | The test table lists what is sent and what is skipped, with a reason. For 12 and 13 the fake answers a normal request with the fixture's response, and the test checks the result. Against the demo host 15 and 16 are skipped, as in `NodeClientE2ETest`. |
| F114 | Gap | The JavaScript tests need the demo host as a process, with a second allowed origin. | A Gradle task `:http:demo` runs a small `main` in the test sources. `Demo` gains an overload that takes origins. |
| F115 | Wrong | "Type-check with `moduleResolution` set to `node`" cannot work with the current compiler: TypeScript 6 deprecates it and 7 removed it (probed). | That one check pins TypeScript 5.9.3, which is also the build compiler. |
| F116 | Gap | Effects of D39 (probed): on Node 22.12.0 `require` works but Node prints an `ExperimentalWarning`; 22.13.0 is silent. A CommonJS TypeScript project with `module: node16` fails with TS1479; `node20`, `nodenext`, and `commonjs` with `moduleResolution: node` pass. | All five are test cases, the failing one with its workaround in the README. The client itself still prints nothing. |
| F117 | Gap | `.gitignore` covers neither `node_modules/` nor `dist/` nor `*.tgz`; `npm pack` takes a `LICENSE` only from the package's own folder. | The scaffold adds the ignores and a copy of `LICENSE`; a test compares the two. |
| F118 | Rule | `DocSnippetsTest` fails on a backticked name in section 9 of `agents.md` that `protocol.md` lacks. `examples/node/README.md` and the root `README.md` name the example as the client. | The documents task adds the package name to the test's list of platform names. |
| F119 | Wrong | Rule 1, "never run a script twice by itself", cannot be promised in a browser. Chrome resends a POST by itself when a reused connection closes before any response header arrives (probed: two `fetch` calls, three POSTs at the server, and the page saw only success). Node does not: only after a 421 does it post again, with an empty body, so the script is not sent twice (probed after the build on Node 22.12, 22.13 and 24.19; the result is `cutOff` with `started: true`). A confirmed request can repeat, because the server accepts an identical replay for 60 s (F44), and with `Detach` it can start two jobs. No `fetch` option is known to prevent it over HTTP/1.1. | The rule covers the client's own POSTs. The README warns browser hosts to make destructive commands safe to repeat. A real fix is a request id the server checks, which is a protocol change: O13. |
| F120 | Gap | Follows F119, after the build (O13). The server cannot tell a repeat from a new request. An id in the body would be read only after the count of concurrent requests, so a repeat of a running request would get a 429, which says that nothing ran. | D40. The HTTP header `Besh-Request-Id`, checked after the 401 and before the 429. The server forgets the id when nothing ran. The client sends a new one with every POST, except that the retry after a 401 keeps it, and reports a 409 with `started: true`. The ids are in the memory of one process: O14. |

## Decisions

All answers were given on 2026-12-27 by Dimi Paun.

| # | Question | Recommendation | Answer |
| --- | --- | --- | --- |
| D33 | Package name (spec question 1) | `besh-client` | **`besh-client`.** Free on 2026-12-27 (404). |
| D34 | A variable the server rejects (F91) | Stop and name it | **Stop and name it.** `refused` gains `variable`: the name of the variable on the line the server reported, when `where` is `header` and that line is a `Var`. It is not always the culprit: past the header limit the server reports the first line too many. No second POST. `protocol.md` changes to "may drop, or report". Reason: without `nounset` a dropped variable is an empty string. |
| D35 | Integers above 2^53 (F97) | Send back the exact text | **Send back the exact text** unless the host replaces the variable. What the host sees is still rounded. |
| D36 | `> @path` (F92) | `end`, listing the files | **`end` with `skippedFiles`**, the names the server sent, always present and usually empty, each name once and at most 200 (the cap of rule 10). The download URL is never exposed. |
| D37 | How a release reaches npm | Staged, the owner approves | **Staged.** `npm stage publish` from the workflow; the owner approves with 2FA. |
| D38 | Rebuild the example on the package later? (spec question 2) | Later, with file transfer | **Later.** Not in this version. |
| D39 | Oldest Node (F88) | Node 20, two builds | **Node 22.12, ES module only.** Not the recommendation. Raised to 22.13 the same day, after the build (O10). The CommonJS build, the Node 20 tests and the "Node 20" in the spec's "done" line go. `main` and `types` stay. |
| D40 | A request id (O13), asked after the build | Add it | **Add it**, so that the server refuses a repeated request (F120). It needs besh 0.3.0. |

### Results, as amended

| `kind` | Fields |
| --- | --- |
| `end` | `status`, `vars`, `skippedFiles` |
| `detached` | `id` |
| `refused` | `httpStatus`, `started`, `body`, and when known `error`, `where`, `line`, `column`, `denied`, `retryAfter` (whole seconds), `variable` |
| `declined`, `unsupported` | `items`: `{ kind, name }` each; never a token or an upload URL |
| `cancelled` | `started` |
| `cutOff` | `started`, `reason`: one of a few fixed texts, never an error's own message, which can hold a header value (probed: an invalid `Authorization` value is in the message Node throws) |
| `candidates` (completion only) | `candidates`, `localFile` |

A caller mistake (`TypeError`) is found before anything is sent; that includes a header name or value `Headers` refuses, reported without the value. A callback that throws, `headers` included, closes the connection and `run` rejects with that error.

## Publishing, checked in npm's documentation on 2026-12-27

- Trusted publishing needs npm 11.5.1 and Node 22.14; staged publishing needs npm 11.15.0. It needs a GitHub-hosted runner, `id-token: write`, the workflow's exact file name, and `repository.url` equal to the repository. Provenance is automatic from a public repository.
- A new trusted publisher allows only staged publishing unless told otherwise, and **expires if its first publish does not succeed within 2 days**. The page does not say whether a stage alone counts, so the owner stages and approves within that time.
- `npm stage publish` may be used for a package that does not exist yet; npm then makes a public `0.0.0-stage` placeholder.

So the owner stages and approves 0.1.0 by hand (without provenance), and adds the trusted publisher just before the next release. The tag `client-v0.1.0` is not pushed: it would start the workflow for a version that exists.

## Open tensions

None. D39 and the spec's "works with both `import` and `require`" agree from Node 22.12 on (F116).

## Open items

- O10. Closed on 2026-12-27: the owner raised the minimum to Node 22.13, which avoids the warning of F116.
- O11. An idle limit (F112), if a host needs one.
- O12. Closed on 2026-12-27: `besh-client/files` came with 0.2.0, and the example was rebuilt on it (D38; [the plan](../client-files/implementation-plan.md)). What this document names in the example's `besh.mjs` is now in `client/src`; the file as it was is in commit 5d0e6aa.
- O13. Closed on 2026-12-27 by D40.
- O14. Sharing the request ids between several nodes, through an interface the host implements, if a host needs it. Until then: sticky sessions.

## UNVERIFIED

- U10. That staged publishing through a trusted publisher attaches provenance. The documentation does not say. Confirmed with 0.2.0, on 2026-12-27: it does.
- U11. "Done" for a React page: fewer than 60 lines. The repository has no React; the README's browser example is tested, the React page is the host's to confirm.
- U12. That `ubuntu-latest` has Chrome for the browser test. The first CI run shows it.
- U13. That a Safari from 18.4 on streams and cancels like Chrome. Only Chrome is tested.
- U14. That the name `besh-client` passes npm's similarity check. The first stage shows it.
