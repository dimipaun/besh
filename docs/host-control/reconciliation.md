# Host control: reconciliation of the spec against the code

Checked against `origin/main` at `c093cb4` on 2026-12-26, by reading the code and by running a probe against the released `besh-core` 0.1.0 jar with picocli 4.7.7. Owner: Dimi Paun.

This document amends [`spec.md`](spec.md). **Where the two disagree, this document wins.** It continues the numbering of [`../server-side-shell/reconciliation.md`](../server-side-shell/reconciliation.md): decisions `D24`–`D32`, findings `F51`–`F86`, unverified items `U7`–`U9`, open items `O6`–`O9`. `D1`–`D23` and `F1`–`F50` refer to that document.

## What the repository already has

| Spec concept | What the repository has |
| --- | --- |
| Host-controlled parsing | `PicocliAdapter.commandLine` builds a default `CommandLine` and pins only `setExpandAtFiles(false)`. No hook. |
| Aliases | Nothing. `@Command(aliases)` is ignored: `pb` is "not available". |
| Built-in names | `ShellBuilder`'s constructor registers them; `DefaultCommandRegistry.registerAll` refuses a duplicate. |
| Confirmation | `@Confirm` per class, `Planner.plan` turns it into an `Item`, `ConfirmToken` binds the answer. |
| Which variables a script binds | `Needs` already collects them (`bound`) and knows when it is inside a block. Part 3's static test reuses it. |
| Long runs | `Limits.maxExecutionTime` and a second `Shell` work today, as the spec says. |
| Mounting | `DefaultProtocolHandler`, `NdjsonEventWriter` and `ProtocolHandler.headers` are public; the wiring is private to `Besh.start`. |

## Capability map (approved, D24)

| Module id | Spec part | Responsibility | Depends on |
| --- | --- | --- | --- |
| `parse-policy` | 1 | The host's parser settings, argument rewrite, error text; command aliases | none |
| `builtin-rename` | 2 | Renaming a built-in; clash checks at `build()` | none |
| `mount` | 5 | `Besh.handler()` | none |
| `confirm-when` | 3 | Option-dependent confirmation; early argument errors | `parse-policy` |
| `detach` | 4 | `Detach: true` and the `Detacher` | none |

Build order: `parse-policy`, `builtin-rename` and `mount` (they unblock the host), then `confirm-when`, then `detach`.

## Assumptions

- A7. "The host" is one application; its needs decide 0.2.0, but every setting stays general.
- A8. "Additive" means source and binary compatible for a host that calls the 0.1.0 API. A record or interface may gain a constructor or a default method, not lose or change one.
- A9. "Request variable" means a `Var` header value or an entry of `vars`. An absent one expands to the empty string, as today.
- A10. The rigor stays startup (D16).

## Findings

