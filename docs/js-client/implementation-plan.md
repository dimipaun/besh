# JavaScript client: implementation plan

This plan builds [`spec.md`](spec.md) as amended by [`reconciliation.md`](reconciliation.md): the npm package `besh-client` 0.1.0 in `client/`.

## Status

**The owner approved every task on 2026-12-27**, on the condition that the reviews of these documents are finished, to be built by local agents. Nothing was implemented at that point. After the build the owner raised the minimum to Node 22.13 (O10); the tasks below still say 22.12. Publishing stays with the owner. The answers that shaped it: D33 (name), D34 (a rejected variable stops the run), D35 (exact numbers), D36 (`skippedFiles`), D37 (staged publishing), D38 (the example later), D39 (Node 22.12, ES module only). The functions these tasks reuse from `examples/node/besh.mjs` and its test are now in `client/src` and `client/test`, because the example was rebuilt on the package (O12); the files as they were are in commit 5d0e6aa.

## Conventions every part follows

- **Layout.** `client/src/*.ts`, compiled by plain `tsc` to `client/dist/`; tests are `client/test/*.test.mjs` with `node:test` and import from `../dist/`. Slow end-to-end tests are in `client/test/e2e/`. The style to follow is `examples/node/besh.mjs` and its test.
- **Commands**, all in `client/`: `npm ci`, `npm run build`, `npm test` (builds, then `test/*.test.mjs`), `npm run test:pack`, `npm run test:demo`, `npm run test:browser`. The Java side stays `./gradlew build`.
- **Always:** write the test first and see it fail; run `npm test` before the commit, and `./gradlew build` when a Java file, `docs/protocol.md`, `docs/agents.md` or the root `README.md` changed; keep a file under about 400 lines.
- **Ask first:** a runtime dependency (there are none); a development dependency other than `typescript`, `@types/node` and `playwright-core`; a public name the reconciliation does not have.
- **Never:** import a `node:` module in `client/src`; write to the console there; edit `.github/workflows/`; run `npm publish`, `npm stage` or `npm login`; push a tag; put a secret-shaped literal in a test (use `Bearer test-token-not-secret`); weaken a test to make it pass.

## Global constraints

- No runtime dependency. ES module only, `engines.node` `>=22.12`, browsers as in A11.
- Limits: NDJSON line 1 MiB, depth 64, error body 64 KiB, 200 candidates, 200 skipped files, 5 answers of 428, one 401 retry.
- `redirect: 'error'` and `Content-Type: application/x-besh` on every POST.
- Server text reaches the caller unchanged, except `prompt` and `command` of a confirm item (`oneLine`). An upload URL, a download URL and a token never reach the caller.
- `started` follows F89 and F90, everywhere.

**Review focus**, with the task that pins each: a lost answer to a confirmed POST reported as "nothing ran" (T46); a second POST of any script that may have run (T46); a header line injected through a flag, a name or a token (T44, T46); a multi-byte character or an event split over chunks (T43); a rounded id sent back (T44, T46); a callback called after a cancel (T46); a completion sent without `Complete`, which would run a half-typed script (T47).

## Slices

1. **The client**: T42, T43, T44, T45, T46. A host can start from a packed tarball.
2. **The rest of the interface**: T47.
3. **Proof and release**: T49, T48, T50, T51, T52, T53.

## Slice 1

