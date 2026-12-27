# File transfer for `besh-client`: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development or superpowers:executing-plans. The steps of every task are the same five: write the listed tests, see them fail, write the code, run the task's command, commit.

**Goal:** `@path` uploads and `> @path` downloads in Node through `besh-client/files`, then the example rebuilt on the package.

**Architecture:** the core (`besh-client`) runs the protocol and calls a `FileTransfer` object at two points: a 428 `file` item and a `file` event. `besh-client/files` supplies that object and holds everything that touches the disk or a file URL. Without it the core behaves as 0.1.0.

**Tech stack:** TypeScript 5.9.3 by plain `tsc`, `node:test`, Node 22.13 or later. No runtime dependency.

**Spec:** [`spec.md`](spec.md). **Status: T54 to T58 are implemented, each built by a fresh agent. 0.2.0 was released on 2026-12-27.** The functions of `examples/node/besh.mjs` that T55 and T56 name are now in `client/src`; the file as it was is in commit 5d0e6aa.

## Conventions

As in [the first plan](../js-client/implementation-plan.md): layout, commands, style, "Always", "Ask first" and "Never". One change: `client/src/files.ts` may import `node:` modules; no other file in `client/src` may.

## Global constraints

- Without the `files` option, every request and result equals 0.1.0's.
- 50 MiB (52,428,800 bytes) for each file, up and down.
- File URLs: `http` or `https`, no user name or password, `redirect: 'error'`, `credentials: 'omit'`, sent with the global `fetch` and never the host's `fetch` or `headers`.
- No file URL ever reaches the caller, in a result, a reason or an error. A `reason` is always one of the fixed texts below.
- `complete` never transfers a file.
- A callback that throws makes `run` reject, as today; everything else is a result.

## Review focus

| What could go wrong | Expected | Task |
| --- | --- | --- |
| The user waits so long at a confirmation that the uploaded file expires (a 400 with `file`) | uploaded again, then asked again | T54 |
| The answer breaks off after a file was saved | `cutOff`; the README says that files may be on disk | T54, T57 |
| Overwriting a file changes its permissions | the old permissions stay | T56 |
| Two processes create the target at the same moment | the other one's file is not replaced | T56 |
| An empty file, up and down | works | T56 |

## Tasks

T54 and T55 do not depend on each other. Then T56, T57, the owner's release of 0.2.0, and T58.

### T54: the core asks for files

- **Files:** `client/src/types.ts`, `request.ts`, `events.ts`, `client.ts`, `index.ts`; `client/test/transfer.test.mjs` (new), `request.test.mjs`, `events.test.mjs`.
- **Produces**, exported as types from `index.ts`:

```ts
export interface FileContext { endpoint: string; signal: AbortSignal }
export interface FileTransfer {
  /** The paths the script itself names. */
  typed(script: string): { inputs: ReadonlySet<string>; targets: ReadonlySet<string> };
  /** Both give undefined when it worked, else the reason it did not. They reject only with a callback's own error. */
  upload(name: string, url: string, context: FileContext): Promise<string | undefined>;
  download(name: string, url: string, context: FileContext): Promise<string | undefined>;
}
export interface FileFailed { kind: 'fileFailed'; name: string; reason: string }   // joins RunResult; nothing ran
export interface FileOutcome { name: string; saved: boolean; reason?: string }
// ClientOptions gets `files?: FileTransfer`; End gets `files?: FileOutcome[]`, present only with that option.
```

- **Internal:** `buildBody` takes `files?: ReadonlyMap<string, string>` and writes `File: <path>=<url>` lines after the `Var` lines, so that `varAt` stays right. The path is `JSON.stringify`d when it holds `=`, `"`, white space or anything outside `\x20-\x7e`. The `file` event gets `download`.
- **Rules:**
  - In one 428: ask for the variables first, then upload the files, in the server's order. A declined variable uploads nothing. Confirm items beside either are ignored, as today.
  - An item whose `upload` is not an allowed URL makes the 428 unusable (`refused`), like any bad item. The `File` value is `new URL(upload).href`, so it cannot hold a line break.
  - A name not in `typed().inputs` is not uploaded: `fileFailed`, `the script does not name it as an input`.
  - A 400 with `where: 'header'` and a `file` that this run uploaded: forget that URL and post again. It does not count towards the 5 asks: only 428s do. On the last ask: `fileFailed`, `the server kept asking for it`.
  - A `file` event whose name is not in `typed().targets` is not fetched: `saved: false`, `the script does not name it as a target`. Only these count towards the cap of 200. A second event for a name is ignored.
  - `skippedFiles` lists every name that was not saved. `call.check()` comes before each upload and download.
