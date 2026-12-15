# Besh public API

The `io.github.dimipaun.besh.api` and `io.github.dimipaun.besh.spi` packages (module `besh-core`) are the versioned public API. Only the owner-approved tasks change them. This page states what each interface guarantees; the Javadoc has the signatures.

## Records and commands (`api`)

| Type | Guarantee |
| --- | --- |
| `Record` | An ordered map of field names to JSON values. Immutable. `Record.of(k, v, ...)` builds a structured record (odd argument count, a non-string name or a duplicate name is an `IllegalArgumentException`); `Record.text(line)` builds a text record: one `line` field with the text flag set, so a renderer prints it plainly (null is a `NullPointerException`). |
| `OrderedRecord` | The default `Record`. Copies its source map; nested values are not copied. Equal when fields, field order and text flag all match. A text record without a `line` field is rejected. |
| `ShellCommand` | `int run(Input, Output, Context)`; returns the exit status, 0 for success. Options are bound by picocli before `run`. |
| `Input` | One stream, two views: `read()` gives records, `readLine()` gives text (a structured record becomes one compact JSON line). Both return null at the end. Empty at the head of a pipeline. |
| `Output` | `emit` (record) and `print` (text line) go down one ordered stream. Both return false once downstream wants no more, and the producer must then stop. `err` is a separate channel. |
| `Context` | The authenticated `user()` (never taken from variables), the script `variables()` (data, never authority), `isCancelled()`, `limits()` and `deadline()` (so built-ins enforce buffered-row and regex limits), `expressions()`, `staged()`, `rawArgs()` (typed argument values of this stage's command; picocli itself binds strings, and anything not a string is bound as compact JSON, F46) and `runBlock(block, bindings, output)` for `each` bodies. |
| `Block` | Opaque handle to a parsed block; keeps the syntax tree internal (F41). |
| `StagedObjects` | The calling user's staged objects: the only files built-in commands may reach (D22). Convention (T9): the interpreter replaces an `@path` argument with the name of a staged object holding that upload (`./users.csv` is never a valid name), and `> @path` writes to an interpreter-chosen valid name delivered later by a `file` event; commands never see the original path. Writes count against the staged-object limits. |
| `@Accepts`, `@Emits`, `InputKind`, `OutputKind` | Coarse stream kinds `NONE`, `TEXT`, `RECORDS`, `ANY` (F28). Absent means `TEXT` (plan T11), not `ANY`. |
| `@Confirm("prompt")` | The planner turns each annotated command into a confirm item (F38). |
| `CommandRegistry`, `CommandInfo`, `CommandProvider` | The registry lists each command's name, options (names, description, declared values), kinds and confirm prompt, and `instantiate(name, args)` returns a bound command. Providers are registered explicitly or found with `ServiceLoader` (D17). |
| `ExpressionEngine` | Compiles a filter expression to a `Predicate<Record>`. `$name` and `$name.field` are read from the variables; values are never spliced into the text (D8). `matches` stays bounded by `Context.limits()` and `Context.deadline()` (F25). |
| `Executor` | `execute(List<Stage>, Output, pipefail)`; each `Stage(command, context)` carries its own context, and cancellation reaches the other stages by wrapping their `Context`. Status is the last stage's, or the first non-zero with `pipefail`; 124 when the time limit cancels it. |
| `ShellService`, `ResultSink`, `Completer`, `Completion`, `Candidate` | `prepare` plans without running and returns `Ready`, `Invalid(message, line, column)` (parse or plan error, the 400 case), `Denied` (unknown and denied commands look the same; decided before any missing item, F50) or `Missing` (uploads, variables and confirmations; confirm items only when nothing else is missing, F38). `confirmed` is true only after the protocol layer verified an HMAC token bound to the request (F17, F44). `run` plans again and executes nothing unless `prepare` would return `Ready`; interrupting the calling thread cancels the run (F21). It reports to a `ResultSink`: records, errors, file downloads, and one final `end`. `complete` returns a `Completion(candidates, localFile)`: candidates for commands the user may run, and `localFile` true after `@` (a client-side file belongs there; no candidates). `ResultSink.record` returning false means the producer must stop and the run ends early. |

## Host interfaces (`spi`)

| Type | Guarantee |
| --- | --- |
| `Authenticator` | Reads transport credentials only and returns the user, or empty (F11). |
| `Authorizer` | Plan-time `mayRun(user, command)` runs for every command in a script, including inside blocks and substitutions, and the same filter serves completion. Run-time `mayRun(user, command, args)` runs just before each command with resolved arguments (F10, F41). Shipped default denies everything. |
| `Auditor` | One `RequestEntry` (shell exit status, not HTTP; duration) per request, including a request refused at prepare, which the core audits with the denial and one `CommandEntry` (status, duration) per executed command with resolved arguments (D10). |
| `Limits` | Every bound in F25, F40 and F45: body size, header count, script length, `Var` and literal nesting depth, pipeline depth, loop iterations, execution time, output bytes, regex input length, capture and variable size, buffered rows, staged-object size, staged objects and bytes per user, concurrent requests per user and in total. Every limit fails closed with a clear error. |
| `ContextPropagator` | Wraps each stage's `Runnable` so host thread-bound state follows it. A host transaction does not span stage threads (D13). |
| `FileStager` | Mints upload and download targets, validates handles, opens uploads for reading, opens (`open`) and lists (`names`) a user's named staged objects (names validated: no `/`, `..` or control characters; never another user's namespace), creates objects for writing (`> name`, `> @path`; names validated like `open`'s), and serves the credential-less staging endpoint: `storeUpload(handle, body)` (write-once, F44) and `openDownload(handle)` take user, direction and expiry from the signed handle (F47). Other calls take the user, and a handle binds user, direction and expiry; a cross-user, wrong-direction or expired handle gets a `SecurityException` (F9, F39, F47). |
| `Renderer` | Turns a list of records into text for `Render: text` requests. |

`BaseCommand` is not in this change; it joins `api` in a later task.