### T42: the package and its types
- Acceptance: `npm ci && npm run build` works in `client/`, and `src/types.ts` declares every type below. A test checks `package.json`: name `besh-client`, a semver version that the lock file repeats (now `0.1.0`; the test does not pin it), `type: module`, `main`, `types` and `exports` naming `dist/index.js` and `dist/index.d.ts` (`exports` is exactly `{ ".": { "types": "./dist/index.d.ts", "default": "./dist/index.js" } }`: with `import` in place of `default`, `require` fails), `sideEffects: false`, `engines`, `files: ["dist", "CHANGELOG.md"]` (npm adds the README and licence itself), `license: Apache-2.0`, author Dimi Paun, `repository` with `url` `git+https://github.com/dimipaun/besh.git` and `directory` `client`, and no `dependencies`. The same test checks that `client/LICENSE` equals the root's, and that no file in `src` imports `node:` or names `console` (F117).
- Files: `client/package.json` (new), `client/package-lock.json` (new), `client/tsconfig.json` (new), `client/src/types.ts` (new), `client/test/package.test.mjs` (new), `client/LICENSE` (new), `.gitignore`. More than five, all scaffolding.
- Reuses: none; the repository has no npm package.
- Interfaces, produced. The six scripts are named as under Conventions; `test:pack`, `test:demo` and `test:browser` run `node --test` on `test/e2e/pack.test.mjs`, `demo.test.mjs` and `browser.test.mjs` after a build. `prepack` cleans `dist` and builds. Development dependencies, pinned exactly: `typescript` 5.9.3, `playwright-core` 1.66.1, `@types/node` 22.x (tests only: `tsconfig.json` sets `types: []`, `lib` ES2022 and DOM, `module` and `moduleResolution` nodenext, `strict`, `declaration`). Types:

```ts
export type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
export type Vars = Record<string, Json>;
export type Flag = 'errexit' | 'nounset' | 'pipefail';
type Awaitable<T> = T | Promise<T>;
export type HeaderSource = Record<string, string>
  | ((context: { unauthorized: boolean }) => Awaitable<Record<string, string>>);
export interface Limits { line: number; depth: number; errorBody: number } // characters, levels, bytes
export interface ClientOptions { endpoint: string; headers?: HeaderSource; credentials?: 'omit' | 'same-origin' | 'include';
  fetch?: typeof fetch; vars?: Vars; limits?: Partial<Limits> }
export interface ConfirmItem { command: string; prompt: string; repeated: boolean }
export interface MissingItem { kind: string; name: string }
export interface RunOptions { set?: Flag[]; render?: 'text'; detach?: boolean; signal?: AbortSignal;
  onOut?(record: Record<string, Json>): unknown; onErr?(message: string): unknown; // a returned promise is awaited
  confirm?(items: ConfirmItem[]): Awaitable<boolean>; variable?(name: string): Awaitable<Json | undefined> }
export interface End { kind: 'end'; status: number; vars: Vars; skippedFiles: string[] }
export interface Detached { kind: 'detached'; id: string }
export interface Refused { kind: 'refused'; httpStatus: number; started: boolean; body: string; error?: string;
  where?: 'header' | 'script'; line?: number; column?: number; denied?: string[]; retryAfter?: number; variable?: string }
export interface Declined { kind: 'declined'; items: MissingItem[] }
export interface Unsupported { kind: 'unsupported'; items: MissingItem[] }
export interface Cancelled { kind: 'cancelled'; started: boolean }
export interface CutOff { kind: 'cutOff'; started: boolean; reason: string }
export interface Candidate { text: string; description: string }
export interface Candidates { kind: 'candidates'; candidates: Candidate[]; localFile: boolean }
export type RunResult = End | Detached | Refused | Declined | Unsupported | Cancelled | CutOff;
export type CompleteResult = Candidates | Refused | Cancelled | CutOff;

/** Internal (not exported by index.ts): one checked event. `end.vars` maps a name to its exact JSON text (D35). */
export type WireEvent = { type: 'out'; record: Record<string, Json> } | { type: 'err'; message: string }
  | { type: 'file'; name: string } | { type: 'candidate'; text: string; description: string }
  | { type: 'detached'; id: string } | { type: 'localFile' } | { type: 'end'; status: number; vars: Map<string, string> };
```

- Tests: `client/test/package.test.mjs`. Command: `cd client && npm ci && npm test`
- Red step: the test fails without `package.json`.
- Depends on: none.
- Commit: `feat(client): the package scaffold and its types (T42)`
- Reviewer tier: standard.