- **Tests**, with a stub `FileTransfer` that records its calls:
  - `without files, a file item is unsupported and end has no files key`
  - `an upload is followed by the same script with its File header` (fixtures 02 and 04)
  - `a path with a space, = or é is sent as JSON`
  - `a rejected Var after a File header is still named`
  - `an expired upload is uploaded again and confirmed again`: 428 file, 428 confirm, 400 with `file`, 428 file, 428 confirm, 200; two uploads; the second confirm has `repeated: true`
  - `an endless file request stops after 5 posts`
  - `a file the script does not name is never uploaded or fetched`, also for a `>` target asked as an upload
  - `a declined variable uploads nothing`
  - `a failed upload posts nothing more`: one POST, `fileFailed`
  - `a failed download keeps the status of end`
  - `cancelling during an upload gives started false, during a download started true`
  - `a cut-off after a download is cutOff`
  - `complete never calls files`: for a 428 and for a `file` event
  - `no result holds a file URL`
- **Command:** `cd client && npm test`

### T55: which paths a script names

- **Files:** `client/src/typed.ts` (new), `client/test/typed.test.mjs` (new).
- **Produces:** `typedPaths(script: string): { inputs: Set<string>; targets: Set<string> }`, internal.
- **Code:** port `typedPaths`, `group` and their helpers from `examples/node/besh.mjs` without a change of behaviour. It must agree with `core/.../lang/lex/Lexer.java`: anything it is unsure of names nothing.
- **Tests:** port every case of the two `describe` blocks `typed @ paths` in `examples/node/besh.test.mjs`, with their inputs and expected sets unchanged.
- **Command:** `cd client && npm test`

### T56: `besh-client/files`

- **Files:** `client/src/files.ts` (new), `client/src/stage.ts` (new: the URL rules, no `node:`), `client/package.json`, `client/test/files.test.mjs` (new), `client/test/package.test.mjs`, `client/test/e2e/pack.test.mjs`.
- **Consumes:** `FileTransfer` (T54), `typedPaths` (T55).
- **Produces:**

```ts
export interface LocalFilesOptions {
  folder: string;                                       // required; TypeError when empty or not a string
  overwrite?(name: string): boolean | Promise<boolean>; // the name has been through oneLine; only `true` overwrites
  maxBytes?: number;                                    // 52,428,800; TypeError unless above 0
}
export function localFiles(options: LocalFilesOptions): FileTransfer;
// stage.ts: throws when the URL is not allowed
export function stageUrl(url: string, endpoint: string): URL;
```

- **Package:** `exports['./files']` is `{ types: './dist/files.d.ts', default: './dist/files.js' }`. Also `typesVersions: { "*": { "files": ["./dist/files.d.ts"] } }`: without it, TypeScript with `moduleResolution: node` does not find the entry (checked). `files.ts` starts with `/// <reference types="node" />`; the emitted `.d.ts` does not repeat it, so users need no Node types (checked).
- **Code:** port `#stage`, `safePath`, `#upload` and `#download` from `examples/node/besh.mjs`. Differences:
  - they return a reason instead of throwing;
  - an overwritten file keeps its mode (`existing.mode & 0o777`); a new file stays `0600`;
  - `EEXIST` from `link` is `it exists already`.
- **Reasons:** `the path is not allowed`; `the URL is not allowed`; `it is not a regular file`; `it cannot be read`; `it is larger than the limit`; `the upload failed`; `the download failed`; `it exists already`; `it cannot be written`.
- **Tests:** port the F48 upload and download blocks and the file cases of `review pinning tests` and round 4 (path escapes, symlinks at the target and in a folder, a sibling folder with the same prefix, FIFO, size caps, redirects, every private-host spelling and its public neighbours, no credentials), checked by reason and by what is on disk. New:
  - `an empty file goes up and comes down`
  - `an overwrite keeps the mode 0640`
  - `a target created during the download is not replaced`
  - `an overwrite that is missing, false or "yes" keeps the file and fetches nothing`
  - `a failed or cancelled download leaves no temporary file`
  - `an error of overwrite makes run reject`
  - `the headers and fetch of the client are not used for file URLs`
  - in `package.test.mjs`: only `files.ts` may import `node:`; nothing that `index.ts` imports, directly or not, imports `files.ts`
  - in `pack.test.mjs`: import, require and every compile setting also use `besh-client/files`
