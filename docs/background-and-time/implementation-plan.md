# `&` and `time`: implementation plan

This plan builds [`spec.md`](spec.md) as amended by [`reconciliation.md`](reconciliation.md): a trailing `&` and the `time` keyword, for server 0.4.0 and `besh-client` 0.3.0.

## Status

**The owner approved every task on 2026-12-28**, on the condition that the reviews of these documents are finished, to be built by local agents. Nothing was implemented at that point. Releases and publishing stay with the owner. The answers that shaped it: D41 (one pull request per task), D42 (the example is updated after client 0.3.0).

## Conventions every part follows

- **Paths.** `CORE` is `core/src/main/java/io/github/dimipaun/besh`, `CTEST` is `core/src/test/java/io/github/dimipaun/besh`, `HTTP` is `http/src/main/java/io/github/dimipaun/besh/http`, `HTEST` is `http/src/test/java/io/github/dimipaun/besh/http`.
- **Commands.** Java: `./gradlew build`. Client, in `client/`: `npm ci`, `npm test`. Example, in `examples/node/`: `npm ci && node --test`.
- **Always:** write the test first and see it fail; before the commit run `./gradlew build` for a Java file or a file in `docs/`, and `npm test` for the client.
- **Ask first:** a new dependency; a public name this plan does not have.
- **Never:** edit `.github/workflows/`; publish, stage or push a tag; put a secret-shaped literal in a test (use `Bearer test-token-not-secret`); weaken a test to make it pass.

## Global constraints and review focus

- `&` changes nothing about authorization, planning, confirmation, audit or the `Detacher` contract: it is another way to write `Detach: true`.
- No new runtime dependency.

What the spec implies and a reviewer must look for, with the task that pins it: a script with `&` that runs in the foreground (T60); a foreground run with a token given for the background, and the reverse (T60); a command behind `time` that skips authorization or confirmation (T63); completion that offers something after a single `&` (T59); a job whose id the client drops (T61).

## Slices

1. **`background`**: T59, T60, T61.
2. **`time`**: T63.
3. **Documents and example**: T62, T64.

Nobody gets either feature before a release, so the order in which T60 and T63 are merged does not matter.

### T59: `&` as a token, and `Background`
- Acceptance: `Background.of` finds a trailing `&` as A15 says and gives the script before it, the position of the `&` and whether that script is one statement. `script` ends right after the last token before the `&` that is neither a line break nor a comment: `purge $n &` gives `purge $n` without the space, because the confirmation token covers the exact text. Take the end from the token and do not trim the text: `a \`, a line break and `&` must give `a`, not `a \`. It is empty for a script without a trailing `&`, for one that does not lex, and when no statement comes before the `&` (`&` alone, or after comments only). When the script before the `&` does not parse, `single` is true, so that planning reports the real error. Every `&` that reaches the parser is a `ParseException` at the `&` with the third text of "Texts": `a & b`, `a |& b`, `each { a & }`, `"$(a &)"`, `if a & then b; fi`, `&` alone, and `a &` through `Shell.run`. Completion gives nothing after a single `&` (F123).
- Files: `CORE/lang/Token.java`, `CORE/lang/lex/Lexer.java`, `CORE/lang/parse/Statements.java`, `CORE/lang/parse/Background.java` (new), `CORE/complete/DefaultCompleter.java`, `CTEST/lang/lex/LexerRobustnessTest.java`, `CTEST/lang/parse/BackgroundTest.java` (new), `CTEST/complete/CompleterTest.java`. More than five: the new token forces the edits in the parser, the completer and the old test.
- Reuses: `Lexer.lex`, `ScriptParser.parse`.
- Interfaces, produced: `Token.Type.AMPERSAND`; in `io.github.dimipaun.besh.lang.parse`:

```java
public final class Background {
    /** The script before a trailing {@code &}, where the {@code &} is, and whether that script is one statement. */
    public record Split(String script, Position ampersand, boolean single) { }
    public static Optional<Split> of(String script, Limits limits)
}
```

- Tests: `BackgroundTest`, `LexerRobustnessTest`, `CompleterTest`. `LexerRobustnessTest` expects the old lexer message for `a & b` and `a |& b`; those two checks move to `BackgroundTest` with the new text.
- Command: `./gradlew :core:test --tests '*BackgroundTest' --tests '*LexerRobustnessTest' --tests '*CompleterTest'`
- Red step: `BackgroundTest` does not compile without `Background`.
- Depends on: none.
- Commit: `feat(core): find a trailing '&' (T59)`
- Reviewer tier: standard.

### T60: the handler runs `cmd &` in the background
- Acceptance: a POST of `purge $n &` gives the same prepare call, job, audit and response as `purge $n` with `Detach: true`, and nothing runs in the request. A confirmation token from the 428 of one form is accepted for the other, and refused for the script in the foreground; a foreground token is refused for `&` (F122). `Render: text` is ignored with `&`, `Detach: true` with `Render` stays a 400, and `&` with `Detach: true` is one job. `a; b &`, and `&` without a `Detacher`, are 400s with `where` = `script`, the position of the `&` and the texts of the reconciliation; `prepare` is not called. An invalid `File` handle is reported before either of them. A `Complete` request is not touched.
- Files: `HTTP/protocol/request/DefaultProtocolHandler.java`, `HTTP/Besh.java` (Javadoc of `detacher`), `CORE/spi/Detacher.java` (Javadoc: the script comes without its `&`), `HTEST/protocol/request/DetachTest.java`.
- Reuses: `serve`, `detach`, `Refusal.script`; `Harness` and the helpers of `DetachTest`.
- Interfaces: consumes `Background.of` and `Split` (T59). In `serve`, build a new `ScriptRequest` with the shortened script, `renderText` false and `detach` true, after `handles(...)` and before `tokens.verify`; `missing(...)` and `detach(...)` then get the same `ScriptRequest`. Nothing after that point needs to know about the `&`.
- Command: `./gradlew :http:test --tests '*DetachTest'`
- Red step: `purge $n &` reaches `prepare` with its `&` and without the `DETACH` flag.
- Depends on: T59 (it calls `Background.of`; its tests need the real one).
- Commit: `feat(http): run a script that ends in '&' in the background (T60)`
- Reviewer tier: opus with a mandatory independent review: it decides what a confirmation is good for.

### T61: the client reports a job it did not ask for
- Acceptance: `run('x &')` without `detach` returns `{ kind: 'detached', id }` as soon as the event arrives, and `client.vars` stays as it was (F124). With `detach: true` nothing changes. A normal run that gets `end` and no `detached` event returns `end`.
- Files: `client/src/client.ts`, `client/test/detach.test.mjs`, `client/test/rules.test.mjs`, `client/test/typed.test.mjs` (a comment, F127), `client/README.md`, `client/CHANGELOG.md`.
  More than five: two tests pin the old rule (F124). In "rule 9" of `rules.test.mjs`, remove only the `detached` line from the stream; the other unknown events stay.
- Reuses: the event loop in `#resolve`.
- Interfaces: produces no new name. The README says at `detached`, at the note on files in a job, and at "A background job without an answer" that a script can end in `&` with besh 0.4.0 or later (an older server answers 400). Its browser example, which runs what the user types, prints `result.id` for `detached`; today it would print the kind and nothing else. The changelog gets a section `0.3.0 (unreleased)`; the version in `package.json` stays for the owner's release step.
- Command: `cd client && npm ci && npm test`
- Red step: the test that now says "ignores a detached event" is rewritten to expect `detached`, and gets `end`.
- Depends on: none (it runs against the fake server).
- Commit: `feat(client): return a job that a script started with '&' (T61)`
- Reviewer tier: standard.