### T43: text and events
- Acceptance: `clean` replaces C0 except TAB and LF, DEL, C1, U+202A–U+202E and U+2066–U+2069 with `?`; `oneLine` is `clean` with every run of white space as one space. `readEvents` yields checked events: a stream cut at every byte gives the same events; blank lines, `ping` and unknown types are skipped; a last line without a newline counts when it is complete; nothing after `end` is read. It throws an `Error` with a fixed text (no server text) for a line over the limit (also one that never ends), JSON deeper than the limit, a line that is not a JSON object with a string `type`, a known type with a wrong field, and a number in `end.vars` that is not finite. An error of the body itself (the network) passes through unchanged. An `end.vars` name that does not match the pattern, and `__proto__`, is dropped (F100); numbers in the others keep their exact text, `9007199254740993` and `1.0` included, at any depth; record keys that look like integers may move (F97).
- Files: `client/src/text.ts` (new), `client/src/events.ts` (new), `client/test/text.test.mjs` (new), `client/test/events.test.mjs` (new).
- Reuses: `clean`, `depthOf` and the loop of `#stream` in `examples/node/besh.mjs`.
- Interfaces: consumes `WireEvent`, `Limits` (T42). Produces `clean(text: string): string`, `oneLine(text: string): string`; `readEvents(body: ReadableStream<Uint8Array>, limits: Limits): AsyncGenerator<WireEvent>`, which cancels the body when it ends, throws or is returned from; `readText(body: ReadableStream<Uint8Array> | null, maxBytes: number): Promise<{ text: string; whole: boolean }>`; `parseJson(text: string, depth: number): unknown`, which throws when too deep; and `NAME: RegExp`. It uses `getReader()`, not `for await`, which older Safari lacks on a stream. TypeScript 5.9.3 has no types for `JSON.rawJSON` and the reviver's third argument: use a local cast.
- Command: `cd client && npm test`
- Red step: the imports from `../dist/` fail.
- Depends on: T42 (the types and the build).
- Commit: `feat(client): text cleaning and the event reader (T43)`
- Reviewer tier: standard.

### T44: variables and the request body
- Acceptance: a body is header lines, one blank line and the script, byte for byte as given. `Vars` keeps the exact JSON text of each value: what came in through `replace` goes out unchanged, and `set({ ...get(), x: 1 })` leaves the other texts untouched (F98); `put` always replaces. `get()` is a fresh copy. These throw a `TypeError` that never contains the value: a name that does not match or is `__proto__`, a value that is not JSON (F99), an unknown flag, `detach` with `render` or with `complete`, an offset that is not an integer from 0 to the script's length, a token with a control character. `complete: 0` writes `Complete: 0`.
- Files: `client/src/request.ts` (new), `client/test/request.test.mjs` (new).
- Reuses: `#headerLines` in `examples/node/besh.mjs`.
- Interfaces: consumes `Vars` and `Flag` as types (T42). Produces `class VarStore { get(): Vars; set(vars: Vars): void; replace(texts: Map<string, string>): void; put(name: string, value: Json): void; copy(): VarStore; texts(): ReadonlyMap<string, string> }` and `buildBody(script: string, vars: VarStore, options: { set?: Flag[]; render?: 'text'; detach?: boolean; complete?: number; confirm?: string }): { body: string; varAt(line: number): string | undefined }`. `varAt` maps a 1-based body line to the variable on it (D34). `NAME` is a private constant here; T46 does not merge it with T43's.
- Command: `cd client && npm test`
- Red step: the imports fail.
- Depends on: T42.
- Commit: `feat(client): the variable store and the request body (T44)`
- Reviewer tier: standard.

### T45: the fixture reader and the fake server
- Acceptance: the parser reads all nineteen fixtures. The fake server replays the exchanges it is given: it records each POST (HTTP headers and body), compares it with the fixture's request (Besh header lines in any order), binds the placeholders, can write a response in chunks the test controls and hold it open, and reports when the client disconnected.
- Files: `client/test/support.mjs` (new), `client/test/support.test.mjs` (new).
- Reuses: a copy of `parseFixture`, `matches` and `fake` from `examples/node/besh.test.mjs`, without the staging part. They cannot be imported: that file runs its tests on import. D38 removes the copy later.
- Interfaces, produced: `loadFixtures(): Map<string, Exchange[]>`; `fake(exchanges): Promise<{ url, posts, failures, closed, close() }>`; `answer(status, lines, headers)` for a response without a fixture, whose `lines` may be an async iterable of chunks; `matches(expected, actual, binds)`.
- Command: `node --test client/test/support.test.mjs`
- Red step: the import fails.
- Depends on: none (plain JavaScript over `docs/protocol/fixtures`).
- Commit: `test(client): the fixture reader and a fake server (T45)`
- Reviewer tier: standard.