- **Command:** `cd client && npm test & (cd client && npm run test:pack)` after one build; both must pass.

### T57: proof and documents for 0.2.0

- **Files:** `client/test/cases.mjs`, `support.mjs`, `fixtures.test.mjs`, `e2e/demo.test.mjs`, `e2e/browser.test.mjs`; `client/README.md`, `client/CHANGELOG.md`, `client/package.json` and its lock file; `docs/agents.md`, `docs/protocol.md`, `README.md`; `DocSnippetsTest.java` if it needs a new word. More than five: the version, its notes and its proof land together.
- **Fixtures:** 02, 04, 09 (first exchange) and 14 (second exchange) run with `localFiles` in a temporary folder, against the fake and the demo host, beside their present runs without files. The fake serves `PUT` and `GET` under `/stage/`. Still skipped, with the reason: the `/dev/null` header of 09 and the foreign handle of 14, which the client never sends.
- **Demo host:** `upload and download through the real server`: `cat @./users.csv | t2r --csv --header > @./out.json` with two users gives both in `out.json`.
- **Browser:** the page loads `dist/index.js` and requests neither `files.js` nor `typed.js`.
- **README:** the spec's example with `askUser` written out; the options; `fileFailed` in the results table ("Nothing ran. Yes, once you have fixed the cause"); `files` and `skippedFiles`. Limits in plain words: a cancelled or cut-off run can leave finished downloads on disk; a new file is readable only by its owner; storage on a private address works only on the server's own origin, and a host name that resolves to one is not detected; a disk without hard links gives `it cannot be written`; not tested on Windows; not in browsers.
- **Version:** 0.2.0, `## 0.2.0 (unreleased)`. `readme.test.mjs` covers the new example.
- **`docs/agents.md`, section 9:** a Node host that needs files uses `besh-client/files`; the rules stay for other languages.
- **Commands:** `cd client && npm run build`, then `node --test` on `test/*.test.mjs`, `pack`, `demo` and `browser` side by side; `./gradlew build`.

### The owner: release 0.2.0

`RELEASING.md`, "Before the second release" and "Each release": date the notes, merge, add the trusted publisher, push the tag `client-v0.2.0`, approve on GitHub and on npm.

### T58: the example on the package

- **Started when** 0.2.0 was on npm.
- **Files:** `examples/node/besh.mjs`, `besh.test.mjs`, `README.md`, `package.json` (new), `package-lock.json` (new); `NodeClientE2ETest.java`; `docs/agents.md`, `README.md`, `.gitignore` if `node_modules` is not covered.
- **Code:** `besh.mjs` keeps the terminal: arguments, `BESH_URL`, `BESH_TOKEN`, the typed-ahead queue, the prompts, Ctrl-C. `Client`, `typedPaths`, `group`, `safeUrl`, `redact`, `safePath`, `readBounded`, `depthOf` and its own `clean` go. It uses `localFiles({ folder: process.cwd(), overwrite, maxBytes })`. `package.json` is `private`, `type: module`, with the one dependency `besh-client` `^0.2.0`.
- **Two visible changes, noted in its README:** it needs `npm ci` first, and a variable the server rejects stops the run instead of being dropped (D34).
- **Tests:** keep the REPL tests (typed-ahead, end of input, overwrite prompt, bad token, `--help`), driven through a child process. Before deleting any other test, name in the pull request the test in `client/test` that covers it; one without a counterpart moves to `client/test`.
- **`NodeClientE2ETest`:** runs `npm ci --ignore-scripts` in a temporary copy of `examples/node`, then its tests with `BESH_URL`. It skips and fails without Node as today. This makes `./gradlew build` need the npm registry, also in the Maven release workflow.
- **`docs/agents.md`:** its references to `#stage()`, `#upload`, `#download` and `clean()` in `besh.mjs` point to `client/src/stage.ts`, `files.ts` and `text.ts`.
- **Commands:** `cd examples/node && npm ci && node --test`; `./gradlew build`.
