# Besh: implementation plan

This plan builds Besh v1: the shell language, the record pipeline, the built-in toolbox, the host interfaces, the HTTP wire protocol with its client spec and Node example client, and Maven Central publishing. It builds [`spec.md`](spec.md) as amended by [`reconciliation.md`](reconciliation.md).

## Status

**Nothing is implemented, and no task is approved.** Each task, contract and integration below needs the owner's explicit go before a run starts. The answers that shaped it: D3 (v1 + release only), D4 (no host migration), D5 Java 21, D6 Jackson, D7 neutral handler + JDK server, D16 startup rigor, D17 explicit + ServiceLoader registry, D18 `io.github.dimipaun`, D19 no shipped client (client spec + fixtures + example), D20 server-side `Render: text`, D21 Node example client (amended to Node 22+ after review), D22 built-ins reach staged objects only, D23 internal pipe connector, interpreter and transport in v1.

## Conventions every part follows

- **Layout.** Gradle Kotlin DSL with a version catalog (`gradle/libs.versions.toml`) and a Java 21 toolchain. Two modules: `core` (artifact `besh-core`) and `http` (artifact `besh-http`, depends on `core`). Packages are `io.github.dimipaun.besh.<area>`. Tests use JUnit 5 and live in the same module's `src/test/java`, mirroring the package.
- **Dependencies.** T1 declares every library v1 needs (picocli, Jackson databind, JUnit 5, and AssertJ for tests) and applies them to both modules, so no later task edits a module build file except T25. No later task adds one, except T25's publishing plugin. A new dependency is an *ask-first* change, raised to the owner and never added by a run.
- **Public API.** `api` and `spi` (T3) are the versioned public API (spec, "Design Rules for Interfaces"). So are these classes embedders use: `Shell`/`ShellBuilder` (T20), `Besh` (I1), `BaseCommand` (T11, which lives in `api`), and `DenyAllAuthorizer`, `AllowListAuthorizer`, `LoggingAuditor`, `DefaultLimits` (T12). Everything else is internal. Only T3, and a later task named for it, changes `api` and `spi`.
- **Commands.** `./gradlew build` runs everything. Each task names its own targeted `./gradlew :<module>:test --tests '<pattern>'` command. The Node example runs with `node --test 'examples/node/*.test.mjs'` on Node 22+.
- **File counts.** The five-file guideline is about logic. These tasks exceed it with small declaration or scaffolding files and say so: T1 (build scaffolding), T3 and T4 (declarations), C1 (document, fixtures, wire types), T15 and T16 (one small class per command), I1 (two repointed tests and a workflow file beside its own), and T25 (build and workflow configuration).
- **Boundaries.**
  - *Always:* write the test first and see it fail, keep positions on every error message (Nushell lesson), and keep each file under about 400 lines.
  - *Ask first:* a new dependency, any change to `api`/`spi` outside T3, any change to `docs/protocol.md` or the fixtures outside C1 (raise a contract change, below), and any CI file.
  - *Never:* commit a secret or a secret-shaped literal (use obvious placeholders such as `test-key-not-secret`), call a live cloud service from a test, edit `.github/workflows/` directly (workflow files go to `docs/pending-workflows/` and the owner copies them), or delete a failing test to get green.
- **Live and owner-run steps.** The agent takes no step on the Maven Central portal, the GPG key, GitHub secrets, copying a workflow file or pushing a tag; the owner does (T2, T25).

## Global constraints and review focus

| Constraint | Pinned by |
| --- | --- |
| Single quotes are fully literal; no implicit word splitting; `...` spreads; `#` starts a comment only at a word start (spec, Quoting and Comments) | T6, T7 tests |
| A malformed record literal fails at parse time with its column (spec, Parse-time errors) | T7 `ParserErrorTest` |
| Pipe elements are records only; a bare scalar source is a parse-time error | T7, T15 |
| `emit` returns false once downstream is done; producers stop (spec, Early Termination) | T8 `EarlyTerminationTest` |
| Deny by default: no command runs unless an Authorizer allows it; plan-time and run-time checks (F10) | T10, T12, T20 |
| Audit one entry per request plus one per command with resolved arguments (D10) | T12, T20 |
| `File` handles are only ones the stager minted (F9) | T18, T21 |
| A disconnect cancels the pipeline, and pings make it detectable (F21) | T22, T23, I1 `CancelOnDisconnectTest` |
| Request limits fail closed (F25) | T12 defaults, T21 tests |
| Variables never grant authority (F11) | T21, I1 |
| The wire protocol cannot drift from the server | I1 `FixtureReplayTest` |
| Built-ins reach only staged objects; `cat /etc/passwd` is refused (D22) | T15, T9 |
| Cross-origin requests cannot run commands (F36) | T21 `CsrfTest` |
| Handles bind user, direction and expiry (F39) | T18 `HandleValidationTest` |
| Execution time, output bytes and regex time are bounded (F25) | T8, T22, T14/T15/T17 |
| Authorization walks into `each` blocks and substitutions (F41) | T9, T10 |
| The command word and `@` paths are literal (F43) | T7, T10 |
| Unknown and denied commands look the same; 403 is decided before any 428 (F50) | T10, T20, T21 |
| Totals are bounded: capture, buffering filters, staged objects, concurrency (F45) | T9, T16, T18, T21 |
| A client writes only literally typed `> @path` targets (F48) | C1, T24 |

## Slices

| Slice | Ships | Tasks |
| --- | --- | --- |
| S1 Build | An empty, building multi-module project with CI | T1, T2 |
| S2 Public API | The interfaces embedders code against | T3, T4 |
| S3 Core parts | Each core part, tested alone against the API | T5–T19 |
| S4 Core wired | An embeddable in-process shell running the spec's v1 examples | T20 |
| S5 Wire | The HTTP protocol, its client spec, the transport, a test staging endpoint and an example client | C1, T21–T24, T27, I1 |
| S6 Release and docs | Maven Central publishing, the README and the embedding guide | T25, T26 |

## Tasks

### T1: Gradle multi-module skeleton
- Acceptance: `./gradlew build` succeeds on a Java 21 toolchain with modules `core` and `http`, the version catalog declares picocli, Jackson, JUnit 5 and AssertJ, and `BuildSmokeTest` runs. Both module build files apply every dependency, and the test tasks get the system properties `besh.repoRoot=rootProject.projectDir` and `besh.fixtures=rootProject.file("docs/protocol/fixtures")`, so tests never resolve paths against the module directory. `.gitignore` keeps `gradle/wrapper/gradle-wrapper.jar` (`!gradle/wrapper/gradle-wrapper.jar`) and ignores `build/` and `.gradle/` (F34).
- Files: `.gitignore`, `settings.gradle.kts` (new), `build.gradle.kts` (new), `gradle.properties` (new), `gradle/libs.versions.toml` (new), `gradle/wrapper/*` (new), `gradlew`, `gradlew.bat` (new), `core/build.gradle.kts` (new), `http/build.gradle.kts` (new), `core/src/test/java/io/github/dimipaun/besh/BuildSmokeTest.java` (new).
- Interfaces: produces the build every task compiles in.
- Tests: `BuildSmokeTest`.
- Command: `./gradlew build && ! git check-ignore --no-index -q gradle/wrapper/gradle-wrapper.jar && git check-ignore --no-index -q build/x && git check-ignore --no-index -q .gradle/x`
- Red step: none; this is scaffolding. The command is the check, and its `check-ignore` parts fail against the inherited `.gitignore`.
- Depends on: none.
- Commit: `build: Gradle multi-module skeleton on Java 21`
- Reviewer tier: standard.