### T46: `BeshClient.run`
- Acceptance: the results and rules 1 to 12 of the spec as amended. In particular:
  - *Posts.* One POST per answered 428, one more after the first 401 when `headers` is a function (called with `unauthorized: true`), and never one after a 5xx, whatever became of its body (F93), a 429, a 400 or a lost answer (rule 1, F101). `headers` is called before every POST with `unauthorized: false` otherwise.
  - *`started`* as in F89 and F90: a confirmed POST whose answer is lost gives `cutOff` with `started: true`.
  - *`detach: true`* throws a `TypeError` until T47, so that a job never runs in the foreground by mistake.
  - *428* as in F95, F96, F106 and F107; a test puts a token and an upload URL in an unusable 428 and finds neither in the result. `confirm` must return exactly `true`. The confirmed request has the same script, variables and flags although the caller changed `client.vars` or the options object meanwhile (rule 3).
  - *400* for a variable gives `variable` and no second POST (D34).
  - *Stream.* `onOut` and `onErr` are awaited in order; `file` events fill `skippedFiles` (D36), each name once and at most 200; `client.vars` changes only on `end`, after the callbacks. A second `run` while one is going throws.
  - *Cancel* resolves at once in every phase (before the start, `headers`, the POST, a question, the stream, a pending `onOut`), closes the connection and calls no further callback. Every POST gets the signal of an internal `AbortController`, and cancelling aborts it: calling `return()` on the event generator while a read is pending does not settle (probed). One test cancels while the server is silent and waits for the fake server's `closed`. The abandoned loop sends nothing more and changes no state: tested with `out` and `end` in one chunk and a cancel during `onOut`, and with a `confirm` that answers `true` after the cancel and a `fetch` that ignores its signal. A late rejection of an abandoned callback is swallowed.
  - *Errors.* The `Headers` object is built before a POST counts as sent; an invalid header rejects `run` with a `TypeError` that does not contain the value. `reason` is one of a few fixed texts, never `error.message`. One test uses a token with a line break.
  - *A throwing callback* closes the connection, then `run` rejects with that error. The client can run again after any outcome.
  - *Constructor:* an endpoint that is not http(s), or that carries a user name or password, throws; a path is accepted where `location` exists. The global `fetch` is looked up at each call and called without a receiver, because a browser throws "Illegal invocation" otherwise.
- Files: `client/src/client.ts` (new), `client/src/index.ts` (new), `client/test/run.test.mjs` (new), `client/test/rules.test.mjs` (new), `client/test/fixtures.test.mjs` (new), `client/test/cases.mjs` (new). Six, because the last two are one test split for reuse.
- Reuses: `run` and `#resolve` in `examples/node/besh.mjs` for the order of the steps.
- Interfaces: consumes everything T43, T44 and T45 produce. Produces `class BeshClient { constructor(options: ClientOptions); get vars(): Vars; set vars(vars: Vars); run(script: string, options?: RunOptions): Promise<RunResult> }`. `index.ts` exports it, `clean`, `oneLine` and the public types.
- Tests: `rules.test.mjs` has one test per numbered rule (1 to 12), named `rule N`, and counts the POSTs in those of rules 1 and 2. `fixtures.test.mjs` holds the table of F113: every file of `docs/protocol/fixtures` must be in it, so a new fixture fails the test. 07 and 19 are listed as "T47". The table and its runner are exported from `client/test/cases.mjs`, so that T51 can replay them against the demo host.
- Command: `cd client && npm test`
- Red step: `rule 1` fails because `BeshClient` does not exist.
- Depends on: T43, T44 (it calls both), T45 (its tests use the fake server).
- Commit: `feat(client): run a script (T46)`
- Reviewer tier: opus with a mandatory independent review: the confirmation and the no-resend rule are the safety of the package.

## Slice 2