| # | Class | Module | Finding | Consequence |
| --- | --- | --- | --- | --- |
| F51 | Exists | parse-policy | Every "0.1.0" cell of the part 1 table is right; I ran each row. | None. The rows become acceptance tests. |
| F52 | Gap | parse-policy | `Run.pipeline` asks `mayRun(user, command, args)` first and looks the command up afterwards. `rewrite` and aliases need the command before that. | The run-time order becomes: expand, find (which resolves an alias), rewrite, authorize, bind. The name was already authorized at planning, so no hook runs for a command denied by name. |
| F53 | Gap | parse-policy | `CommandRegistry.instantiate` is the only seam between the engine and picocli, and it throws a plain `IllegalArgumentException` whose text `Run` must hide because it may echo a value. | `CommandRegistry` gains default methods (`rewrite`, `explain`, `builtin`, `confirmsWhen`). `explain` turns a binder error into text that may be shown; the exception's own message stays hidden. |
| F54 | Wrong | parse-policy | "Rules that must survive" says the authorizer always sees exactly what is bound. picocli's abbreviated and case-insensitive option names break it: `--remove-a` and `--REMOVE-ALL` both bind `--remove-all` (probed), and the authorizer sees the text as typed. | D29: both switches, and the same two for subcommands, are pinned off after `configure`. Case-insensitive enum **values** stay available. |
| F55 | Gap | parse-policy | "Other picocli switches that reach files, system properties or the environment": user-typed `${env:HOME}` and `${sys:...}` are **not** interpolated (probed), so nothing to pin there. Annotation defaults are interpolated, but only the host writes those. | Pin `expandAtFiles`, the four name switches (F54) and interactive options (F56). Two more switches make picocli read an argument differently from the authorizer (probed): with `trimQuotes`, a value `"--remove-all"` that carries its own quotes binds the option, and with another end-of-options delimiter plus `unmatchedArgumentsAllowed`, options after a literal `--` count, which F65 relies on not happening. Both are pinned: `setTrimQuotes(false)`, `setEndOfOptionsDelimiter("--")`. A host's own `defaultValueProvider` or default text is the host's choice. |
| F56 | Gap | parse-policy | An `interactive = true` option typed without a value reads the **server's** stdin and prints a prompt on its console (probed on 0.1.0). With early binding that would happen during planning. | D30: always bound as an ordinary option. Clearing `interactive` alone is not enough: the default arity is 0, so `--password` alone would bind an empty string (probed); the copy also gets arity 1. An option inherited by subcommands must be removed at every level before its copy is added once, at the top (probed: replacing level by level is a duplicate-name error). picocli refuses to replace an option that sits in an `@ArgGroup` (probed: `UnsupportedOperationException`), so for that one case `build()` fails with a message naming the option. |
| F57 | Gap | parse-policy, builtin-rename | `ShellBuilder.command` registers at once. A policy or a rename set later in the chain would come too late. | The builder collects classes and registers them in `build()`, built-ins first, into a fresh registry. So an invalid class or a duplicate name now throws from `build()` instead of `command()`. Release note. |
| F58 | Gap | parse-policy | Aliases are ignored today, so a host whose alias equals a built-in's name (`sort`, `test`, `count`...) builds on 0.1.0 and will fail `build()` on 0.2.0 with no new setting used. | Accepted: the spec asks for the failure, and `renameBuiltin` resolves it. The message names both sides. Release note. |
| F59 | Gap | parse-policy | Which name do messages use when an alias was typed? | Resolution: a denial echoes what was typed. Everything after authorization (errors, kind checks, items, audit) uses the canonical name. |
| F60 | Gap | parse-policy | `rewrite` may return null, or a value that is not JSON. | Resolution: null counts as an exception, so "invalid arguments"; a non-JSON value already fails in `PicocliAdapter.asString`. |
| F61 | Gap | builtin-rename | "Its own error messages use that name" touches about 30 hard-coded `t2r: `, `cat: `, `grep: ` strings in eight classes. | Resolution: do not edit them. A renamed built-in is wrapped, and the wrapper replaces a leading `<old>: ` in what it sends to `err`. |
| F62 | Gap | builtin-rename | After `renameBuiltin("t2r", "to-records")` a host may register its own `t2r`; a hint looked up by the name `t2r` would point at the host's command. | The planner asks the registry for the current name of the built-in `t2r`, and hints only that. |
| F63 | Gap | builtin-rename | An authorizer rule that allowed the harmless built-in `group` now allows the host's own `group`. | Document it beside `renameBuiltin`: review the rules of both names. |
| F64 | Gap | confirm-when | Replacing a whole argument by a placeholder turns `--company=$x` into a positional `<computed>`: the option vanishes and the prompt with it. | Resolution: replace each computed **part** and keep the literal text: `--company=<computed>`. |
| F65 | Wrong | confirm-when | The rule "refuse a value starting with `-`; `--company=$x` is fine" misses glued text. On 0.1.0, `--remove$x` with `-all`, `-$x` with `-remove-all`, and `-i$x` with `r` each switch on another option (probed). | Resolution: an argument that holds a computed part and expands to text starting with `-` is refused unless its literal text **before the first part that is not literal contains `=`**. (Not "before the first computed part": in `$x=$req` the run cannot tell which part was computed, and `x=--force` would pass as `--force=true`.) The check reads each word's text after expansion and before `rewrite`, because `rewrite` returns a list with no link to the words. The number `-5` counts, and it covers each element of a spread. A literal `--` earlier in the command ends the check. Not covered, so documented for the host: a `rewrite` that turns a word without `-` into an option or drops a literal `--`, and option names declared without `-`. *Resolution after the second review of I3, 2026-12-26:* `--opt=$x` is a value only if picocli takes it as one, and for an option whose value is optional it parsed `--opt=--all` as `--opt --all`; the binder now refuses, for every command, an attached value that picocli would read as an argument of its own (another option, a subcommand, `--`), and an empty one in a cluster (`-vo=`), for which picocli takes the next word. |
| F66 | Gap | confirm-when | The check needs to know which words planning could not know; at run time a request variable and a script variable look the same. | The plan carries two sets of positions to the run: commands that got an item, and computed words. |
| F67 | Gap | confirm-when | A block argument (`each { ... }`) is neither a literal nor computed, and its real handle needs a running session. | Resolution: planning passes a stand-in `Block`; it binds as `{block}`, as at run time. `rewrite` gets it like any other value. |
| F68 | Gap | confirm-when | Under `Set: nounset`, a missing request variable is a 428 `variable` item, but a plan error (400) comes before the 428 (protocol, Precedence). `head -n $limit` would answer 400 before the client could supply `limit`. | Resolution: under `nounset` an argument that reads a missing request variable counts as computed. The client gets the 428, and the repost is checked in full. |
| F69 | Gap | confirm-when | Expansion lives in `Expander`, which needs a session. A second expander for planning would drift from it. | Planning uses the same `Expander` over a scratch session. An argument whose expansion fails is left for run time, which reports it as today. |
| F70 | Gap | confirm-when | Planning has no time limit and `prepare` ignores cancellation. One bind costs about 35 µs, so the longest script (64 KiB) costs about 1 to 1.3 s, but `cmd $big` repeated renders `$big` each time. A prompt that echoes `$big` would also be kept once per command and sent in the 428. | Resolution: once the prompts of a plan pass `maxOutputBytes` in total, further items use the generic text, but the item of a refused command keeps `<command>: it may need confirmation`. And planning stops at `maxExecutionTime` from its start, and when the caller is interrupted, with `Invalid("planning exceeds the time limit")`. |
| F71 | Gap | confirm-when | Binding before the argument check lets host converters and setters see arguments `mayRun(user, command, args)` refuses. | D28: for a command with all arguments known, planning asks that check first; on a refusal it binds nothing, a `ConfirmWhen` command gets an item all the same (D28 as amended), and the run refuses it as today (127) if the authorizer still does. With a computed argument there is nothing real to ask about, so the placeholder bind goes by name only. |
| F72 | Gap | confirm-when | An integer option refuses `<computed>`, so the spec's generic item would prompt for plain reads. | D27: retry with `0` for every computed part. If the command then asks, issue the generic item (its own text would show a false 0); if not, issue none. If `0` does not bind either (an enum), issue the generic item. *Resolution after the review of I3, 2026-12-26:* a spread stands in as one value but may give none or several, which moves the words after it, so a command that asks with a computed spread gets the generic item too, never its own text. *Resolution after the third review of I3, 2026-12-26:* an option may also take a computed word as its own value (`--no-all $x`, `--skip 1 $x 101`), so planning always binds with `<computed>`, `0` and `true`; the command's own text is shown only when `<computed>` binds and every other stand-in that binds gives the same text with that value in it. Any other question gives the generic item. |
| F73 | Gap | confirm-when | `confirmPrompt()` may throw, or return null or a blank text. | Resolution: fail closed on a throw, a null or a blank text. At planning, the generic item; at run time, refuse. |
| F74 | Gap | confirm-when | Which status for "needs confirmation"? 0, 1, 2, 124, 126 and 127 are taken. | Resolution: **125**, for both refusals of "Running". Like 127, it does not stop the script unless `errexit` is set, and no command audit entry is written, since nothing ran. |
| F75 | Gap | confirm-when | Early errors also reach code that would not run: `if false; then cmd --bogus; fi`, and `cmd --bogus \|\| echo fallback`, which works on 0.1.0 (probed). | D25: accepted. Release note. |
| F76 | Rule | confirm-when | `embedding.md`, `agents.md`, `Authorizer` and `AllowListAuthorizer` say the argument check runs "at run time only" and "just before" the command. D28 makes that untrue. The first two also say that an option smuggled in a variable gives the caller nothing new; with `ConfirmWhen` it would skip a prompt. | The four texts change with the task that changes the behaviour or documents it. |
| F77 | Gap | detach | The handler cannot see that a script uses `@path`: `prepare` reports only missing uploads, and `> @path` never shows up. | Resolution: the handler passes the request flag `detach` to `prepare`, which answers `Invalid` at the first `@path`: a 400 with `where` = `script` and a position. |
| F78 | Gap | detach | The confirmation token covers the flags as a set. | The same flag puts `Detach` under the token with no change to `ConfirmToken`. A client cannot send it by itself: `Set: detach` is a 400 (`HeaderParser`). The `Detacher` receives the client's flags without it. |
| F79 | Gap | detach | "Audited once when it is detached": the auditor lives in `Shell`, which audits a refusal in `prepare` but not a `Ready`. | Resolution: `prepare` with the `detach` flag audits `Ready` with status 0. If the `Detacher` then throws, the client gets a 500 and that entry stays; no second entry follows, because no job ran. |
| F80 | Gap | detach | The protocol accepts a replay of a confirmed request for 60 s (F44), so a client that retries can queue a destructive job twice. | Document it on `Detacher`: a host that cannot tolerate that refuses a duplicate itself. Single-use tokens would need server state. |
| F81 | Wrong | mount | "The interrupt besh sends is cleared, one from the host is left set" cannot be kept by looking at the flag: `Shell.onEngine` waits in `join`, which clears it (probed), so an interrupt from the host and one from besh look the same. The ping thread may also interrupt just after the request ended and hit the pool's next request. | Resolution: besh no longer interrupts the host's thread. `ResultSink` gains the default method `cancelled()`, which turns true when a ping cannot be written; `Shell` polls it while it waits and interrupts its own engine thread. Any interrupt on the calling thread is then the host's, and stays set as today. |
| F82 | Gap | mount | `close()` does nothing unless `start()` succeeded; `handler()` called twice would give two concurrency gates; and staging is mounted only by `start()`. | Resolution: `close()` always releases the scheduler; a second `handler()` throws; after `close()` a request gets the usual 500 and nothing runs. The host mounts staging itself or uses its own `FileStager`; documented. |
| F83 | Rule | mount | `DocSnippetsTest` compiles every `java` block of `embedding.md`, and there is to be no servlet dependency. | The servlet example uses an untagged code fence, and the mount test exercises the same steps on a second JDK server. |
| F84 | Wrong | all | "Parts 1, 2, 4 and 5 are independent" holds for behaviour, not for files: parts 1 and 2 share the registry, builder and planner, and every part edits the same documents. The documents also hard-code "seventeen" fixtures, and the repository has no release notes file (`release.yml` generates them from pull request titles). | The plan orders tasks by file. A new `CHANGELOG.md` holds the notes the spec asks for. |
| F85 | Gap | confirm-when, detach | The token proves that the user confirmed this script, not which prompts they saw. If the user's rights, the policy or the commands change between the 428 and the run, the new plan may hold an item the user was never shown, and `confirmed` covers it. In the foreground the window is the token's 60 s; for a detached job it is the time in the queue. | Resolution: documented on `Detacher` and in `embedding.md`: the job's shell must have the same commands, policy and authorizer, and a host that changes rights while jobs wait must check again itself. |
| F86 | Gap | builtin-rename | The parser allows a `{ ... }` block only after the literal name `each` (`Statements`). A renamed `each` could never get its block, and a host command named `each` would get the block syntax. | Resolution: renaming `each` fails `build()` with a message that says why. Full support would hand the current name to the parser; the host needs only `group` (D32). |

