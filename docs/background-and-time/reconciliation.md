# `&` and `time`: reconciliation of the spec against the code

Checked against `origin/main` at `e1b5f8f` on 2026-12-28, by reading the code and by running a probe on the compiled `core`. Owner: Dimi Paun.

This document amends [`spec.md`](spec.md). **Where the two disagree, this document wins.** It continues the numbering of [`../js-client/reconciliation.md`](../js-client/reconciliation.md) and [`../client-files`](../client-files/implementation-plan.md): decisions `D41`–`D42`, findings `F121`–`F134`, unverified `U15`, assumptions `A15`–`A17`. Lower numbers refer to the earlier documents.

## What the repository already has

| Spec concept | What the repository has |
| --- | --- |
| Handing a script to the host | `DefaultProtocolHandler.serve` and `detach`, `Detacher`, the flag `ShellService.DETACH`, the event `Event.Detached`. |
| `&` | `Lexer` refuses a single `&` with "background jobs ('&') are not supported in v1", at any depth (probed). |
| `@path` refused for a job | `Shell.plan` answers `Invalid` at `Needs.firstPath` when the `DETACH` flag is set. |
| `time` | Nothing: an ordinary command name. |
| Keywords | `Statements.element` recognises unquoted `if`, `for` and `while`; `DefaultCompleter.KEYWORDS` skips keywords. |
| A `detached` result in the client | The type `Detached` in `client/src/types.ts`. `BeshClient` returns it only when the caller passed `detach`. |

## Modules

Two capabilities that ship and are tested apart, as the spec has them. Neither needs the other.

| Module id | Responsibility | Depends on |
| --- | --- | --- |
| `background` | A trailing `&` | none |
| `time` | The `time` keyword | none |

## Assumptions

- A15. "The last token" ignores blank lines and comments after the `&`, so `cmd & # nightly` works.
- A16. Server 0.4.0 carries both features, and `besh-client` 0.3.0 the client part. The owner makes both releases.
- A17. The rigor stays startup (D16).

## Findings

| # | Class | Module | Finding | Consequence |
| --- | --- | --- | --- | --- |
| F121 | Gap | background | `Prepared` cannot tell the handler that a script ends in `&`, and the `Detacher` must get the script without it. | Resolution: core gets a small public class, `lang.parse.Background`, which finds a trailing `&`. The handler calls it before `prepare` and goes on with the shorter script. The syntax tree and `ShellService` do not change. The shorter script ends with the last token before the `&` that is not a line break or a comment, so `purge &` gives exactly `purge`. Everything removed is at the end, so error positions stay right. |
| F122 | Gap | background | The confirmation token covers the script text and the flags (F78). | Resolution: mint and verify over the shortened script with `DETACH`. A token for `cmd &` is therefore also good for `cmd` with `Detach: true`, which is the same request, and never for `cmd` in the foreground. |
| F123 | Gap | background | `DefaultCompleter` gives nothing after a single `&` only because the lexer throws there. Once `&` is a token, `a & b` would offer the options of `a`. | Resolution: the completer keeps answering nothing after a single `&`. |
| F124 | Rule | background | F104 says that a `detached` event in a normal run is ignored, and two tests pin it: `client/test/detach.test.mjs`, and "rule 9" in `client/test/rules.test.mjs`, which has the event among the ones to ignore. | The approved spec overrides that part of F104: `run` returns `detached` for any script. Both tests change. A normal run that ends with `end` and no `detached` stays an `end`. |
| F125 | Gap | background | The Node example has no case for a `detached` result, and it installs the published `besh-client` 0.2.0. It would print nothing for `cmd &`. | D42. |
| F126 | Exists | background | The example sends `Render: text` with every script unless started with `--raw`. | Confirms the spec's rule to ignore `Render` with `&`. The answer holds no `out` event. |
| F127 | Exists | background | `typedPaths` returns nothing for a line with a single `&`. For `cat @./f &` the server answers 400 before it asks for a file. | No change to `client/src/typed.ts`, as the spec says. Its test comment "a server lex error" becomes wrong and is corrected. |
| F128 | Gap | background | A new protocol fixture must be listed in `FixtureFormatTest` and in `client/test/cases.mjs`, and `FixtureReplayTest` counts the fixtures (`hasSize(20)`), or both builds fail. | The fixture comes in a task after the server and the client parts. |
| F129 | Gap | time | `Node` is sealed, and four `switch` statements have no default: `ScriptParser.children`, `Planner.walk`, `Needs.walk` and, with a default that refuses, `Run.eval`. | A node `Time` must be added to all four in one task. The test helper `ParseSupport.sx` has a fifth such `switch`, without which no core test compiles. The compiler finds all but `Run`; a test must cover that one. That the planner walks it is what keeps the commands behind `time` authorized. |
| F130 | Gap | time | `a \| time b` would look for a command `time` and answer "not available", which misleads. | Resolution: a parse error that says `time` goes before the whole pipeline. |
| F131 | Exists | time | The spec's way to call a host's own `time` works: `'time' a` and `'time' a \| head` run the host command, as `'if'` does today. Only a quoted name alone in front of a pipe, `"time" \| head`, is refused, for every command (probed). | No new rule. The changelog names the quoted form. `ShellBuilder.build()` does not refuse a command named `time`, as it does not refuse one named `if`. |
| F132 | Gap | time | The spec does not say what happens at a cancel or a timeout. | Resolution: the message comes with any status, 124 included, and after the pipeline's own messages. |
| F133 | Gap | time | The `JobOutput` example in `embedding.md` stores each message as `error: ...`, so a job would show `error: real 12.345s`. | Resolution: the example writes `err: ` instead. `DocSnippetsTest` holds the same class and changes with it. |
| F134 | Gap | both | `Token.Type` and `Node` are public. | A host with an exhaustive `switch` over either no longer compiles. The changelog says so, as 0.2.0 did for `Event`. |