### T47: `Detach` and completion
- Acceptance: `detach: true` sends `Detach: true`, also on the confirmed POST, and follows F103 and F104; a lost answer is `cutOff` with `started: true` (rule 13); T46's guard goes. `complete` follows F105, always sends `Complete`, keeps at most 200 candidates, may overlap a run, uses `client.vars` as they are, and never changes them; `complete('users', 0)` sends `Complete: 0`. Fixtures 07 and 19 are replayed.
- Files: `client/src/client.ts`, `client/test/detach.test.mjs` (new), `client/test/complete.test.mjs` (new), `client/test/cases.mjs`.
- Reuses: the POST, 401 and cancel steps of T46.
- Interfaces: produces `complete(script: string, offset: number, options?: { signal?: AbortSignal }): Promise<CompleteResult>`.
- Command: `cd client && npm test`
- Red step: fixture 19 fails: no `detached` result.
- Depends on: T46 (one file, and its loop).
- Commit: `feat(client): background runs and completion (T47)`
- Reviewer tier: standard.

## Slice 3

### T49: the demo host as a process
- Acceptance: `./gradlew -q :http:demo --args='--origin http://localhost:1234'` prints one line, `BESH_URL=http://127.0.0.1:<port>/besh`, and serves until its standard input closes. A preflight from that origin gets a 204, from another a 403. It uses `DefaultLimits.defaults()` and a 1500 ms gap, as `NodeClientE2ETest` does, not the 64-byte body and single request that `protocol.md` names for fixtures 15 and 16. Without `--origin` no origin is allowed. Existing tests are unchanged.
- Files: `http/src/test/java/io/github/dimipaun/besh/http/demo/Demo.java`, `http/src/test/java/io/github/dimipaun/besh/http/demo/DemoMain.java` (new), `http/src/test/java/io/github/dimipaun/besh/http/demo/DemoMainTest.java` (new), `http/build.gradle.kts`.
- Reuses: `Demo.start`, `RequestOptions.withOrigins`. The task is a `JavaExec` over the test runtime class path with `standardInput = System.in`.
- Interfaces: produces the command, the option `--origin` and the printed line.
- Command: `./gradlew :http:test --tests '*DemoMainTest'`
- Red step: the test does not compile.
- Depends on: none.
- Commit: `test(http): run the demo host as a process (T49)`
- Reviewer tier: standard.

### T48: the packed package
- Acceptance: the test packs `client/` and installs the tarball into an empty folder. `import` and `require` of `BeshClient`, `clean` and `oneLine` work on Node 22.12.0, on 24 and on 26 (the newest LTS), and importing prints nothing with `import`. A small TypeScript consumer, with `onOut: (r) => seen.push(r)`, passes in these settings: `commonjs` with `node`, `node16` as an ES module, `node20` as CommonJS, `nodenext`, `bundler`, and once with `lib` ES2022 only, `types: ["node"]` and `skipLibCheck: false` (a project without the DOM library); `node16` as CommonJS fails with TS1479, which the README explains (F115, F116). The tarball holds only `dist`, `package.json`, `LICENSE`, and the README and changelog when they exist.
- Files: `client/test/e2e/pack.test.mjs` (new).
- Reuses: the npm package `node` at a fixed version, installed in the temporary folder, gives the other Node versions; the TypeScript 5.9.3 of `client/` compiles.
- Command: `cd client && npm run test:pack`
- Red step: break `exports` and see it fail; the package is already there, so there is no natural red.
- Depends on: T46 (the exports).
- Commit: `test(client): install and compile against the packed package (T48)`
- Reviewer tier: standard.