### T63: the `time` keyword
- Acceptance: an unquoted `time` in front of a pipeline, wherever a pipeline may start, runs it and then sends one message in the format of the reconciliation to the error channel, with any status (F132). The status, output, redirects, `errexit` and `pipefail` are those of the pipeline without `time`. `time a && b` times only `a`. These are parse errors at the word: `time` with nothing after it, `time time a`, and `a | time b` (F130). A command behind `time` that is denied, needs a confirmation, reads an `@path` or reads a missing variable under `nounset` is answered as it is without `time`. `'time' a` runs a host command named `time`. Completion after `time ` offers commands.
- Files: `CORE/lang/ast/Node.java`, `CORE/lang/parse/Statements.java`, `CORE/lang/parse/ScriptParser.java`, `CORE/engine/plan/Planner.java`, `CORE/Needs.java`, `CORE/engine/interp/Run.java`, `CORE/complete/DefaultCompleter.java`, `CTEST/lang/parse/ParseSupport.java`, `CTEST/e2e/TimeE2ETest.java` (new), `CTEST/complete/CompleterTest.java`. More than five: the sealed `Node` forces them together (F129).
- Reuses: `Run.exec`, which already turns an error into a status, so the message also comes after a failure; `DefaultCompleter.KEYWORDS`; the helpers of `CTEST/e2e/E2e.java`.
- Interfaces, produced: `record Time(Node body, Position position) implements Node`. `body` is whatever `Statements.pipeline` returns.
- Tests: `TimeE2ETest` goes through `Shell`, with one test each behind `time` for a denied command, a `ConfirmWhen` command, an `@path`, a missing variable under `nounset`, and a `ConfirmWhen` command inside `each { time ... }` whose option comes from a block variable: `Needs.walk` must pass `inBlock` on, or the run skips its check of computed options (F65). It matches the message with a pattern and never compares a duration.
- Command: `./gradlew :core:test --tests '*TimeE2ETest' --tests '*CompleterTest'`
- Red step: `time echo a` is "not available: time".
- Depends on: T59 (both edit `Statements.java`, `DefaultCompleter.java` and `CompleterTest.java`).
- Commit: `feat(core): time a pipeline (T63)`
- Reviewer tier: opus with a mandatory independent review: a missed walk would skip authorization.