## Decisions

All answers were given on 2026-12-26 by Dimi Paun.

| # | Question | Recommendation | Answer |
| --- | --- | --- | --- |
| D24 | The capability map | Approve the five module ids | **Approved.** |
| D25 | Early argument errors for every command? (spec question 1, F75) | Every command | **Every command**, built-ins included. No half-run scripts. |
| D26 | `Detach` in besh or in the host? (spec question 2) | In besh | **In besh.** Only besh can verify the confirmation token. |
| D27 | A computed argument that cannot bind as text (F72) | Retry with `0` | **Retry with `0`.** Reads stay silent; an unconfirmed destructive call is refused at run time. |
| D28 | Ask the argument check before binding at planning? (F71) | Ask first | **Ask first.** Keeps the order authorize, then bind. *Amended by the owner 2026-12-26 after the review of T34:* a `ConfirmWhen` command whose arguments the check refuses at planning gets an item all the same, still without binding. Reason: the confirm token does not cover the items shown and the confirmed request is planned afresh, so an authorizer that refuses first and allows within the 60 s would run a command the user was never asked about. |
| D29 | Abbreviated and case-insensitive option names (F54) | Force them off | **Force them off.** A host maps loose names in `rewrite`. |
| D30 | Interactive options (F56) | Always bind as ordinary options | **Always.** *Amended after the answer:* inside an `@ArgGroup` picocli makes this impossible, so there `build()` fails; confirmed on 2026-12-26 (O6). |
| D31 | An instance factory for Spring beans? | No factory | **No factory.** The host's commands look up their services themselves (O7). |
| D32 | May `each` stay the one built-in that cannot be renamed? (F86) | Refuse the rename | **Refuse it.** The host needs only `group`. Asked after review round 3. |

