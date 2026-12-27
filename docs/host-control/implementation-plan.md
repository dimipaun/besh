# Host control: implementation plan

This plan builds [`spec.md`](spec.md) as amended by [`reconciliation.md`](reconciliation.md), for release 0.2.0.

## Status

**The owner approved every task on 2026-12-26.** Nothing was implemented at that point. The release itself stays with the owner (T40). The answers that shaped it: D24 (five modules), D25 (early errors for every command), D26 (`Detach` in besh), D27 (stand-in `0`), D28 (argument check before binding; amended the same day after the review of T34: a refused `ConfirmWhen` command still gets an item), D29 (no loose option names), D30 (no stdin options), D31 (no instance factory), D32 (`each` cannot be renamed).

## Conventions every part follows

- **Layout and style** as in the first plan ([conventions](../server-side-shell/implementation-plan.md#conventions-every-part-follows)): modules `core` and `http`, JUnit 5 with AssertJ in the mirrored test package, Javadoc on every public type. `CORE` below is `core/src/main/java/io/github/dimipaun/besh`, `CTEST` is `core/src/test/java/io/github/dimipaun/besh`, `HTTP` is `http/src/main/java/io/github/dimipaun/besh/http`, `HTEST` is `http/src/test/java/io/github/dimipaun/besh/http`.
- **Always:** run the task's command and then `./gradlew build` before the commit; keep every 0.1.0 public signature (A8).
- **Ask first:** a new dependency, a change to a workflow file, a public API change this plan does not name.
- **Never:** delete or weaken an existing test to make it pass, except the assertions a task names; put a secret-shaped literal in a test (reuse `Demo.KEY` and `Demo.TOKEN`); push a tag.
- **Documents:** a `java` block in `README.md`, `embedding.md` or `agents.md` must be a snippet of `DocSnippetsTest`, and a backticked name in section 9 of `agents.md` must exist in `protocol.md`.

## Global constraints

- Unknown and denied commands stay indistinguishable (F50), and no hook runs for a command denied by name.
- `mayRun(user, command, args)`, the audit entry, `Context.rawArgs()` and the binder get the same rewritten list.
- Built-ins ignore the `ParsePolicy`. The pins (F55) apply to every command.
- With no new setting used, behaviour is that of 0.1.0 except: early argument errors, aliases, registration errors from `build()`, interactive options (O8).
- Exit status 125 for a refused confirmation. The texts: `needs confirmation`; `an argument computed while running must not start with '-'`; `<command>: arguments are computed while running; it may need confirmation`; `<command>: it may need confirmation` (its arguments were refused at planning, D28 as amended); `planning exceeds the time limit`. Placeholder `<computed>`, then `0`.

**Review focus**, with the task that pins each: a described error that leaks through a built-in (T29); an authorizer that sees the list before `rewrite` (T31); an option hidden in glued text (T35); a prompt shown at planning but a different command at run time (T35); an interrupt that reaches the next request of a pooled thread (T41, T32); a foreground token used to detach (T38).

## Slices

1. **The host's first step** (`parse-policy`, `builtin-rename`, `mount`): C2, T28, T29, T30, T31, T41, T32, I2. Useful alone; it could be a release.
2. **Confirmation by option** (`confirm-when`): C3, T33, T34, T35, I3, T36.
3. **Background runs** (`detach`): T37, T38, T39.
4. **Release preparation**: T40.

## Slice 1

### C2: the registry seam (contract)
- Module: `parse-policy`, `builtin-rename`, `confirm-when`.
- Acceptance: `CommandRegistry` has the four default methods below, with Javadoc that states what each side may rely on; the defaults change nothing, so the full build passes with no other edit. The Javadoc is the contract document, and the defaults stand in for stubs.
- Files: `CORE/api/CommandRegistry.java`, `CTEST/api/CommandRegistryDefaultsTest.java` (new).
- Reuses: default methods as in `Context.charge`.
- Interfaces, produced:
  - `find(name)`: its Javadoc now says it also accepts an alias and returns the info with the canonical name.
  - `List<Object> rewrite(String name, List<Object> args)`: default returns `args`. Throws a `RuntimeException` when the host's rewrite failed.
  - `String explain(String name, RuntimeException error)`: the text that may be shown for an error `rewrite` or `instantiate` threw; default `invalid arguments`. Never throws.
  - `String builtin(String original)`: the current name of a built-in; default returns `original`.
  - `boolean confirmsWhen(String name)`: whether the class implements `ConfirmWhen`; default false.
  - `name` is canonical in `rewrite`, `explain`, `confirmsWhen` and `instantiate`.
- Tests: the four defaults on an anonymous registry.
- Command: `./gradlew :core:test --tests '*CommandRegistryDefaultsTest'`
- Red step: the test does not compile before the methods exist.
- Depends on: none.
- Commit: `feat(core): the registry seam for parse policy, renames and ConfirmWhen (C2)`
- Reviewer tier: opus with a mandatory independent review (an authorization boundary is written against it).

### T28: names are resolved in `build()`
- Module: `builtin-rename`, `parse-policy`.
- Acceptance: `renameBuiltin("group", "group-by").command(HostGroup.class)` builds in either order, and `find` returns the host's `group` and the built-in as `group-by`. These fail `build()` with a message naming both sides: a name or alias that equals any other name or alias (a clash with a built-in also mentions `renameBuiltin`), renaming something that is not a built-in, renaming the same built-in twice, renaming to a taken name, renaming `each` (its block syntax is tied to the name, F86). `find(alias)` returns the canonical info; `commands()` lists canonical names only. A renamed built-in's errors start with its new name. `builtin("t2r")` follows a rename.
- Files: `CORE/ShellBuilder.java`, `CORE/engine/registry/DefaultCommandRegistry.java`, `CORE/engine/registry/RenamedCommand.java` (new), `CTEST/engine/registry/RegistryTest.java`, `CTEST/ShellBuilderTest.java` (new).
- Reuses: `DefaultCommandRegistry.registerAll` (validate all, then register), `PicocliAdapter.describe`.
- Interfaces: produces `ShellBuilder.renameBuiltin(String from, String to)`, and on `DefaultCommandRegistry` alias lookup in `find` and `public String builtin(String original)`, with C2's signature but without `@Override`, so this task does not wait for C2. The builder collects classes in call order and builds a fresh registry in each `build()`, built-ins first with their final names (F57). `RenamedCommand` wraps `run` and replaces a leading `<old>: ` in `Output.err` (F61). The existing `register` methods and `withServiceLoader` stay.
- Tests: each clause above; a second `build()` from one builder works.
- Command: `./gradlew :core:test --tests '*RegistryTest' --tests '*ShellBuilderTest'`
- Red step: `ShellBuilderTest` fails with "command 'group' is already registered".
- Depends on: none.
- Commit: `feat(core): rename a built-in, and resolve names and aliases in build() (T28)`
- Reviewer tier: standard.

### T29: the parse policy in the binder
- Module: `parse-policy`.
- Acceptance: with a policy, `-t info`, a repeated `--name` and a rewritten `-dry-run` bind for a host command and still fail for a built-in. A policy that turns on `@file` expansion or any of the four name switches, turns on `trimQuotes` or changes the end-of-options delimiter has no effect, on subcommands too. An interactive option without a value is a bind error, so is a missing interactive positional of default arity, and stdin is never read; one inside an `@ArgGroup` fails `build()` with its name. `rewrite` that throws or returns null throws from the registry; untouched values, a `Block` included, come back as the same objects. `explain` returns the text of `describe`; null, a throw, a built-in or any error that is not a picocli `ParameterException` gives `invalid arguments`. `configure` that throws fails `build()`. `CommandInfo` lists the configured parser's options and values.
- Files: `CORE/spi/ParsePolicy.java` (new), `CORE/engine/registry/PicocliAdapter.java`, `CORE/engine/registry/DefaultCommandRegistry.java`, `CORE/ShellBuilder.java`, `CTEST/engine/registry/PicocliAdapterTest.java`, `CTEST/engine/registry/ParsePolicyTest.java` (new).
- Reuses: `PicocliAdapter.commandLine` as the one place that builds a parser; `PicocliAdapter.bind`, which already keeps the picocli error as the cause, where `explain` finds it.
- Interfaces: produces `ParsePolicy` as in the spec (its Javadoc says null is allowed from `describe`, that `rewrite` may run several times, also on placeholder text, must depend only on its inputs and must neither turn an argument without a leading `-` into an option nor drop a literal `--` (F65); that `configure` runs in `build()` and again for every bind, possibly on several threads, where a throw gives `invalid arguments`; and which switches are pinned), `ShellBuilder.parsePolicy(ParsePolicy)`, and on `DefaultCommandRegistry` the public methods `rewrite` and `explain`, with C2's signatures but without `@Override`. The `CommandSpec` that `rewrite` gets comes from a parser `commandLine` built for that call, configured and pinned, never a shared one. Order in `commandLine`: `configure` (host commands only), then the pins: `setExpandAtFiles(false)`, `setAbbreviatedOptionsAllowed(false)`, `setAbbreviatedSubcommandsAllowed(false)`, `setOptionsCaseInsensitive(false)`, `setSubcommandsCaseInsensitive(false)`, `setTrimQuotes(false)`, `setEndOfOptionsDelimiter("--")`. Then every interactive option and positional is replaced: removed first from the command and all its subcommands, then added back once where it was declared (an inherited one at the top), as a copy built with `interactive(false)`; an option's copy also gets `arity("1")`, and a positional whose arity is 0 gets `arity("1")` and `required(true)`.
- Tests: each clause; an interactive option with `scope = INHERIT` on a command with a subcommand; stdin is a stream that fails the test when read.
- Command: `./gradlew :core:test --tests '*ParsePolicyTest' --tests '*PicocliAdapterTest'`
- Red step: `-t info` does not bind.
- Depends on: T28 (both write the registry and the builder).
- Commit: `feat(core): a host parse policy, with the unsafe parser switches pinned (T29)`
- Reviewer tier: opus with a mandatory independent review.

### T30: canonical names in the planner and in completion
- Module: `parse-policy`, `builtin-rename`.
- Acceptance: with a registry whose `find("pb")` returns `probe`, the authorizer is asked about `probe` only, a denied `pb` is reported as `pb`, and a confirm item and the kind-check errors name `probe`. The converter hint uses `builtin("t2r")` and checks that name with the authorizer. Completion offers no alias, and offers the options of `probe` after `pb`.
- Files: `CORE/engine/plan/Planner.java`, `CORE/complete/DefaultCompleter.java`, `CTEST/engine/plan/PlanTimeAuthorizationTest.java`, `CTEST/engine/plan/ConverterHintTest.java`, `CTEST/complete/CompleterTest.java`.
- Reuses: the one-lookup-per-name map in `Planner.plan`.
- Interfaces: consumes C2 (`find` with an alias, `builtin`). Produces nothing new.
- Tests: each clause, with fake registries.
- Command: `./gradlew :core:test --tests '*PlanTimeAuthorizationTest' --tests '*ConverterHintTest' --tests '*CompleterTest'`
- Red step: the authorizer records `pb`.
- Depends on: C2.
- Commit: `feat(core): authorize and complete by canonical name (T30)`
- Reviewer tier: opus with a mandatory independent review.

### T31: rewrite before the run-time check
- Module: `parse-policy`.
- Acceptance: `Run.pipeline` works in the order expand, find, rewrite, authorize, bind. The authorizer, `CommandEntry`, `rawArgs()` and `instantiate` receive the same rewritten list and the canonical name. A failing rewrite asks nobody. A rewrite or binder error is shown as `line:column: command: ` plus `explain`'s text, never the exception's own message. An unknown command still asks the authorizer and looks like a denied one, and the denial shows the name as typed.
- Files: `CORE/engine/interp/Run.java`, `CTEST/engine/interp/RuntimeAuthorizationTest.java`, `CTEST/engine/interp/RewriteOrderTest.java` (new).
- Reuses: `Kit` for the interpreter tests; the existing `ScriptError` for invalid arguments.
- Interfaces: consumes C2 (`find`, `rewrite`, `explain`).
- Tests: an authorizer that refuses `--new` also refuses `--old`; the audit entry shows `--new`; the leak test in `RuntimeAuthorizationTest` still passes.
- Command: `./gradlew :core:test --tests '*RewriteOrderTest' --tests '*RuntimeAuthorizationTest'`
- Red step: the authorizer sees `--old`.
- Depends on: C2.
- Commit: `feat(core): rewrite arguments before the run-time authorizer check (T31)`
- Reviewer tier: opus with a mandatory independent review.

### T41: a sink cancels a silent run
- Module: `mount`.
- Acceptance: when a ping cannot be written, a silent run stops within a second and the thread that called `run` is never interrupted by besh. When the host interrupts that thread, the run stops and the flag is set after `run` returns, also when a ping fails afterwards and the command ignores interruption. A failed write by a stage and the output limit behave as today: they do not make `cancelled()` true. A sink that does not override `cancelled()` behaves as in 0.1.0.
- Files: `CORE/api/ResultSink.java`, `CORE/Shell.java`, `HTTP/wire/EventSink.java`, `HTTP/protocol/request/SinkAdapter.java`, `HTTP/protocol/response/NdjsonEventWriter.java`, `HTTP/Besh.java`, `CTEST/e2e/FacadeSeamsTest.java`, `HTEST/protocol/response/PingTest.java`, `HTEST/BeshTest.java`, `docs/api.md`. More than five, because the signal passes through every one of them.
- Reuses: the wait loop and the `cancelled` flag of `Shell.onEngine`; `NdjsonEventWriter.tick`.
- Interfaces: produces `default boolean cancelled()` on `ResultSink` (false; may be called from any thread, must not block; a throw counts as true) and `default boolean abandoned()` on `EventSink` (false). `NdjsonEventWriter.abandoned()` is true once a ping's own write failed; `SinkAdapter.cancelled()` returns it; `Shell`'s `OnceEnd` forwards it. `onEngine` waits in steps of 100 ms and, the first time the sink says so, sets `cancelled` and interrupts the engine thread. `Besh` drops its `onCancel` listener.
- Tests: each clause.
- Command: `./gradlew :core:test --tests '*FacadeSeamsTest' :http:test --tests '*PingTest' --tests '*BeshTest'`
- Red step: a sink whose `cancelled()` is true does not stop a sleeping command.
- Depends on: none.
- Commit: `feat: a sink can cancel a silent run, so besh never interrupts the caller (T41)`
- Reviewer tier: opus with a mandatory independent review (cancellation and thread reuse).

### T32: `Besh.handler()`
- Module: `mount`.
- Acceptance: `handler()` returns the handler `start()` would serve, without opening a port, and throws without an authenticator. `handler()` twice, or `handler()` and `start()` on one `Besh`, throws `IllegalStateException`. `close()` stops the scheduler in every case; afterwards a request gets a 500 and runs nothing. All fixtures pass through `handler()` in a second JDK server with a fixed thread pool. After a request that a failed ping cancelled, the pool thread is not interrupted; a thread the host interrupted stays interrupted, also when a ping fails afterwards.
- Files: `HTTP/Besh.java`, `HTEST/BeshTest.java`, `HTEST/demo/Demo.java`, `HTEST/e2e/FixtureReplayTest.java`, `docs/embedding.md`.
- Reuses: the sink factory inside `Besh.start`, moved into one private method both use; `ProtocolHandler.headers`; `FixtureReplayTest.replay`, run once per server kind.
- Interfaces: produces `Besh.handler()` returning `ProtocolHandler`. Interrupts: T41 already removed besh's own.
- Documents: a "Mounting in an existing server" section: the servlet steps in an untagged code fence (F83), flush after each event, headers through `ProtocolHandler.headers`, let a write failure throw, `handle` holds its thread for the whole run, staging is not mounted (F82).
- Tests: each clause above.
- Command: `./gradlew :http:test --tests '*BeshTest' --tests '*FixtureReplayTest' --tests '*DocSnippetsTest'`
- Red step: the replay against the second server does not compile without `handler()`.
- Depends on: T41 (both write `Besh.java`; the interrupt clauses need its behaviour).
- Commit: `feat(http): mount besh in an existing server with Besh.handler() (T32)`
- Reviewer tier: opus with a mandatory independent review (cancellation and thread reuse).

### I2: slice 1 end to end (integration)
- Module: `parse-policy`, `builtin-rename`.
- Acceptance: the spec's acceptance tests 1 to 4 pass through `Shell`, and the documents describe slice 1. C2 left no stub to delete.
- Files: `CTEST/e2e/ParsePolicyE2ETest.java` (new), `CTEST/e2e/RenameBuiltinE2ETest.java` (new), `docs/api.md`, `docs/embedding.md`, `docs/agents.md`, `HTEST/docs/DocSnippetsTest.java`, `CHANGELOG.md` (new). Seven files, because a documented snippet and its test cannot land apart.
- Reuses: `CTEST/e2e/E2e.java` (builder, `Sink`, `Audit`).
- Interfaces: consumes T28 to T31.
- Documents: `parsePolicy`, `renameBuiltin` with the F63 warning and the `each` exception, aliases, a compiled example policy. `CHANGELOG.md` starts with 0.2.0 and the F57, F58 and D30 notes.
- Tests: every row of the part 1 table with and without a policy, where a row that fails asserts only the error text and a non-zero status, never `Ready` or status 1, because I3 moves that error to planning; `--old` to `--new` with authorizer and audit; the `@file` pin; a host `group` and `group-by` in one pipeline; the renamed hint.
- Command: `./gradlew :core:test --tests '*ParsePolicyE2ETest' --tests '*RenameBuiltinE2ETest' :http:test --tests '*DocSnippetsTest'`
- Red step: a row of the table fails if any of T28 to T31 is reverted; show one.
- Depends on: T28, T29, T30, T31 (it proves their wiring, and C2 arrives with them); T32 (both write `embedding.md`).
- Commit: `test(core): parse policy, aliases and renames end to end, with documents (I2)`
- Reviewer tier: standard.

## Slice 2

### C3: the planning seam (contract)
- Module: `confirm-when`.
- Acceptance: the types below exist with Javadoc, and that of `ConfirmWhen` says that option names without a leading `-` are not guarded (F65); the full build passes with no other edit. The Javadoc is the contract document; there is no stub, the tests of T34 and T35 use fakes.
- Files: `CORE/api/ConfirmWhen.java` (new), `CORE/engine/plan/PlanArguments.java` (new), `CORE/engine/plan/Plan.java`, `CTEST/engine/plan/PlanOkTest.java` (new).
- Reuses: `Plan.Ok`'s copying constructor.
- Interfaces, produced:
  - `ConfirmWhen.confirmPrompt()` returning `Optional<String>`, as in the spec.
  - `interface PlanArguments`:
    - `Optional<List<Object>> known(Node.Command c)`: the expanded arguments; empty when any is computed or its expansion fails.
    - `Optional<List<Object>> standIn(Node.Command c, String text)`: the same with each computed part replaced by `text`, literal text kept (F64), a spread giving one value; empty when a known part fails to expand.
    - `List<Node.Word> computed(Node.Command c)`: the argument words that hold a computed part.
    - `boolean expired()`: planning must stop (F70).
  - `Plan.Ok(List<Item> confirmations, Set<Position> asked, Set<Position> computed)`: `asked` holds the position of every command with an item, `computed` the position of every computed argument word of a `ConfirmWhen` command. The one-argument constructor stays, with empty sets.
- Tests: the one-argument constructor gives empty sets; the sets are copies.
- Command: `./gradlew :core:test --tests '*PlanOkTest'`
- Red step: the test does not compile before the change.
- Depends on: none.
- Commit: `feat(core): the planning seam for known and computed arguments (C3)`
- Reviewer tier: opus with a mandatory independent review.

### T33: known and computed arguments
- Module: `confirm-when`.
- Acceptance: literals, quoted text, record and list literals of those, blocks, and request variables the script never binds are known. Computed: `$(...)`, a bound name, `$?`, any variable inside a block, a spread, `@path`, and under `nounset` a missing request variable (F68). A variable is judged by its root name: `$x.f`, `${x}` and `${x.f}` are all `x`, and `${?}` is `$?`. When the request's variables do not fit the budget, `known` and `standIn` return empty and the run reports it as today. For every known argument `known` gives what the run gives. `standIn` turns `--company=$x`, and the double-quoted `"--company=$x"`, into `--company=<computed>`. `expired()` is true past the deadline or once cancelled. No staged object is created and no budget stays charged.
- Files: `CORE/engine/interp/ArgumentPlans.java` (new), `CTEST/engine/interp/ArgumentPlansTest.java` (new).
- Reuses: `Expander` through a scratch `Session`, `Store` and `Run` (F69).
- Interfaces: produces the class `ArgumentPlans` with the static factory `of(Interpreter interpreter, Interpreter.Request request, Set<String> bound, Set<Position> inBlocks)` and the four public methods of C3's `PlanArguments`, same names and signatures; I3 adds `implements`. `inBlocks` holds the positions of the commands inside blocks. The deadline and the cancel flag are the request's.
- Tests: a table of words with the expected class and values; the same words run through `Kit` give equal values.
- Command: `./gradlew :core:test --tests '*ArgumentPlansTest'`
- Red step: the table test does not compile without the class.
- Depends on: none.
- Commit: `feat(core): tell known arguments from computed ones at planning (T33)`
- Reviewer tier: opus with a mandatory independent review (it decides which words the F65 guard checks).

### T34: early binding and the items it issues
- Module: `confirm-when`.
- Acceptance: the "Planning" list in [`reconciliation.md`](reconciliation.md#what-the-amended-rules-add-up-to-confirm-when) holds, step by step. Bind errors come after the 403 and the pipeline checks. The message of a rewrite or bind error is `<command>: ` plus `explain`'s text. `Plan.Ok` carries `asked` and `computed`. When a `ConfirmWhen` command's arguments cannot be expanded (`known` is empty although `computed` names no word, or `standIn` is empty), it gets the generic item and `computed` also lists every word with a part that is not literal, inside double quotes too, but never a word of literal text only. Once the prompts pass `maxOutputBytes` in total, further items use the generic text (F70), but the item of a refused command keeps `<command>: it may need confirmation`. When `expired()` is true, planning returns `Invalid("planning exceeds the time limit")` at the command it reached.
- Files: `CORE/engine/plan/Planner.java`, `CTEST/engine/plan/EarlyBindingTest.java` (new), `CTEST/engine/plan/ConfirmItemTest.java`.
- Reuses: the confirm loop at the end of `Planner.plan`.
- Interfaces: consumes C3, and C2 (`rewrite`, `explain`, `confirmsWhen`). Produces `Planner.plan(String user, Node.Script script, PlanArguments args)`; the two-argument `plan` stays and does no early binding.
- Tests: a fake `PlanArguments` and a fake registry for each step: the D28 refusal binds nothing but gives a `ConfirmWhen` command an item, with its position in `asked`; a read with an integer option and a computed value gives no item; the destructive form gives the generic one; an enum gives the generic one; `confirmPrompt` that throws gives the generic one; a fake whose `standIn` is empty gives the generic one and lists every word that is not all literal; `@Confirm` alone and both together; many commands whose prompt echoes a large variable.
- Command: `./gradlew :core:test --tests '*EarlyBindingTest' --tests '*ConfirmItemTest'`
- Red step: a `ConfirmWhen` command yields no item.
- Depends on: C3 (interface); T30 (both write `Planner.java`; C2's methods arrive with it).
- Commit: `feat(core): bind known arguments at planning and issue ConfirmWhen items (T34)`
- Reviewer tier: opus with a mandatory independent review (a write guard).

### T35: the run-time guard
- Module: `confirm-when`.
- Acceptance: for a `ConfirmWhen` command, in this order: a run-time denial is still 127; a computed word that breaks the F65 rule is refused with 125 before anything is bound; a bind error is reported as today; a prompt (or a throw, or null) at a position not in `asked` is refused with 125. A refused command never reaches `run`, opens no redirect, and writes no command audit entry; the loop goes on unless `errexit` is set. A request built without the two sets refuses every prompt.
- Files: `CORE/engine/interp/Run.java`, `CORE/engine/interp/Expander.java`, `CORE/engine/interp/Interpreter.java`, `CTEST/engine/interp/ConfirmGuardTest.java` (new).
- Reuses: the `EXIT_NOT_AVAILABLE` path in `Run.pipeline`; `Expander.text` for the text to check: each word's own expansion, before `rewrite`. `Expander.words` returns one flat list, so it gains a variant that also says which word each value came from. Each word is expanded exactly once (a second time would run its `$(...)` twice), and the total size bound stays.
- Interfaces: consumes C3 (`ConfirmWhen`, checked on the bound instance, and the meaning of the two sets). Produces `Interpreter.Request` with two more components, `Set<Position> asked` and `Set<Position> computed`; the six-argument constructor stays and passes empty sets.
- Tests: `--remove$x`, `-$x`, `-i$x`, `$x`, `...$l`, the number `-5`, `$x=$req` with `x=--force`, each refused; a `$(...)` argument runs once; `--company=$x` and `"--company=$x"` with a value starting with `-` allowed; a word after a literal `--` allowed; a request variable that holds an option allowed.
- Command: `./gradlew :core:test --tests '*ConfirmGuardTest'`
- Red step: `cmd $x` with `--remove` reaches `run`.
- Depends on: C3 (interface); T31 (both write `Run.java`).
- Commit: `feat(core): refuse an unconfirmed or smuggled option at run time (T35)`
- Reviewer tier: opus with a mandatory independent review (a write guard).

### I3: slice 2 end to end (integration)
- Module: `confirm-when`.
- Acceptance: the spec's acceptance tests 5 to 8 pass through `Shell`. `prepare` and `run` build the `PlanArguments` and pass the plan's two sets to the interpreter; interrupting the caller of `prepare` stops planning. A missing variable under `nounset` is still a 428 item and not an error. C3 left no stub to delete.
- Files: `CORE/Shell.java`, `CORE/Needs.java`, `CORE/engine/registry/DefaultCommandRegistry.java` (`confirmsWhen`, and `@Override` on `builtin`, `rewrite` and `explain`), `CORE/engine/interp/ArgumentPlans.java` (`implements PlanArguments`), `CTEST/e2e/ConfirmWhenE2ETest.java` (new), and any existing test under `CTEST/e2e` that relied on a late argument error, each named in the pull request.
- Reuses: `Needs.of`, extended with the positions of commands inside blocks; its `bound` set becomes readable.
- Interfaces: consumes T33 (`ArgumentPlans.of`), T34 (`Planner.plan` with three arguments), T35 (`Interpreter.Request` with the two sets).
- Tests: acceptance 5, 6, 7 and 8; `if false; then cmd --bogus; fi` is refused; the `nounset` case; a long planning run stops at the limit.
- Command: `./gradlew :core:test --tests '*ConfirmWhenE2ETest' --tests 'io.github.dimipaun.besh.e2e.*'`
- Red step: `cmd --remove x` runs without a confirmation.
- Depends on: T33, T34, T35 (it joins them, and C3 arrives with them); T29 (the real binder; both write `DefaultCommandRegistry.java`); T37 (both write `Shell.java` and `Needs.java`).
- Commit: `feat(core): option-dependent confirmation and early argument errors (I3)`
- Reviewer tier: opus with a mandatory independent review.

### T36: the confirmation fixture and documents
- Module: `confirm-when`.
- Acceptance: fixture `18-confirm-option` shows a read with no 428, the 428 for the destructive form, the confirmed run, and the 400 for a bad option at its position; it passes through both servers. The documents say when the argument check runs (F76), list status 125, the early errors and the time limit, and no text says "at run time only" any more. The "Option-like variable values" paragraph of `embedding.md` and the `mayRun(user, command, args)` item of `agents.md` say that a computed option is refused for a `ConfirmWhen` command.
- Files: `docs/protocol/fixtures/18-confirm-option.txt` (new), `HTEST/demo/Demo.java`, `HTEST/wire/FixtureFormatTest.java`, `HTEST/e2e/FixtureReplayTest.java`, `HTEST/e2e/NodeClientE2ETest.java`, `docs/protocol.md`, `docs/api.md`, `docs/embedding.md`, `docs/agents.md`, `HTEST/docs/DocSnippetsTest.java`, `CORE/spi/Authorizer.java`, `CORE/security/AllowListAuthorizer.java`, `CHANGELOG.md`. The Node client does not replay the new fixture; the comment in `NodeClientE2ETest` that counts them says so. More than five: the fixture count and names appear in three tests and the protocol text, so they cannot land apart, and the rest are one-paragraph edits (Javadoc only in the two `CORE` files).
- Reuses: `Demo.Purge` as the pattern for a `company` command with `--info` and `--remove`.
- Interfaces: consumes I3.
- Tests: the replay, the format test, the snippets.
- Command: `./gradlew :http:test --tests '*Fixture*' --tests '*DocSnippetsTest' --tests '*NodeClientE2ETest'`
- Red step: the format test fails on the unknown fixture name.
- Depends on: I3 (behaviour the fixture shows); I2 (the same documents); T32 (`Demo.java`, `FixtureReplayTest.java`).
- Commit: `docs(protocol): option-dependent confirmation, with a fixture (T36)`
- Reviewer tier: standard.

## Slice 3

### T37: planning a detached request
- Module: `detach`.
- Acceptance: `prepare` with the flag `detach` answers `Invalid("a detached script cannot use @path", ...)` at the first `@path` in script order, input or output, inside blocks too, after denials and plan errors and before any missing item. When it answers `Ready`, it writes one request audit entry with status 0; without the flag `Ready` still writes none. `run` ignores the flag.
- Files: `CORE/api/ShellService.java`, `CORE/Shell.java`, `CORE/Needs.java`, `CTEST/e2e/DetachPlanTest.java` (new).
- Reuses: `Needs.walk`, which already visits every `PathRef` except a `> @path` target; `Shell.audit`.
- Interfaces: produces the constant `ShellService.DETACH` = `"detach"`, documented in `prepare`'s `flags`.
- Tests: each clause.
- Command: `./gradlew :core:test --tests '*DetachPlanTest'`
- Red step: `echo x > @./f` with the flag is `Ready`.
- Depends on: T41 (both write `Shell.java`).
- Commit: `feat(core): plan a detached script (T37)`
- Reviewer tier: standard.

### T38: the `Detach` header
- Module: `detach`.
- Acceptance: `Detach: true` goes through every step of a normal request up to confirmation, then calls `Detacher.detach(user, script, vars, flags)` once, with the client's own flags, and answers 200 with `{"type":"detached","id":...}` and `end` with status 0 and the request's variables. 400 with `where` = `header`: any other value, a second `Detach`, `Detach` with `Complete` or `Render`, or no `Detacher`. A token minted without `Detach` is ignored with it, and the reverse. The sink is opened before `detach` is called, and nothing is sent until it returned: when the sink cannot be opened, as after `close()`, the answer is a 500 and `detach` is never called. A `Detacher` that throws or returns null or an empty id gives a 500; if a ping already started the 200, it is reported as the handler reports any failure after the start. The concurrency permit is released as today, when the request ends, right after the two events; the job does not hold it.
- Files: `CORE/spi/Detacher.java` (new), `HTTP/protocol/request/HeaderParser.java`, `HTTP/protocol/request/DefaultProtocolHandler.java`, `HTTP/wire/ScriptRequest.java`, `HTTP/wire/Event.java`, `HTTP/protocol/response/NdjsonEventWriter.java`, `HTEST/protocol/request/DetachTest.java` (new), `HTEST/protocol/request/Harness.java` (a constructor that takes a `Detacher`), `HTEST/protocol/request/RequestFixturesTest.java`. `Event` is sealed, so its two exhaustive `switch`es must change with it.
- Reuses: `Refusal.headerAt`, `HeaderParser.once`, `Lazy` and `open` in the handler; `FakeShellService` and `Harness` in the tests.
- Interfaces: consumes `ShellService.DETACH` (T37). Produces `Detacher` as in the spec, with the F80 and F85 warnings; `Event.Detached(String id)`; `ScriptRequest` with an eighth component `boolean detach`, the seven-argument constructor kept; a `DefaultProtocolHandler` constructor that takes the six existing arguments and a nullable `Detacher`. The handler adds `DETACH` to the flags it passes to `tokens.verify`, `prepare` and `tokens.mint` (F78).
- Tests: each clause; a sink factory that throws; two detached requests in a row with a limit of one concurrent request.
- Command: `./gradlew :http:test --tests '*DetachTest' --tests '*HeaderParserTest' --tests '*RequestFixturesTest' --tests '*NdjsonEventWriterTest'`
- Red step: `Detach: true` is a 400 "unknown header".
- Depends on: T37 (the constant and the refusal).
- Commit: `feat(http): hand a checked script to the host with Detach (T38)`
- Reviewer tier: opus with a mandatory independent review (the confirmation token).

### T39: `Besh.detacher`, the fixture and the documents
- Module: `detach`.
- Acceptance: `Besh.detacher(Detacher)` reaches both `start()` and `handler()`. The spec's acceptance test 9 passes over HTTP. Fixture `19-detach` shows the 428, the confirmed detach and the 400 for an `@path`, and passes through both servers. `embedding.md` covers two shells with different limits, cancelling by interrupting the thread that called `run`, commands that ignore interruption, and F85: the job's shell needs the same commands, policy and authorizer.
- Files: `HTTP/Besh.java`, `HTEST/BeshTest.java`, `HTEST/demo/Demo.java`, `docs/protocol/fixtures/19-detach.txt` (new), `HTEST/wire/FixtureFormatTest.java`, `HTEST/e2e/FixtureReplayTest.java`, `HTEST/e2e/NodeClientE2ETest.java`, `docs/protocol.md`, `docs/api.md`, `docs/embedding.md`, `docs/agents.md`, `HTEST/docs/DocSnippetsTest.java`, `CHANGELOG.md`. More than five, and no Node replay, as in T36.
- Reuses: the `Besh.options` setter; a fixed id in `Demo`'s detacher, so the fixture needs no new placeholder.
- Interfaces: consumes T38.
- Tests: acceptance 9 in `BeshTest`; the replay; the format test, whose header list gains `Detach`.
- Command: `./gradlew :http:test --tests '*BeshTest' --tests '*Fixture*' --tests '*DocSnippetsTest' --tests '*NodeClientE2ETest'`
- Red step: the replay of `19-detach` gets a 400.
- Depends on: T38 (behaviour); T32 (`Besh.java`); T36 (the same fixtures, tests and documents).
- Commit: `feat(http): Besh.detacher, with a fixture and documents (T39)`
- Reviewer tier: standard.

## Slice 4

### T40: release preparation
- Module: all.
- Acceptance: `agents.md` names version 0.2.0 in its coordinates and no longer calls 0.1.0 the coming release; `CHANGELOG.md` has every item of O8 and the early errors of D25, in one 0.2.0 section; `RELEASING.md` tells the owner to put that section in the GitHub release.
- Files: `docs/agents.md`, `CHANGELOG.md`, `RELEASING.md`.
- Reuses: none; a documents task.
- Interfaces: none.
- Tests: `DocSnippetsTest`.
- Command: `./gradlew :http:test --tests '*DocSnippetsTest' && ! grep -n '0\.1\.0' docs/agents.md`
- Red step: the `grep` finds 0.1.0.
- Depends on: I2, T36, T39 (the notes describe what they shipped).
- Commit: `docs: prepare the 0.2.0 release notes and coordinates (T40)`
- Reviewer tier: standard.
- Owner-run: the release itself, as `RELEASING.md` says, then `gh release edit v0.2.0 --notes-file <file with the 0.2.0 section>`. No agent performs any step of it.

## Parallel execution

| Level | Tasks |
| --- | --- |
| 0 | C2, C3, T28, T33, T41 |
| 1 | T29, T30, T31, T32, T37 |
| 2 | T34, T35, T38, I2 |
| 3 | I3 |
| 4 | T36 |
| 5 | T39 |
| 6 | T40 |

Critical path by task count (7): C2, T30, T34, I3, T36, T39, T40. By weight (9.5) it is T28, T29, I3, T36, T39, T40. The tail is sequential because T36 and T39 both rewrite the fixture tests and the documents.

The decoupling pass is on (`planning.decoupling`, the default). What `fugaro plan graph` reports: 4 edges broken, 4 tasks added, weight 10.5 before and 9.5 after, 7 tasks deep both ways.

Its estimate line, as printed on 2026-12-26:

`ready in 255–831 min, no history yet for 2 tasks (18 tasks; tiers for 16, seeds for 2; from the cached history of 2026-12-26 20:15 UTC)`

It is informational and reserves no budget.

### Edges broken by a contract

| Edge | Contract | Integration | Why |
| --- | --- | --- | --- |
| T30 needs T28 | C2 | I2 | The planner needs `find` and `builtin` as signatures; its tests use fake registries |
| T31 needs T29 | C2 | I2 | The run needs `rewrite` and `explain` as signatures, not picocli |
| T34 needs T33 | C3 | I3 | The planner needs the four `PlanArguments` methods; a fake gives them |
| T35 needs T34 | C3 | I3 | The guard needs what the two position sets mean, not how they are filled |

T34 also uses C2's signatures instead of waiting for T29; it reaches C2 through T30, so the graph records no separate break.

### Edges kept

- **One file:** T29 after T28 (registry and builder), T32 after T41 (`Besh.java`), T37 after T41 (`Shell.java`), T34 after T30 (`Planner.java`), T35 after T31 (`Run.java`), I3 after T37 (`Shell.java`, `Needs.java`), T36 after I2 and T32, T39 after T32 and T36, I2 after T32 (`embedding.md`). A contract cannot give two tasks one file.
- **Behaviour:** I3 after T29 (the acceptance tests need the real binder), T36 after I3 and T39 after T38 (a fixture shows what the server does), T40 after the last documents.
- **T38 after T37:** it needs only a constant and one refusal, so a contract would work, but the pair is off the critical path and two more tasks would gain nothing.

### Shared files

| File | Writers, by level |
| --- | --- |
| `ShellBuilder.java` | T28 (0), T29 (1) |
| `DefaultCommandRegistry.java` | T28 (0), T29 (1), I3 (3) |
| `ArgumentPlans.java` | T33 (0), I3 (3) |
| `Planner.java` | T30 (1), T34 (2) |
| `Run.java` | T31 (1), T35 (2) |
| `Shell.java` | T41 (0), T37 (1), I3 (3) |
| `Needs.java` | T37 (1), I3 (3) |
| `NdjsonEventWriter.java` | T41 (0), T38 (2) |
| `Besh.java`, `BeshTest.java` | T41 (0), T32 (1), T39 (5) |
| `Demo.java`, `FixtureReplayTest.java` | T32 (1), T36 (4), T39 (5) |
| `FixtureFormatTest.java`, `NodeClientE2ETest.java`, `protocol.md` | T36 (4), T39 (5) |
| `embedding.md` | T32 (1), I2 (2), T36 (4), T39 (5) |
| `api.md` | T41 (0), I2 (2), T36 (4), T39 (5) |
| `DocSnippetsTest.java` | I2 (2), T36 (4), T39 (5) |
| `agents.md`, `CHANGELOG.md` | I2 (2), T36 (4), T39 (5), T40 (6) |

No level holds two writers of one file. I3's footprint covers all of `CTEST/e2e`, but it does not touch I2's two new files: I2 writes their assertions so that they hold before and after early binding. C2's and C3's files have no other writer.

### Contract changes anticipated

None. If one is needed: a change to C2 reaches T30, T31 and T34, and the matching methods in T28 and T29; a change to C3 reaches T34 and T35, and the matching methods in T33.

## Where each decision and finding lands

| Item | Task |
| --- | --- |
| D24 | This plan's modules and slices |
| D25, F75 | T34, I3, T40 |
| D26, F77, F79 | T37 |
| F78, F80 | T38 |
| D27, D28, F71, F72, F73 | T34 |
| D29, D30, F54, F55, F56, F60 | T29 |
| D31 | Considered and declined: no factory (O7) |
| F51 | I2 |
| F52, F59 | T30, T31 |
| F53 | C2 |
| F57, F58, F61, F62 | T28 (F62 also T30) |
| F63 | I2 |
| D32, F86 | T28, I2 |
| F64, F67, F68, F69 | T33 |
| F65, F74 | T35 |
| F66 | C3, T35 |
| F70 | T33, T34, I3 |
| F76 | T36 |
| F81 | T41, T32 |
| F82, F83 | T32 |
| F84 | The levels above; `CHANGELOG.md` in I2 |
| F85 | T38, T39 |

| Spec acceptance test | Task |
| --- | --- |
| 1, 2, 3, 4 | I2 |
| 5, 6, 7, 8 | I3 |
| 9 | T38, T39 |
| 10 | T41, T32 |

Considered and declined: a "remove a built-in" setting (the spec), an instance factory (D31), completion of `--opt=value` (an existing shortcut in `DefaultCompleter`), support for `Detach` in the Node example client (nobody asked; it ignores the new event).

## Checks

- U7: the owner runs the host's own tests against a 0.2.0 snapshot after I2 (`./gradlew publishToMavenLocal -PVERSION_NAME=0.2.0-SNAPSHOT`).
- U8: the host checks cancel-on-disconnect in its own container after T32.
- U9: `build()` of the host's shell after I2.

There are no after-deploy steps: a library release changes nothing until a host upgrades.