### T62: the fixture, the documents and the changelog
- Acceptance: fixture `21-background` shows a confirmed `company --remove 101 &` with its `detached` event, a 400 for `users; users &`, and a 400 for `cat @./users.csv &`. The demo host and the client both replay it. The documents say what "Changes" lists, and no text still says that only `Detach: true` starts a job.
- Files: `docs/protocol/fixtures/21-background.txt` (new), `HTEST/wire/FixtureFormatTest.java`, `HTEST/e2e/FixtureReplayTest.java`, `client/test/cases.mjs`, `docs/protocol.md`, `docs/api.md`, `docs/embedding.md`, `docs/agents.md`, `HTEST/docs/DocSnippetsTest.java`, `CHANGELOG.md`. More than five: the fixture forces the three tests (F128), and the example class `DocSnippetsTest` (F133).
- Changes: `protocol.md`: "Background runs" gets `&`, its two 400s and the ignored `Render`; the `err` event mentions `time`; the fixture table gets a row and the introduction counts twenty-one; the text on the token says that `cmd &` and `cmd` with `Detach: true` are the same request, so that a token for one is good for the other (F122). `api.md`: the `Detacher` row names `&` too. `embedding.md`: "Background runs" gets `&`, the settings table still says that without a `Detacher` it is a 400, `JobOutput` writes `err: ` (F133), and "Clashes with a built-in" says that `time` is a keyword: what it does, and that a host command of that name must be called as `'time'`. `agents.md`: `detached` can also follow a script that ends in `&`, so a client must always show the `id`. `CHANGELOG.md`: a section `0.4.0 (unreleased)`; under "Check before you upgrade" the reserved word `time` with the quoted form (F131), the public `Token.Type` and `Node` (F134) and the older clients that do not show the id; under "New" both features.
- Reuses: `19-detach.txt` and its entry in `cases.mjs`.
- Interfaces: consumes the behaviour of T60, T61 and T63.
- Command: `./gradlew build && cd client && npm ci && npm test && npm run test:demo`
- Red step: with the fixture alone, `FixtureFormatTest` and `client/test/fixtures.test.mjs` fail.
- Depends on: T60 (the demo host replays the fixture), T61 (the client does), T63 (the documents describe `time`).
- Commit: `docs: '&' and time, with a fixture (T62)`
- Reviewer tier: standard.

### T64: the example shows the job
- Acceptance: at `besh>`, a script that ends in `&` prints `besh: runs in the background as <id>` on the error stream, with the id cleaned by `say`. The example installs `besh-client` 0.3.0.
- Files: `examples/node/besh.mjs`, `examples/node/besh.test.mjs`, `examples/node/package.json`, `examples/node/package-lock.json`, `examples/node/README.md`.
- Reuses: `report` and `say` in `besh.mjs`.
- Interfaces: consumes the `detached` result (T61), from npm.
- Command: `cd examples/node && npm ci && node --test`
- Red step: with 0.3.0 installed and no case in `report`, nothing is printed.
- Depends on: T61, **and on the owner having published `besh-client` 0.3.0**. Check that the lock file changes only that package: the release job runs what it pins (`RELEASING.md`).
- Commit: `feat(examples): show the id of a background job (T64)`
- Reviewer tier: standard.

## Parallel execution

| Level | Tasks | Waits for |
| --- | --- | --- |
| 1 | T59, T61 | nothing |
| 2 | T60, T63; T64 after the npm release | T59; T61 |
| 3 | T62 | T60, T61, T63 |

Critical path: three tasks, T59, then T60 and T63 side by side, then T62. By weight T63 is the longer of the two.

| File | Written by | Same level? |
| --- | --- | --- |
| `Statements.java`, `DefaultCompleter.java`, `CompleterTest.java` | T59, T63 | no |

No other file has two writers.

## The dependencies the plan broke and kept

The decoupling pass is on (`planning.decoupling`, the default) and looked at every edge. It broke none.

- T59 to T60, kept. T60 needs only a signature from T59, but a contract and an integration task would weigh more than T59 itself, and the tests of T60 need the real answer for each script.
- T59 to T63, kept: three shared files.
- T60, T61 and T63 to T62, kept: T62 replays and describes what they do.
- T61 to T64, kept: the example runs the published package.

T62 holds both features' documents so that T60 and T63 share no file and can run side by side.

`fugaro plan graph` 0.51.0 reads the graph without a refusal: 6 tasks, 3 levels, no edge broken, so the path is three tasks before and after. It printed no estimate line, so none is quoted, and no budget is reserved.

## Checks the plan takes

None beyond the tests of each task.

## After the merge, by the owner

1. Release `besh-client` 0.3.0 as `RELEASING.md` says, once T61 is merged. T64 can start then.
2. Release server 0.4.0, once T62 is merged. Client first, so that users can see a job's id when `&` starts to work.

## Considered and declined

- `nohup`, `jobs`, `fg` and `kill`, and `&` in the middle of a script: non-goals of the spec.
- A second message from the server that repeats the job's id for older clients: newer clients would show it twice.
- Refusing a host command named `time` in `build()`: F131.