### What the amended rules add up to (`confirm-when`)

Planning, for each command in script order, after the 403 and the existing plan checks:

1. **All arguments known:** rewrite, then ask `mayRun(user, command, args)`. Refused (a throw counts too): bind nothing, no error; a `ConfirmWhen` command gets an item with the `@Confirm` text when there is one, else the refused-arguments text below, and its position is in `Plan.Ok.asked` (D28 as amended); go on to the next command. Allowed: bind. A bind error is a 400 at the command's position. If the command implements `ConfirmWhen` and returns a prompt, issue an item with it.
2. **Some computed, and the command implements `ConfirmWhen`:** bind with `<computed>`, `0` and `true`. No item when none of them asks; the command's own text only when all that bind ask the same, apart from the value, and there is no computed spread; else the generic item, also when neither `<computed>` nor `0` binds (D27, F72). Never a 400. When the arguments cannot be expanded at planning (here, or in step 1 for a `ConfirmWhen` command), issue the generic item and also list in `Plan.Ok.computed` every word with a part that is not literal, inside double quotes too, because the user was not shown its value.
3. **Some computed, any other command:** nothing; the run reports errors as today.
4. A class with `@Confirm` always gets an item, with the `ConfirmWhen` text when step 1 or 2 gave one.

The generic item reads `<command>: arguments are computed while running; it may need confirmation`. The refused-arguments text reads `<command>: it may need confirmation`; it does not say that the check refused.