Completeness: the commands and boundaries come from the earlier plans and are repeated in [the plan](implementation-plan.md). Every goal of the spec has an observable result.

## Decisions

| # | Question | Recommendation | Alternative and its cost | Answer |
| --- | --- | --- | --- | --- |
| D41 | The spec's "Delivery" says two pull requests. One per feature, or one per task? | One per task: small reviews, and server and client can be built side by side. | Two, as in the spec: one large first pull request across Java and JavaScript, nothing in parallel. | **One per task** (2026-12-28). It replaces "Delivery" in the spec. |
| D42 | Should the Node example be updated (F125)? | Yes, once 0.3.0 of the client is on npm. | No: the repository's own terminal starts jobs silently. | **Yes, after client 0.3.0** (2026-12-28). |

## Resolutions on details

- **Nothing before the `&`.** For a script that is only `&`, or only comments and then `&`, `Background.of` finds nothing, and the parser refuses it at the `&` with the third text below. No empty job is queued.
- **Statements.** `a; b &` and `a` newline `b &` are refused. `a; &` and `a` newline `&` hold one statement and are accepted; Bash refuses them, but nothing is ambiguous.
- **Texts.** At the `&`: "background runs are not supported" without a `Detacher`, and "'&' runs one command in the background; it cannot follow several" for several statements. Anywhere else, and in a direct call of `Shell`: "'&' is not allowed here; it can only end a script that a client sends".
- **Order.** Several statements are reported before a missing `Detacher`. Both come after the check of the `File` handles and before planning, where `protocol.md` ("Precedence") puts a script that does not parse, like any syntax error, so neither tells anything about a denied command.
- **Audit.** The request entry has the script without the `&`, the same as for `Detach: true`. A script refused in the handler is not audited, the same as `Detach` without a `Detacher`.
- **Time format.** `real `, the seconds with three decimals and a dot in every locale, then `s`.
- **Release order.** Client 0.3.0 before server 0.4.0. An older client starts a job but does not show its id.

## Open tensions

None.

## Open items

None.

## UNVERIFIED

- U15. Whether a host outside this repository has its own `time` command, or an exhaustive `switch` over `Node` or `Token.Type`. The owner can say. The changelog covers it either way.