### T2: CI build workflow (pending)
- Acceptance: `docs/pending-workflows/build.yml` runs `./gradlew build` on Temurin 21 for every push and pull request, and `actionlint` passes on it.
- Files: `docs/pending-workflows/build.yml` (new).
- Interfaces: consumes T1's build.
- Tests: `actionlint docs/pending-workflows/build.yml`.
- Command: `actionlint docs/pending-workflows/build.yml`
- Red step: none; this is a configuration file. actionlint is the check.
- Depends on: T1, because the workflow runs its build.
- Commit: `ci: pending build workflow`
- Reviewer tier: opus with a mandatory independent review (CI file).
- Owner-run: after merge, the owner types `mkdir -p .github/workflows && cp docs/pending-workflows/build.yml .github/workflows/build.yml` (a copy, so the pending file stays the source later tasks edit), then commits and pushes.

### T3: Public API interfaces
- Acceptance: the `api` and `spi` packages compile and hold, with Javadoc on every public type: `Record` (ordered field map, `isText()`, `line()`) with its small default `OrderedRecord` (immutable, ordered, with equality) behind the static factories `Record.of`/`Record.text`, so every task can build records without waiting on T5, `ShellCommand.run(Input, Output, Context)`, `Input` (records or lines), `Output` (`emit`, `print`, `err`), `Context` (user, variables, cancellation, `limits()` and `deadline()`, `expressions()`, `staged()` for reading and creating the user's staged objects (D22), `rawArgs()` with the typed argument values (F46), and `runBlock(Block, bindings, output)` for `each`, where `api.Block` is an opaque handle so the AST stays internal, F41), `@Confirm(prompt)` (F38), `@Accepts`/`@Emits` with `InputKind`/`OutputKind` = `NONE`, `TEXT`, `RECORDS`, `ANY` (F28), `CommandRegistry` (exposing per command its name, options with descriptions and declared values, kinds and `@Confirm` prompt, for T10 and T19, and `instantiate(name, args)` returning a bound `ShellCommand`, for T9) and `CommandProvider` (D17), `ExpressionEngine` (D8), `Executor` (`execute(List<Stage>, Output, pipefail)`, where `Executor.Stage(command, context)` carries each stage's own context), `ShellService` (`prepare(user, script, vars, files, flags, confirmed)` → `Prepared`: `Ready`, `Invalid(message, line, column)`, `Denied(commands)` or `Missing(items)`, with `Item.Kind` `UPLOAD`, `CONFIRM` or `VARIABLE`; `run(…)` → a core `ResultSink` of records, errors, file downloads and the end; `complete(user, line, cursor, vars)` → `Completion(candidates, localFile)`) and `Completer`, plus SPI `Authenticator`, `Authorizer` (plan-time `mayRun(user, command)` and run-time `mayRun(user, command, args)`, F10), `Auditor` (request and command entries, D10), `Limits` (F25, F40 and F45: body size, header count, script length, `Var` nesting depth, literal nesting depth, pipeline depth, loop iterations, execution time, output bytes, regex input length, capture and variable size, buffered rows, staged-object size, staged objects and bytes per user, and concurrent requests), `ContextPropagator` (D13), `FileStager` (`mintUpload`, `mintDownload`, `validate`, `openForReading`, `open` and `names` by name, `createForWriting` (for `> name` and `> @path`), `delete(user, name)` (idempotent), `storeUpload(handle, body)` and `openDownload(handle)`, with handles binding user, direction and expiry; names follow `[A-Za-z0-9._-]{1,128}` not starting with `.` or `-`; F9, F39, F47) and `Renderer`. `docs/api.md` states what each interface guarantees.
- Files: `core/src/main/java/io/github/dimipaun/besh/api/**` (new), `core/src/main/java/io/github/dimipaun/besh/spi/**` (new), `core/src/test/java/io/github/dimipaun/besh/api/**` (new), `docs/api.md` (new).
- Interfaces: produces the public API. Declarations, plus `OrderedRecord`.
- Tests: `OrderedRecordTest` (order, immutability, equality, text flag), plus Javadoc doclint over `api` and `spi`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.api.*' :core:javadoc`
- Red step: `OrderedRecordTest.keepsInsertionOrder` fails first.
- Depends on: T1, because it compiles in `core`.
- Commit: `feat(api): public command, record and host interfaces`
- Reviewer tier: standard. Note: this task writes about 25 small declaration files. The five-file guideline is about logic, and every file here is an interface of a few lines.

### T4: AST, tokens and the Parser interface
- Acceptance: `lang.ast` holds a sealed `Node` hierarchy as Java records (Script, List with `;`/`&&`/`||`, Pipeline, Command, Word with parts: literal, single-quoted, double-quoted, `$var`/`$var.field`/`${…}`, `$(…)`, spread `...`, record and list literals, `@path`; Redirect in/out with local flag (D11); Assignment; If; For; While; Block for `each`, F41). Every node carries a `Position` (offset, 1-based line and column, F37). `Token`, `Parser.parse(String) → Script` and `ParseException(position, message)` exist.
- Files: `core/src/main/java/io/github/dimipaun/besh/lang/ast/**` (new), `.../lang/Token.java`, `.../lang/Position.java`, `.../lang/Parser.java`, `.../lang/ParseException.java` (new).
- Interfaces: produces the AST that T6, T7, T9 and T10 use.
- Tests: none beyond compilation.
- Command: `./gradlew :core:compileJava`
- Red step: none; declarations only.
- Depends on: T1, because it compiles in `core`.
- Commit: `feat(lang): AST, tokens and parser interface`
- Reviewer tier: standard.

### T5: JSON and NDJSON codec
- Acceptance: `RecordJson` reads and writes records as compact JSON and NDJSON with Jackson, and round-trips nested objects, arrays, numbers (no float drift for integers), unicode and null. A text record renders as its compact JSON `{"line":…}` between commands.
- Files: `core/src/main/java/io/github/dimipaun/besh/record/**` (new), `core/src/test/java/io/github/dimipaun/besh/record/**` (new).
- Interfaces: consumes T3's `Record`; produces the codec.
- Tests: `RecordJsonTest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.record.*'`
- Red step: `RecordJsonTest.roundTripsNestedRecordInOrder` fails while there is no codec.
- Depends on: T3, for `Record`.
- Commit: `feat(record): JSON and NDJSON codec`
- Reviewer tier: standard.

### T6: Lexer
- Acceptance: the lexer emits tokens with positions for words, the operators `| ; && || > <` and newline, with `>>` lexed only so the parser can reject it, single and double quotes (backslash escapes only in double quotes), `$name`, `$name.field`, `${…}`, `$(…)` with nesting, `...`, `@path`, record literals (a brace at word start followed by a quoted key, spec "Lexer rule"), list literals, block braces (any other brace at word start, F41) and comments (`#` only at a word start, never inside quotes or literals). An unterminated quote or literal gives a `ParseException` with its column. Nesting of literals and substitutions is bounded by `Limits` (F25).
- Files: `core/src/main/java/io/github/dimipaun/besh/lang/lex/**` (new), `core/src/test/java/io/github/dimipaun/besh/lang/lex/**` (new).
- Interfaces: consumes T4's `Token` and `Position`, and T3's `Limits`; produces `Lexer`.
- Tests: `LexerTest`, `LexerCommentTest`, `LexerLiteralTest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.lang.lex.*'`
- Red step: `LexerCommentTest.hashInsideQuotesIsLiteral` fails first.
- Depends on: T4, for the token types; T3, for `Limits`.
- Commit: `feat(lang): lexer with positions, quotes, literals and comments`
- Reviewer tier: standard.