### T50: the workflows and the release steps
- Acceptance: `client.yml` runs on a push to `main` and on pull requests: `npm ci`, `npm test`, `test:pack`, `test:demo`, `test:browser`, with Java 21 and Node 24. `client-release.yml` runs on tags `client-v*` only, in the GitHub environment `npm`: it checks that the tag is `client-v` plus the version in `client/package.json` and that the commit is on `main`, builds and tests, checks that npm is 11.15.0 or later, and runs `npm stage publish` with `id-token: write` and `contents: read`; no npm token. Actions are pinned by commit, as in `release.yml`. `RELEASING.md` gains a section for the client with the owner's steps: copy the workflows; create the environment with the tag rule `client-v*` and a required reviewer; stage and approve 0.1.0 by hand, and do not push the tag `client-v0.1.0`; add the trusted publisher (workflow `client-release.yml`, environment `npm`, staged only) just before the next release because it expires after 2 days, and stage and approve within them; approve each staged version with 2FA after looking at it. For each release: `npm version X.Y.Z --no-git-tag-version` in `client/`, the section in `client/CHANGELOG.md`, merge, then the tag on that commit.
- Files: `docs/pending-workflows/client.yml` (new), `docs/pending-workflows/client-release.yml` (new), `RELEASING.md`.
- Reuses: `release.yml`: the tag guard, the pinned actions, `persist-credentials: false`.
- Interfaces: consumes the script names of T42.
- Tests: no test can run a workflow here. Command: `python3 -c "import yaml,sys; [yaml.safe_load(open(f)) for f in sys.argv[1:]]" docs/pending-workflows/client.yml docs/pending-workflows/client-release.yml`; the guard's shell lines are run by hand with a good and a bad tag.
- Red step: the bad tag must fail.
- Depends on: T42.
- Commit: `ci(client): the test and release workflows, for the owner to copy (T50)`
- Reviewer tier: opus with a mandatory independent review (CI and publishing).
- Owner-run: `cp docs/pending-workflows/client*.yml .github/workflows/`, and everything on npmjs.com.