Running, for a `ConfirmWhen` command: expand, rewrite, authorize (127), refuse a computed option (125, F65, judged on the words before `rewrite`), bind, refuse an unannounced prompt (125), run.

## Open tensions

None.

## Open items

- O6. Closed on 2026-12-26: `build()` fails for an interactive option inside an `@ArgGroup` (D30).
- O7. How the host's Spring commands get their services with a no-argument constructor (D31). The host migration settles it; it could block the host's first step even with 0.2.0.
- O8. The spec's own 0.1.0 comparison in "Rules that must survive" now has these exceptions besides early errors: aliases work (F58), registration errors surface in `build()` (F57), interactive options do not read stdin (D30). All go in `CHANGELOG.md`.
- O9. `each` is the one built-in that cannot be renamed (F86), which narrows part 2 of the spec. Closed on 2026-12-26 by D32.

## UNVERIFIED

- U7. The host's figures (71 commands, 25,000 lines, 134 confirmation places in 41 commands) and that part 1 covers every spelling it parses today. That code is not in this repository; the owner settles it by running the host's own tests on a 0.2.0 snapshot.
- U8. That a servlet container delivers a failed write as an `IOException` soon enough for cancel-on-disconnect. The mount test uses the JDK server only; the host checks its own container.
- U9. That none of the host's aliases or command names clash with a built-in other than `group` (F58). `build()` answers it on first try.