### T7: Parser
- Acceptance: the parser builds T4's AST for every v1 construct (spec, "First version"): pipes, lists, assignment, command substitution, redirection (`> @path` is local, plain `> name` is a server object), `if`/`then`/`elif`/`else`/`fi`, `for x in …; do …; done`, `while …; do …; done`, record and list literals with interpolated `$var` and `$(…)`, spread, and `each { … }` blocks (F41). Each spec example in "Record Literals: Syntax Examples" parses. `echo {"name": "alice", "age": }` fails with "expected value after ':'" at the `}`, 1-based column 31 (F37). Bash array syntax (`a[0]=…`, `${a[@]}`) is rejected (F5). A newline separates commands like `;` (F49), and `>>` is rejected as not in v1. The target of a plain `> name` redirect must be a literal server-object name (a v1 rule of T7, not required by F43). A non-literal command word (`$c`) or `@` path (`@$f`) is a parse error (F43). A bare scalar pipeline source is a parse-time error saying pipe elements must be records. Here documents, subshells, functions and `case` are rejected with "not supported in v1" (F6).
- T7 rejects `$(`, backticks and any nested expansion inside `${...}`; the planner treats it as a leaf, so anything else would bypass plan-time authorization and @Confirm detection.
- Files: `core/src/main/java/io/github/dimipaun/besh/lang/parse/**` (new), `core/src/test/java/io/github/dimipaun/besh/lang/parse/**` (new).
- Interfaces: consumes T6's `Lexer` and T4's AST; implements `Parser`.
- Tests: `ParserTest`, `ParserErrorTest`, `SpecLiteralExamplesTest`, `LiteralCommandWordTest`, `MultiLineScriptTest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.lang.parse.*'`
- Red step: `ParserErrorTest.missingValueReportsColumn31` fails first.
- Depends on: T4 (AST); T3 (`Limits`); and T6, because the parser consumes the lexer's behaviour.
- Commit: `feat(lang): recursive-descent parser for the v1 grammar`
- Reviewer tier: opus (F43 is an authorization guard).

### T8: Executors, pipes and cancellation
- Acceptance: `SyncExecutor` runs stages on the caller's thread by direct push. `VirtualThreadExecutor` runs one virtual thread per stage, joined by `BoundedPipe` (default capacity 64), and wraps each stage's `Runnable` with the `ContextPropagator` (D13). `emit` returns false once downstream finishes, and the producer stops (`head -n 1` over an endless source ends). A failing stage cancels every other stage (D14). The pipeline status is the last stage's; with `pipefail` it is the first non-zero status (F26). Errors go to a separate channel, kept in order with output. Cancellation through `Context` interrupts all stages and unwinds the queues. When the `Limits` execution time passes, the pipeline is cancelled with status 124 and an error. The lines view of `Input` renders a structured record as one compact JSON line with T5's codec (the automatic records-to-text fallback).
- Files: `core/src/main/java/io/github/dimipaun/besh/engine/exec/**` (new), `core/src/test/java/io/github/dimipaun/besh/engine/exec/**` (new).
- Interfaces: consumes T3's `Executor`, `ShellCommand`, `Input`, `Output`, `Context`, `Limits` and `ContextPropagator`; implements `Executor`.
- Tests: `SyncExecutorTest`, `VirtualThreadExecutorTest`, `EarlyTerminationTest`, `PipefailTest`, `CancellationTest`, `TimeLimitTest`, `TextFallbackTest`, using test-local fake commands.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.engine.exec.*'`
- Red step: `EarlyTerminationTest.endlessProducerStopsAfterHead` times out first.
- Depends on: T3, for the interfaces; T5, because the text fallback uses the codec.
- Commit: `feat(engine): sync and virtual-thread executors with back-pressure`
- Reviewer tier: standard.