### T51: the real server and a real browser
- Acceptance: every script that `client.yml` names runs and passes, in the order it names them. `test:demo` starts T49's process and replays the table of `client/test/cases.mjs` against it, with 15 and 16 and the exchanges F113 names skipped with a reason. `test:browser` serves `dist/` and a blank page from `http://localhost:<port>`, starts the demo host with that origin, and in headless Chrome runs a script whose first record arrives before the server ends (`slow-count`), confirms `company --remove 101`, and cancels `slow-count`. It also runs the browser example of `client/README.md`, changing only the import map's target (to the served `dist/index.js`) and `data-endpoint`, typing `test-token-not-secret` into `#token`, pressing `#run` and accepting the dialog. `./gradlew build` needs no npm.
- Files: `client/test/e2e/demo.mjs` (new, starts and stops the process), `client/test/e2e/demo.test.mjs` (new), `client/test/e2e/browser.test.mjs` (new).
- Reuses: `playwright-core` with `channel: 'chrome'`, so nothing is downloaded.
- Command: `cd client && npm run test:demo && npm run test:browser`
- Red step: without `--origin` the browser test gets `cutOff`.
- Depends on: T42, T49 (the process), T47 (the whole interface), T48 and T50 (it runs what the workflow names), T52 (it runs the README's browser example).
- Commit: `test(client): the real server and a real browser (T51)`
- Reviewer tier: standard.

### T52: the package's own documents
- Acceptance: `client/README.md` has: install; the supported versions (Node 22.12, the browsers of A11) and that only Chrome is tested (U13); which besh version it was tested with (0.2.0); a complete Node example with a confirmation, streaming and a background job, under 60 lines and without protocol parsing, which reads the endpoint from `BESH_URL`; a browser example under 60 lines, a complete HTML page with its own elements, an import map for `besh-client` and the endpoint in one `data-endpoint` attribute, with inputs `#token` (sent as `Authorization: Bearer <token>`) and `#script` (at first `company --remove 101`), a `#run` button and an `#output` element, that asks with `window.confirm` and inserts server text with `textContent`; the table of results with when to resend and when not; text safety with `clean` and `oneLine`; and the notes of F98, F109, F110, F111, F116, F119 and rule 13 (list the jobs before sending again), and that numbers above 2^53 in records are rounded, so a script should carry large ids in a variable or as text. `client/CHANGELOG.md` has 0.1.0. The test takes both examples out of the README, checks their length, and runs the Node one against the fake server; T51 runs the browser one.
- Files: `client/README.md` (new), `client/CHANGELOG.md` (new), `client/test/readme.test.mjs` (new).
- Reuses: the idea of `DocSnippetsTest`.
- Command: `cd client && npm test`
- Red step: the test fails without the README.
- Depends on: T47 (the examples use the whole interface).
- Commit: `docs(client): the README and the changelog (T52)`
- Reviewer tier: standard.

### T53: the repository's documents
- Acceptance: section 9 of `docs/agents.md` starts with "use `besh-client`" and keeps the rest for another language or file transfer; its Var rule and `docs/protocol.md` (Echoed variables) say "may drop that header and post again, or report the variable and stop", with the reason of D34; `docs/protocol.md` and the root `README.md` link to `client/`; `examples/node/README.md` links to it and says why the example stays. All of them say that the package can be installed once 0.1.0 is published.
- Files: `docs/agents.md`, `docs/protocol.md`, `README.md`, `examples/node/README.md`, `http/src/test/java/io/github/dimipaun/besh/http/docs/DocSnippetsTest.java` (the platform names, F118).
- Reuses: none for a documents task.
- Command: `./gradlew :http:test --tests '*DocSnippetsTest' --tests '*FixtureFormatTest'`
- Red step: naming `besh-client` in section 9 fails `DocSnippetsTest` before its list has it.
- Depends on: T52 (it links to what T52 writes).
- Commit: `docs: use the published client first (T53)`
- Reviewer tier: standard.

## Parallel execution

| Level | Tasks |
| --- | --- |
| 0 | T42, T49, T45 |
| 1 | T43, T44, T50 |
| 2 | T46 |
| 3 | T47, T48 |
| 4 | T52 |
| 5 | T51, T53 |

Critical path by task count (6): T42, T43, T46, T47, T52, T53. By weight (8) it is T42, T43 or T44, T46, T47, T52, T51. T46 is the bottleneck, and splitting it would put two writers in `client.ts`.

`fugaro plan graph` reads the graph without a refusal. The installed version printed no estimate line on 2026-12-27, so none is quoted.


### Edges broken by a contract

None. The decoupling pass is on (`planning.decoupling`, the default) and looked at every edge. T42 settles the types and the script names first, as an ordinary task, so T43, T44 and T50 already run side by side; no other edge is only an interface and also worth a stub and an integration task.

### Edges kept

- **T46 after T43 and T44:** it is mostly the calls to them, and its rule tests need the real ones. Breaking them needs a stub of each and one more integration, and saves nothing on two small tasks.
- **T47 after T46:** one file.
- **T48 after T46:** it tests that the exports work once installed.
- **T52 after T47:** the README's example is run.
- **T53 after T52:** it links to it; pointing readers at an empty folder helps nobody.
- **T43 and T44 after T42:** the build and the types. **T50 after T42:** the script names.
- **T46 after T45:** its tests use the fake server.
- **T51 after T42, T47, T48, T49, T50 and T52:** it runs all of them together.

### Shared files

| File | Writers, by level |
| --- | --- |
| `client/src/client.ts`, `client/test/cases.mjs` | T46 (2), T47 (3) |

Every other file has one writer, so no level holds two writers of one file. T42's files have no other writer.

### Contract changes anticipated

None, as there is no contract. A change to T42's types reaches T43, T44, T46 and T47; a change to its scripts reaches T48, T50 and T51.

## Where each decision and finding lands

| Item | Task |
| --- | --- |
| D33, D39, F87, F88, F117 | T42 |
| D34, F91 | T44, T46, T53 |
| D35, F97, F98, F99, F100 | T43, T44; the constructor's check in T46 |
| D36, F92 | T46 |
| D37 | T50 |
| D38 | O12; T53 says why the example stays |
| F89, F90, F93, F94, F95, F96, F101, F102, F106, F107, F108 | T46 |
| F103 | T44, T47 |
| F104, F105 | T47 |
| F109, F110, F111, F119 | T52 |
| F112 | Considered and declined (O11) |
| F113 | T46, T51 |
| F114 | T49 |
| F115, F116 | T48, T52 |
| F118 | T53 |

Considered and declined: a CommonJS build (D39), an idle limit (F112), a `declined` reason field (the caller's own callback knows), a GitHub release per client version (nobody asked; the notes are in `client/CHANGELOG.md`), an exact-number form of records for `onOut` (D35 covers what is sent back).

## Checks

- U10, U14: the owner, on the first stages.
- U11: the owner's host, with its React page.
- O13: closed after the build by D40.
- U12: the first run of `client.yml`.
- U13: nobody yet; the README names the tested browser.

There are no after-deploy steps.