### T9: Interpreter
- Acceptance: the interpreter evaluates a T4 AST through T3's `Executor`. Variables hold any JSON value (D9), with `$name.field` access. No implicit word splitting; `...` spreads a list into arguments. `$(cmd)` yields a string for exactly one text record and otherwise a list of records. `;`, `&&` and `||` follow exit status, and `$?` holds the last status. `if` and `while` test a pipeline's status. `for` iterates a list value or a substitution's records. `errexit` and `nounset` are honoured. Loop iterations are bounded by `Limits`. `@path` and redirects are resolved through `FileStager` only: `> name` writes a user-scoped staged object, never a server file (D22), as plain lines for text records when safe (otherwise their JSON form) and as NDJSON through T5's codec for structured records (spec, "Wire format"). Arguments are passed as JSON values per F46. `$(…)` capture and variable size are bounded (F45). String values from `Var` headers are data and are never re-parsed as script (F40). Run-time authorization, including commands inside `each` blocks and substitutions, calls `Authorizer.mayRun(user, command, resolvedArgs)` before each command (F10), and each command is audited (D10). The `StagedObjects` that `Context.staged()` returns (and the interpreter's own redirect/`@path` handling) throws `IllegalArgumentException` for a name outside `[A-Za-z0-9._-]{1,128}` (not starting with `.` or `-`) before calling any stager. `Context.expressions()` returns an engine bound to that stage's context. An `@path` whose `File` header value is `/dev/null` means the output is discarded and never reaches the stager (used as an input it fails closed as an unreadable object); this is not a shell `> /dev/null` redirect. When a request ends, however it ends, the interpreter deletes every `in-<uuid>` copy it made through `FileStager.delete`, in a `finally`, swallowing and logging a delete failure; `out-` objects stay for their download.
- Files: `core/src/main/java/io/github/dimipaun/besh/engine/interp/**` (new), `core/src/test/java/io/github/dimipaun/besh/engine/interp/**` (new).
- Interfaces: consumes T3 (Executor, FileStager, Authorizer, Auditor, Limits) and T4 (AST); produces `Interpreter`, which obtains command instances through `CommandRegistry.instantiate`.
- Tests: `ExpansionTest`, `ControlFlowTest`, `SubstitutionTest`, `ErrexitNounsetTest`, `RuntimeAuthorizationTest`, `VarNeverReparsedTest`, `StagedNameAllowlistTest`, `DevNullDiscardTest`, against hand-built ASTs and fake executors.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.engine.interp.*'`
- Red step: `ExpansionTest.variableNeverSplits` fails first.
- Depends on: T3 (interfaces); T4 (AST); T5, because redirects write records with the codec (text records as plain lines when safe, otherwise their JSON form).
- Commit: `feat(engine): interpreter for variables, expansion and flow control`
- Reviewer tier: opus with a mandatory independent review (run-time authorization guard).

### T10: Planner
- Acceptance: before anything runs, the planner rejects a pipeline whose kinds do not fit (for example, piping into a `NONE` command). The error points at the pipe's position and suggests the converter to insert (`t2r` or `r2t`). Records-to-text is accepted as the automatic compact-JSON fallback (spec, "Default rendering"). Every command in the script, including those inside `each` blocks and substitutions, is checked with plan-time `Authorizer.mayRun(user, command)`. A script with any denied command runs nothing, and the error lists every denied command (F10, F40). Each `@Confirm` command, including those inside blocks and substitutions, yields a `confirm` item once no file or variable is missing (F38). Authorization is decided before missing files are listed, so a denied script never gets upload targets. Denial is decided before any plan error other than a parse error, an unknown command is reported exactly like a denied one, and an `Invalid` error never names a command the user may not run (F50). Pipeline depth is checked against `Limits`.
- Files: `core/src/main/java/io/github/dimipaun/besh/engine/plan/**` (new), `core/src/test/java/io/github/dimipaun/besh/engine/plan/**` (new).
- Interfaces: consumes T3 (CommandRegistry, Authorizer, Limits, kinds) and T4 (AST); produces `Planner`.
- Tests: `KindCheckTest`, `PlanTimeAuthorizationTest`, `ConverterHintTest`, `ConfirmItemTest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.engine.plan.*'`
- Red step: `KindCheckTest.pipingIntoNoInputCommandIsRejected` fails first.
- Depends on: T3, for the registry and authorizer interfaces; T4, for the AST.
- Commit: `feat(engine): planner with kind checks and plan-time authorization`
- Reviewer tier: opus with a mandatory independent review (plan-time authorization guard).

### T11: Registry, picocli adapter and BaseCommand
- Acceptance: `DefaultCommandRegistry` takes explicit registrations and `CommandProvider`s found by ServiceLoader (D17). The picocli adapter binds parsed arguments to a fresh command instance per invocation and exposes names, options, descriptions and declared option values for completion and help. It reads `@Accepts`/`@Emits` (defaulting to `TEXT`) and `@Confirm`. Non-string argument values arrive as compact JSON strings, with the typed values in `Context.rawArgs()` (F46). A `Block` argument binds to picocli as the fixed placeholder string `{block}`, with the typed value in `Context.rawArgs()`. `BaseCommand` (in `api`, written by this task by agreement with T3's ownership, since it is a class and not an interface) holds input, output and context as fields, forwards a printf-style `out(...)` to `print`, and offers `emit` (D4).
- Files: `core/src/main/java/io/github/dimipaun/besh/engine/registry/**` (new), `core/src/main/java/io/github/dimipaun/besh/api/BaseCommand.java` (new), `core/src/test/java/io/github/dimipaun/besh/engine/registry/**` (new).
- Interfaces: consumes T3; implements `CommandRegistry`.
- Tests: `RegistryTest`, `PicocliAdapterTest`, `BaseCommandTest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.engine.registry.*'`
- Red step: `PicocliAdapterTest.freshInstancePerInvocation` fails first.
- Depends on: T3, for the registry and command interfaces.
- Commit: `feat(engine): command registry, picocli adapter and BaseCommand`
- Reviewer tier: standard.

### T12: Security defaults
- Acceptance: `DenyAllAuthorizer` is the default and denies everything. `AllowListAuthorizer` allows by command name, and optionally by a per-command argument predicate. `LoggingAuditor` writes one request entry (script as typed, user, status, duration) and one entry per command (name, resolved arguments, status, duration) through `System.Logger` (D10). `DefaultLimits` sets conservative values for every F25 limit, and each is overridable.
- Files: `core/src/main/java/io/github/dimipaun/besh/security/**` (new), `core/src/test/java/io/github/dimipaun/besh/security/**` (new).
- Interfaces: consumes and implements T3's SPI.
- Tests: `DenyAllAuthorizerTest`, `AllowListAuthorizerTest`, `LoggingAuditorTest`, `DefaultLimitsTest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.security.*'`
- Red step: `DenyAllAuthorizerTest.deniesEveryCommand` fails first.
- Depends on: T3, for the SPI it implements.
- Commit: `feat(security): deny-by-default authorizer, logging auditor, limits`
- Reviewer tier: opus with a mandatory independent review (authorization guard).

### T13: Renderers
- Acceptance: `TableRenderer` turns a finite list of records into an aligned text table, prints text records plainly, and shows nested values as compact JSON. `JsonRenderer` emits one compact JSON line per record. Both implement `Renderer`.
- Files: `core/src/main/java/io/github/dimipaun/besh/render/**` (new), `core/src/test/java/io/github/dimipaun/besh/render/**` (new).
- Interfaces: consumes T3's `Renderer` and `Record`.
- Tests: `TableRendererTest`, `JsonRendererTest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.render.*'`
- Red step: `TableRendererTest.alignsColumnsToWidestValue` fails first.
- Depends on: T3, for `Renderer` and `Record`.
- Commit: `feat(render): text table and JSON renderers`
- Reviewer tier: standard.

### T14: Filter expression language
- Acceptance: `SimpleExpressionEngine` parses and evaluates field names, `==`, `!=`, `<`, `<=`, `>`, `>=`, `and`, `or`, `not`, parentheses, `contains` and `matches`, and string, number, boolean and null literals. `$name` and `$name.field` resolve from the context's variables (D8), so values are never spliced into expression text. `status == "active" and age > 30` works. Errors carry the position within the expression. The engine is created per Context and takes that Context's Limits and deadline; `matches` refuses input longer than `Limits.maxRegexInputLength()` and is bounded by the deadline, over a deadline-checked character sequence (F25).
- Files: `core/src/main/java/io/github/dimipaun/besh/expr/**` (new), `core/src/test/java/io/github/dimipaun/besh/expr/**` (new).
- Interfaces: implements T3's `ExpressionEngine`.
- Tests: `ExpressionTest`, `ExpressionVariableTest`, `ExpressionErrorTest`, `RegexLimitTest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.expr.*'`
- Red step: `ExpressionVariableTest.resolvesVarFieldWithoutSplicing` fails first.
- Depends on: T3, for `ExpressionEngine`.
- Commit: `feat(expr): filter expression language`
- Reviewer tier: standard.
- Regex contract: use `io.github.dimipaun.besh.util.SafeRegex` and `RegexGuard` (RE2/J, linear time; no `java.util.regex`). Owner decision (visible to users): the `matches` expression syntax is therefore the RE2 dialect, with no backreferences, lookaround or possessive quantifiers, repeat counts up to 1000, and `(?P<name>...)` groups. Cap pattern length before `SafeRegex.compile`.

### T15: Toolbox: sources and converters
- Acceptance: `echo` turns a string into a text record, a record literal into a record, and a list literal into one record per element. `cat` emits a staged object's lines as text, and refuses a server path (`cat /etc/passwd` fails, D22). `t2r` splits on whitespace into `f1…` by default, with options for CSV, JSON, a delimiter, a pattern, field names or a header line. `r2t` produces compact JSON by default, with options for CSV, JSON or a template. `split` chops a string on whitespace or a delimiter. `describe` emits each distinct field set with its types. `t2r --pattern` uses a deadline-checked character sequence. Each command declares `@Accepts`/`@Emits` (F7, F29).
- Files: `core/src/main/java/io/github/dimipaun/besh/toolbox/convert/**` (new), `core/src/test/java/io/github/dimipaun/besh/toolbox/convert/**` (new).
- Interfaces: consumes T3; produces `ShellCommand`s and `ConvertCommands.all()`, which T20 registers explicitly (no ServiceLoader file).
- Tests: one test class per command, including `CatTest.serverPathRefused`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.toolbox.convert.*'`
- Red step: `T2rTest.csvHeaderNamesFields` fails first.
- Depends on: T3, for the command interfaces.
- Commit: `feat(toolbox): echo, cat, t2r, r2t, split, describe`
- Reviewer tier: opus (the D22 guard in `cat`).
- Regex contract: use `io.github.dimipaun.besh.util.SafeRegex` and `RegexGuard` (RE2/J, linear time; no `java.util.regex`). Owner decision (visible to users): the `t2r --pattern` syntax is therefore the RE2 dialect, with no backreferences, lookaround or possessive quantifiers, repeat counts up to 1000, and `(?P<name>...)` groups. Cap pattern length before `SafeRegex.compile`.

### T16: Toolbox: record filters
- Acceptance: `select` picks and renames fields. `get` reaches nested values by a dotted path. `sort`, `uniq`, `head`, `tail` and `count` take a field name on records and work on text otherwise (spec, "Naming Principle"). `group` counts or sums by a field. `head` stops its upstream through `emit` returning false. `sort`, `uniq`, `group` and `tail` fail with an error past the `Limits` buffered-row cap (F45).
- Files: `core/src/main/java/io/github/dimipaun/besh/toolbox/filter/**` (new), `core/src/test/java/io/github/dimipaun/besh/toolbox/filter/**` (new).
- Interfaces: consumes T3; produces commands and `FilterCommands.all()`, which T20 registers explicitly.
- Tests: one test class per command.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.toolbox.filter.*'`
- Red step: `SortTest.sortsRecordsByField` fails first.
- Depends on: T3, for the command interfaces.
- Commit: `feat(toolbox): select, get, sort, uniq, head, tail, count, group`
- Reviewer tier: standard.

### T17: Toolbox: grep, test, each
- Acceptance: `grep PATTERN` matches each record's compact-JSON rendering, over a deadline-checked character sequence. `grep --where EXPR` (alias `where`) evaluates through `Context.expressions()`. The status is 0 if anything matched and 1 otherwise, and `-q` suppresses output. `test EXPR` reports through its status alone. `each { … }` runs a block once per record with it bound to `$it` (or a named variable) via `Context.runBlock`, and the block's output continues down the pipe.
- Files: `core/src/main/java/io/github/dimipaun/besh/toolbox/logic/**` (new), `core/src/test/java/io/github/dimipaun/besh/toolbox/logic/**` (new).
- Interfaces: consumes T3 (`ExpressionEngine`, `Context`); produces commands and `LogicCommands.all()`, which T20 registers explicitly.
- Tests: `GrepTest`, `TestCommandTest`, `EachTest`, with a fake expression engine.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.toolbox.logic.*'`
- Red step: `GrepTest.noMatchExitsOne` fails first.
- Depends on: T3, for the command and expression interfaces.
- Commit: `feat(toolbox): grep/where, test and each`
- Reviewer tier: standard.
- Regex contract: use `io.github.dimipaun.besh.util.SafeRegex` and `RegexGuard` (RE2/J, linear time; no `java.util.regex`). Owner decision (visible to users): the `grep` pattern syntax is therefore the RE2 dialect, with no backreferences, lookaround or possessive quantifiers, repeat counts up to 1000, and `(?P<name>...)` groups. Cap pattern length before `SafeRegex.compile`.

### T18: Staging
- Acceptance: `InMemoryFileStager` mints an upload target per missing file, issues opaque handles signed with an HMAC under a per-instance key and bound to the user, the direction and an expiry, validates a handle before resolving it, and refuses any other URL, a foreign user's handle, a wrong-direction handle or an expired one (F9, F39). Plain `> name` objects are namespaced per user (D22). Per-user object count and bytes are bounded, and expired objects are evicted (F45). An upload handle is write-once: a second store is refused, so staged content cannot change after a confirmation (F44). Object names must match the allowlist `[A-Za-z0-9._-]{1,128}` and not start with `.` or `-`, validated by the core before delegating; `InMemoryFileStager` also refuses bad names (defence in depth; `ObjectNameTest` stays), and a name never reaches another user's namespace. The interpreter and protocol layer resolve `/dev/null`; it never reaches the stager. The stager opens staged objects as streams, and mints download targets for `> @path` output (D11). Object size is bounded by `Limits`. It is documented as test-only.
- Files: `core/src/main/java/io/github/dimipaun/besh/staging/**` (new), `core/src/test/java/io/github/dimipaun/besh/staging/**` (new).
- Interfaces: implements T3's `FileStager`.
- Tests: `InMemoryFileStagerTest`, `HandleValidationTest`, `WriteOnceTest`, `ObjectNameTest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.staging.*'`
- Red step: `HandleValidationTest.foreignUrlIsRefused` fails first.
- Depends on: T3, for `FileStager`.
- Commit: `feat(staging): in-memory stager with validated handles`
- Reviewer tier: opus with a mandatory independent review (SSRF guard).

### T19: Completion engine
- Acceptance: `DefaultCompleter` lexes the line up to the cursor and returns candidates per the spec's completion table. At a command position it offers only command names the caller may run (plan-time authorizer). After a dash it offers options with descriptions. For an option's value, the declared values. Options and values are offered only for commands the caller may run. After `$`, variable names. After `$var.`, the variable's fields. After `@`, a "local file" marker with no candidates.
- Files: `core/src/main/java/io/github/dimipaun/besh/complete/**` (new), `core/src/test/java/io/github/dimipaun/besh/complete/**` (new).
- Interfaces: consumes T3 (`Completer`, `CommandRegistry`, `Authorizer`) and T6 (`Lexer`).
- Tests: `CompleterTest`, one case per row of the table.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.complete.*'`
- Red step: `CompleterTest.hidesCommandsTheCallerMayNotRun` fails first.
- Depends on: T3, and T6 for lexer behaviour.
- Commit: `feat(complete): context-aware completion`
- Reviewer tier: opus (the completion authorization filter).

### T20: Shell facade and core end to end
- Acceptance: `Shell.builder()` assembles registry, executor (sync by default), security, stager, limits and renderers, and implements `ShellService`. `prepare` parses, plans and returns missing files, variables (under `nounset`) and confirmations, executing nothing. `run` executes and reports events. It registers the built-ins from `ConvertCommands.all()`, `FilterCommands.all()` and `LogicCommands.all()`. Every v1 example in `spec.md` runs as a test, with host commands such as `list-users` and `audit-log`, and a stand-in for `$(date)`, registered by the test (F29). This includes the protocol section's script with an in-memory staged CSV, `for u in $(list-users)`, `...$ids` and `grep --where 'role == $owner.role'`. A denied command runs nothing, and the audit holds a request entry plus command entries.
- Files: `core/src/main/java/io/github/dimipaun/besh/Shell.java` (new), `.../ShellBuilder.java` (new), `core/src/test/java/io/github/dimipaun/besh/e2e/**` (new).
- Interfaces: consumes T5, T7–T19; implements `ShellService` (reporting to T3's `ResultSink`) and `Completer` delegation.
- Tests: `SpecExamplesTest`, `DenyByDefaultE2ETest`, `AuditE2ETest`.
- Command: `./gradlew :core:test --tests 'io.github.dimipaun.besh.e2e.*'`
- Red step: `SpecExamplesTest.protocolSectionExample` fails first.
- Depends on: T5, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18, T19, because it wires their behaviour.
- Commit: `feat(core): Shell facade wiring the core, spec examples end to end`
- Reviewer tier: opus with a mandatory independent review (wires the authorization guard).

### C1: C-wire, the client protocol contract
- Acceptance: `docs/protocol.md` (client spec v0.1) defines:
  - the request: `POST` with `Content-Type: application/x-besh`, a header block, a mandatory blank line (even with no headers), the script as typed; a request with an `Origin` header is refused unless the host allow-lists it (F36, F40);
  - the headers: `Var: name=<json>`, `File: <path or JSON string>=<handle>`, `Set: errexit nounset pipefail`, `Confirm: <token>`, `Render: text`, `Complete: <offset>`, all UTF-8 (D15, D20, F24); `Var` names match `[A-Za-z_][A-Za-z0-9_]*`, a duplicate name is a 400, and values are never re-parsed as script (F40);
  - status codes: 200 started, 400 with a position, 401, 403 listing every denied command when any is denied (F40), and 428 with `missing[]` kinds `file` (with `upload`), `variable` and `confirm` (with `prompt` and `token`), where a `confirm` item appears only once no file or variable is missing (D12, F38);
  - the NDJSON events: `out`, `err`, `file` (a `> @path` result with its download URL, F42), `candidate`, `localFile`, `ping` and `end` (with `status` and all script-level `vars`, F27); clients ignore unknown types (F21); a response without `end` was cut off;
  - completion: a `Complete:` response is a stream of `{"type":"candidate",...}` events; when the cursor is after `@` the stream has no candidates and carries one `{"type":"localFile"}` marker event, which tells the client to complete a file on its own machine (`Completion.localFile`);
  - cancellation by disconnect;
  - the staging wire: capability URLs holding the signed handle, a write-once raw `PUT` body for uploads and a `GET` for downloads, with no credentials (F47, F44); a client uploads only `@` paths the user typed literally and refuses a 428 `file` item naming any other, and it writes a `file` event only to a `> @path` target the user typed literally (F48);
  - confirmation: one token covers every `confirm` item in the script, which the 428 lists with its prompt; it expires after 60 s; replaying the identical request inside that window is accepted (F44);
  - unknown and denied commands both get 403 "not available: <name>", decided before any 428 (F50);
  - the fixture format.

  The fixture format has placeholders for server-minted values (`<upload-url>`, `<download-url>`, `<token>`) and a `disconnect` directive for fixture 08. Thirteen fixtures cover the cases listed in the files below. C1 also ships `FakeProtocolHandler` and `RecordingEventSink` in the http test sources, so the transport and the request side can be tested without each other, and `FixtureFormatTest`, which parses every fixture. The wire types `ScriptRequest`, `Event`, `Missing`, `EventSink` and `ProtocolHandler` (a neutral signature: method, headers, body stream, response status and stream) compile. `ShellServiceStub`, in the http test sources, returns canned prepare and run results matching the fixtures.
- Files: `docs/protocol.md` (new); `docs/protocol/fixtures/01-run.txt`, `02-missing-file.txt`, `03-missing-var.txt`, `04-confirm.txt`, `05-syntax-error.txt`, `06-render-text.txt`, `07-complete.txt`, `08-cancel.txt`, `09-download.txt`, `10-unauthenticated.txt`, `11-denied.txt`, `12-bad-var.txt`, `13-cross-origin.txt` (new); `http/src/test/java/io/github/dimipaun/besh/http/stub/FakeProtocolHandler.java`, `RecordingEventSink.java`, `http/src/test/java/io/github/dimipaun/besh/http/wire/FixtureFormatTest.java` (new); `http/src/main/java/io/github/dimipaun/besh/http/wire/ScriptRequest.java`, `Event.java`, `Missing.java`, `EventSink.java`, `ProtocolHandler.java` (new); stub `http/src/test/java/io/github/dimipaun/besh/http/stub/ShellServiceStub.java` (new).
- Interfaces: produces what T21–T24 build against. It consumes T3's `ShellService` for the stub only.
- Tests: `FixtureFormatTest`; a reviewer reads each fixture against `docs/protocol.md`.
- Command: `./gradlew :http:test --tests 'io.github.dimipaun.besh.http.wire.*'`
- Red step: none; this is a contract.
- Depends on: T3, because the stub implements `ShellService`. It waits for neither side it separates.
- Commit: `docs(protocol): client protocol v0.1, fixtures and wire types`
- Reviewer tier: opus. It is a wire format, so it gets an independent review (`fugaro review --pr N`) before T21–T24 are launched against it.

### T21: Protocol request side
- Acceptance: `DefaultProtocolHandler` parses headers per D15, including JSON-string file names. Malformed headers, oversize bodies and too many headers are 400s with reasons (F25). It calls `ShellService.prepare`. Missing items become 428 with upload targets from the stager, and `File` handles are validated (F9). Confirm tokens are HMACs over the user, script, headers and expiry under a host-supplied key, random per process by default (F17). The Authenticator reads only transport credentials (F11): an unauthenticated request is a 401, and one with any denied or unknown command is a 403 listing them, decided before any 428 (F40, F50). Concurrent requests are bounded per user and in total (F45). `Complete:` requests are routed to the `Completer` path of `ShellService`. The `Content-Type` and `Origin` rules hold (F36), and so do the `Var` rules (F40). `DefaultProtocolHandler` takes an `EventSink` factory, and its tests use C1's `RecordingEventSink`. The 60 s token expiry and identical-replay rule hold. Fixtures 02–05, 07 and 10–13 pass against `ShellServiceStub`. Only `RequestFixturesTest` imports the stub. `File: <path>=/dev/null` (the reserved value; the `@path` output is discarded) is accepted as the reserved discard without calling the stager (F9).
- Files: `http/src/main/java/io/github/dimipaun/besh/http/protocol/request/**` (new), `http/src/test/java/io/github/dimipaun/besh/http/protocol/request/**` (new).
- Interfaces: consumes C1 (wire types, fixtures, stub) and T3 (`ShellService`, `Authenticator`, `FileStager`); implements `ProtocolHandler`.
- Tests: `HeaderParserTest`, `ResolveTest`, `ConfirmTokenTest`, `CsrfTest`, `VarRulesTest`, `CompletionRoutingTest`, `RequestFixturesTest`, `DevNullFileHeaderTest`.
- Command: `./gradlew :http:test --tests 'io.github.dimipaun.besh.http.protocol.request.*'`
- Red step: `HeaderParserTest.fileNameWithEqualsAsJsonString` fails first.
- Depends on: C1, for the contract; T3, for `ShellService`.
- Commit: `feat(protocol): request parsing, 428 resolve and confirm tokens`
- Reviewer tier: opus with a mandatory independent review (authentication and the SSRF guard on the wire).

### T22: Protocol response side
- Acceptance: `NdjsonEventWriter` implements `EventSink`. It writes one JSON object per line, flushes after each line (or every 50 ms under load), sends `{"type":"ping"}` after 5 s of silence, and writes `end` exactly once with status and vars. A failed write signals cancellation. `Render: text` passes records through T13's table renderer at the end of the pipeline, buffered up to the `Limits` row cap, and falls back to JSON lines with an `err` notice beyond it (D20). It writes `file` events for `> @path` downloads (F42), `candidate` events for completion, and the C1 `localFile` event for completion after `@`. Total output bytes, including the end line's vars, are bounded by `Limits` (F25, F27). Fixtures 01, 06 and 09 pass when their events are fed straight into the writer; the writer's tests do not use `ShellServiceStub`.
- Files: `http/src/main/java/io/github/dimipaun/besh/http/protocol/response/**` (new), `http/src/test/java/io/github/dimipaun/besh/http/protocol/response/**` (new).
- Interfaces: consumes C1 (`EventSink`, `Event`), T5 (codec) and T13 (table renderer).
- Tests: `NdjsonEventWriterTest`, `PingTest`, `RenderTextTest`, `OutputLimitTest`, `ResponseFixturesTest`.
- Command: `./gradlew :http:test --tests 'io.github.dimipaun.besh.http.protocol.response.*'`
- Red step: `NdjsonEventWriterTest.endLineWrittenExactlyOnce` fails first.
- Depends on: C1 (contract); T5 for codec behaviour; T13 for the table renderer.
- Commit: `feat(protocol): NDJSON event stream, pings and server-side rendering`
- Reviewer tier: standard.

### T23: JDK HttpServer transport
- Acceptance: `JdkHttpTransport` binds a `com.sun.net.httpserver.HttpServer` endpoint to any `ProtocolHandler`. It uses chunked responses (`sendResponseHeaders(200, 0)`) and runs each request on a virtual thread. A write failure, meaning the client went away, cancels the request. Its tests use C1's `FakeProtocolHandler`, not `ShellServiceStub`. `DisconnectTest` shows that a client close cancels the handler; fixture 08 is replayed end to end in I1.
- Files: `http/src/main/java/io/github/dimipaun/besh/http/jdk/**` (new), `http/src/test/java/io/github/dimipaun/besh/http/jdk/**` (new).
- Interfaces: consumes C1 (`ProtocolHandler`).
- Tests: `JdkHttpTransportTest`, `DisconnectTest`.
- Command: `./gradlew :http:test --tests 'io.github.dimipaun.besh.http.jdk.*'`
- Red step: `DisconnectTest.clientCloseCancelsHandler` fails first.
- Depends on: C1, for `ProtocolHandler` and the fake.
- Commit: `feat(http): JDK HttpServer transport with chunked streaming`
- Reviewer tier: standard.

### T24: Node example client
- Acceptance: `examples/node/besh.mjs` uses only the Node 22+ standard library (D21, amended). It reads lines with `readline`, posts with `fetch` and the headers from `docs/protocol.md`, and streams NDJSON (printing `out` and `err`, ignoring unknown types, reporting a missing `end` as cut off). On 428 it uploads (HTTP `PUT`) only `@` paths typed literally, then reposts. It writes a `file` event only to a `> @path` target the user typed literally, and refuses any other path (F48), asking the user about `confirm` items. It carries `vars` between commands and sends `Render: text` by default. `besh.test.mjs` replays every fixture against an in-test fake server, or runs the same cases against a real server when `BESH_URL` is set. The README says it is an example and unpublished.
- Files: `examples/node/besh.mjs`, `examples/node/besh.test.mjs`, `examples/node/README.md` (new).
- Interfaces: consumes C1 (document and fixtures).
- Tests: `besh.test.mjs`, plus a check that it imports only `node:` modules.
- Command: `node --test 'examples/node/*.test.mjs' && ! grep -E "from '[^n.]|from 'n[^o]" examples/node/besh.mjs`
- Red step: the `428 file upload then resend` test fails first.
- Depends on: C1, for the protocol document and fixtures.
- Commit: `docs(examples): Node example client for the Besh protocol`
- Reviewer tier: opus (the client's upload and download path guards).

### T27: Test staging endpoint
- Acceptance: `InMemoryStagingEndpoint` serves the in-memory stager's targets over HTTP: `PUT` stores an upload, `GET` serves a download, and both validate the handle's signature, direction and expiry; the handle is the capability, so no credentials are sent (F47). It is a plain `com.sun.net.httpserver.HttpHandler`, which I1 mounts beside the script endpoint, and is documented as test-grade. A production stager hands out cloud URLs instead.
- Files: `http/src/main/java/io/github/dimipaun/besh/http/staging/**` (new), `http/src/test/java/io/github/dimipaun/besh/http/staging/**` (new).
- Interfaces: consumes T18's `InMemoryFileStager` and T3's `FileStager`.
- Tests: `InMemoryStagingEndpointTest`, which covers a round trip and refuses a foreign handle.
- Command: `./gradlew :http:test --tests 'io.github.dimipaun.besh.http.staging.*'`
- Red step: `InMemoryStagingEndpointTest.putThenResolve` fails first.
- Depends on: T18, because it serves that stager's behaviour.
- Commit: `feat(http): test-grade endpoint for the in-memory stager`
- Reviewer tier: opus with a mandatory independent review (handle validation on the wire).

### I1: I-wire integration
- Acceptance: `ShellServiceStub` is deleted, and `RequestFixturesTest` (T21), its only user, is repointed to the demo host. The demo host uses a fixed confirm key and a fixed clock, so fixture placeholders resolve deterministically. `Besh.http(shell)` wires T20's `Shell` behind T21's handler, T22's writer (adapting T3's `ResultSink` to C1's `EventSink`), T23's transport and T27's staging endpoint. A demo host in the test sources registers the fixture commands. `FixtureReplayTest` replays all thirteen fixtures, including fixture 08's disconnect, against the real server, so the server cannot drift from the spec. `CancelOnDisconnectTest` proves a dropped connection stops a running pipeline (U4). `NodeClientE2ETest` runs `node --test 'examples/node/*.test.mjs'` with `BESH_URL` pointing at the real server, including the 428 upload and the download. It skips only outside CI; with `CI=true` and no Node it fails. `docs/pending-workflows/build.yml` gains a Node 22 setup step.
- Files: `http/src/main/java/io/github/dimipaun/besh/http/Besh.java` (new), `http/src/test/java/io/github/dimipaun/besh/http/demo/**` (new), `http/src/test/java/io/github/dimipaun/besh/http/e2e/**` (new), `docs/pending-workflows/build.yml`; `http/src/test/java/io/github/dimipaun/besh/http/protocol/request/RequestFixturesTest.java`; deletes `http/src/test/java/io/github/dimipaun/besh/http/stub/ShellServiceStub.java`.
- Interfaces: consumes T20, T21, T22, T23, T24, T27 and C1.
- Tests: `FixtureReplayTest`, `CancelOnDisconnectTest`, `NodeClientE2ETest`.
- Command: `CI=true ./gradlew :http:test && actionlint docs/pending-workflows/build.yml`
- Red step: `FixtureReplayTest` fails while the stub is still wired.
- Depends on: T20, T21, T22, T23, T24 (both sides of every broken edge); T27, for the uploads; and T2, since it edits that workflow file.
- Commit: `feat(http): wire the core behind the protocol; fixture replay end to end`
- Reviewer tier: opus with a mandatory independent review (CI file, authentication wiring).
- Owner-run: the owner copies the updated file again: `cp docs/pending-workflows/build.yml .github/workflows/build.yml`.

### T25: Maven Central publishing
- Acceptance: the Vanniktech Maven Publish plugin is configured for `besh-core` and `besh-http` under `io.github.dimipaun` (D18), with sources and javadoc jars, POM metadata (name, description, URL, Apache-2.0, developer, SCM) and signing read from environment variables. `./gradlew publishToMavenLocal` produces both artifacts with POMs. `docs/pending-workflows/release.yml` publishes on a `v*` tag and creates the GitHub release. `RELEASING.md` lists the owner steps. The plugin version and portal steps are checked against current documentation (U2).
- Files: `core/build.gradle.kts`, `http/build.gradle.kts`, `gradle/libs.versions.toml`, `gradle.properties`, `docs/pending-workflows/release.yml` (new), `RELEASING.md` (new).
- Interfaces: consumes T1's build.
- Tests: `./gradlew publishToMavenLocal` and a check that both POMs hold the license and SCM; `actionlint` on the workflow.
- Command: `./gradlew publishToMavenLocal && grep -q Apache-2.0 core/build/publications/maven/pom-default.xml && grep -q '<scm>' http/build/publications/maven/pom-default.xml && actionlint docs/pending-workflows/release.yml`
- Red step: `publishToMavenLocal` lacks the task until the plugin is applied.
- Depends on: T1, for the build files it extends.
- Commit: `build: Maven Central publishing and release workflow`
- Reviewer tier: opus with a mandatory independent review (CI file, signing).
- Owner-run, after merge:
  1. Register the namespace `io.github.dimipaun` on central.sonatype.com by signing in with GitHub (U1).
  2. Run `gpg --full-generate-key`, then `gpg --keyserver keyserver.ubuntu.com --send-keys <KEYID>`.
  3. Add the GitHub secrets `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`, `SIGNING_IN_MEMORY_KEY` and `SIGNING_IN_MEMORY_KEY_PASSWORD`.
  4. `cp docs/pending-workflows/release.yml .github/workflows/release.yml`, then commit and push.
  5. To release: `git tag v0.1.0 && git push origin v0.1.0`.

### T26: README and embedding guide
- Acceptance: `README.md` gives the pitch, a five-minute embed example (register a command, allow it, start `Besh.http`), and links to `docs/protocol.md`, `docs/api.md` and the Node example. `docs/embedding.md` covers the host interfaces, the deny-by-default authorizer, audit, limits, the ContextPropagator and the transaction caveat (D13), the confirmation key on several nodes (O1), proxy buffering (U5), and migrating an existing picocli REPL through `BaseCommand` (D4). Every Java code block in both files matches a snippet in `DocSnippetsTest`, which compiles and runs the snippets, and extracts the fenced blocks from both files and compares them.
- Files: `README.md`, `docs/embedding.md` (new), `http/src/test/java/io/github/dimipaun/besh/http/docs/DocSnippetsTest.java` (new).
- Interfaces: consumes I1's wired API.
- Tests: `DocSnippetsTest`.
- Command: `./gradlew :http:test --tests 'io.github.dimipaun.besh.http.docs.*'`
- Red step: `DocSnippetsTest.readmeQuickStart` fails until the snippet exists.
- Depends on: I1, because it documents the API as wired.
- Commit: `docs: README and embedding guide`
- Reviewer tier: standard.

## Parallel execution

Levels, as `fugaro plan graph` reports them (tasks in one level can run at once):

| Level | Tasks |
| --- | --- |
| 0 | T1 |
| 1 | T2, T3, T4, T25 |
| 2 | T5, T6, T10, T11, T12, T13, T14, T15, T16, T17, T18, C1 |
| 3 | T7, T8, T9, T19, T21, T22, T23, T24, T27 |
| 4 | T20 |
| 5 | I1 |
| 6 | T26 |

**Critical path** (as the read reports it, 7 tasks): T1 → T3 → T5 → T8 → T20 → I1 → T26. By weight, the heaviest path runs through the parser: T1 → T4 → T6 → T7 → T20 → I1 → T26, weight 12. The lexer must exist before the parser, and the facade wires behaviour, so both edges are real.

**Why the core needs no contract.** Every core part (T5–T19) depends on the public API (T3) and the AST (T4), plus the few behaviour edges listed below. Those are deliverables, the versioned public API the spec asks for, and not scaffolding. Each part tests against hand-built ASTs and test-local fakes, and only the facade (T20) needs their behaviour. The wire is the one seam where consumers would otherwise wait on behaviour: the server, the transport and the client.

### Edges broken and kept

Broken by **C1 (C-wire)**, re-joined by **I1**:
- T21 → T20: the protocol handler needs the `ShellService` interface and a stand-in, not the wired core.
- T22 → T21: the response writer implements `EventSink`; it needs no request parsing.
- T23 → T21: the transport needs the `ProtocolHandler` signature only.
- T24 → T23: the example client is written from the protocol document and fixtures, not a running server.

Kept, with the reason:
- T2, T3, T4, T25 → T1: they compile in, or extend, the build; every other task reaches T1 through T3 or T4.
- T5–T19 → T3: built against the public API, which is a deliverable and not a stub.
- T6, T7, T9, T10 → T4: they produce or walk the AST.
- T7 → T6: the parser consumes the lexer's behaviour. A token contract would add two tasks and save less than the lexer's own size.
- T19 → T6: completion lexes the partial line.
- T22 → T5 and T22 → T13: it writes records with the real codec, and `Render: text` uses the real table renderer.
- T8 → T5: the records-to-text fallback uses the codec.
- T9 → T5: redirects write records with the codec (text records as plain lines when safe).
- T27 → T18: it serves the in-memory stager's targets.
- I1 → T27: the Node client's uploads go through it.
- C1 → T3: the stub implements `ShellService`. T3 is a small, early declarations task, and the read reports the break as a gain.
- T20 → T5, T7–T19: the facade wires their behaviour.
- I1 → T2: it edits the workflow file T2 writes.
- T26 → I1: it documents the wired API.
- T25 → T1: it extends the build files.

**The gain**, as the read reports it: the critical path goes from 9 tasks / weight 15 before the pass to 7 tasks / weight 12 after it, with 4 edges broken, 45 kept and 2 tasks added (C1, I1). `improves: true`.

**Contract changes anticipated.** R-wire would amend `docs/protocol.md`, the fixtures or the wire types when the request side (T21) finds a missing 428 kind or header. It would reach T22, T23 and T24, and any of them already launched gets a follow-up run on its pull request that names `docs/protocol.md` by path. None is planned work.

### Shared files

No level holds two writers of one file.

| File | Writers (level) |
| --- | --- |
| `core/build.gradle.kts`, `http/build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml` | T1 (0), T25 (1) |
| `docs/pending-workflows/build.yml` | T2 (1), I1 (5) |
| `http/src/test/.../http/stub/ShellServiceStub.java` | C1 (2) creates, I1 (5) deletes |
| `RequestFixturesTest.java` | T21 (3) creates; I1 (5) repoints |
| `FakeProtocolHandler.java`, `RecordingEventSink.java` | C1 (2) only |
| `core/build.gradle.kts`, `http/build.gradle.kts` (dependencies) | T1 (0) applies them all; no task in levels 2–3 edits them |
| `core/.../api/**`, `core/.../spi/**` | T3 (1); T11 (2) adds only `api/BaseCommand.java` |
| `docs/protocol.md`, `docs/protocol/fixtures/*` | C1 (2) only; changes via R-wire |
| `.gitignore` | T1 (0) only |
| Built-in registration | No ServiceLoader file: T15–T17 each expose an `all()` list in their own package, and T20 registers them |

## The estimate

`fugaro plan graph` 0.38.2 printed **no estimate line** for this plan. Its output carried the gain, the levels and the critical path, but no ready-by or cost line. Nothing is quoted here, and no budget is reserved. With no run history cached, there is no cost figure in any case.

## Checks this plan takes

No checks are reserved; the repository had no check numbering before this plan. Verification is by each task's tests and I1's fixture replay.

## After-deploy steps

- T2 and I1: the owner copies `docs/pending-workflows/build.yml` into `.github/workflows/`.
- T25: the owner registers the namespace, creates and publishes the GPG key, adds the four secrets, copies `release.yml`, and pushes the first tag.

## Considered and declined

- A Java client with JLine, and a client distribution (D19). Replaced by C1's client spec, I1's fixture replay and T24's example.
- Contracts between core parts. Not needed, because they share only the public API (above).
- A token contract between lexer and parser. Less gain than its cost.
- Host-application migration (D4), `how` and MCP (D3), second-round bash features (F6), dry-run (D14), Servlet and Spring adapters, a GCS/S3 FileStager and native client binaries (O2): follow-on slices with no tasks here.
- `>>` append redirection (F49): not in the spec's v1 list.
- Dynamic command words (`$c args`, F43).
- Public interfaces for the spec's Pipe/Stage Connector and Script Interpreter. They stay internal in v1, since nobody needs to replace them yet. The transport seam is C1's `ProtocolHandler`. They can be promoted to `spi` later without a break. This departs from the spec's "every moving part is an interface", as the owner decided (D23).
- The library survey the spec asks for before committing (O3). It is the owner's call, not agent work.

## Runs this plan would take

30 runs if every node launches: 27 tasks, C1 and I1, plus the independent review of C1. The tiers are 1 trivial, 9 small, 17 medium and 2 large. Nothing is launched until the owner says yes to each.
