# Embeddable Server-Side Shell for Java: Design Notes

## Vision

An open source Java library that lets a host application expose a bash-like shell as an administrative backdoor. A local CLI relays commands over a single endpoint; the server parses and executes them. Instead of designing and versioning a REST endpoint per admin operation, the application's own internals become the command vocabulary. The goal is the spirit of Unix (small composable commands, pipes, exit codes, variables, flow control), re-grounded in what a Java server actually has, not a faithful bash clone.

**Working name: Besh**, for backend shell. Tagline: the bash for your backend. Jash was the first choice but is already used by a JBang library for running external processes.

## Starting Point

Today the system is a REPL: each command is interpreted individually, with arguments and switches parsed by picocli (migrated from args4j). There are roughly 50 commands, some large. Output goes through a printf-style `out` function, so structure is lost at formatting time. Text came first because the author is the main user; any JSON output may be patchy and should be audited. There is no composability yet: no pipes, ifs, loops, or variables.

## Goals

- Keep a human-friendly text experience at the terminal.
- Add composability: pipes, variables, conditionals, loops.
- Keep the command interface tiny so adoption is easy.
- Make security first-class, since this is a god-mode console.
- Keep the core free of any one application's specifics.

## Non-Goals (for now)

- Job control (background jobs, attach and detach). The shell is an admin tool and should not be loaded with many concurrent tasks. This is a possible later refinement.
- File descriptors and other low-level Unix concepts with no Java server analogue.
- Being faithful to bash syntax beyond what is useful.

## The Pipe Contract

The unit flowing between stages is a **record**: an ordered map of field names to values. Plain text is the degenerate case, a record holding a single string line. This borrows the key idea from PowerShell (typed objects in the pipeline) while keeping text as a first-class rendering.

Each command receives a stream of records and emits a stream of records. Rendering is separate: a default renderer turns records into human-friendly text or tables at the terminal, and a JSON renderer turns them into JSON. A pipe passes the underlying records, not text, so filtering and projection (a built-in jq-like capability) need no parsing.

### Push Model with Bounded Queues

Existing commands already work in push style: they call `out` whenever they have something. The new `emit` call hands a record to the next stage. Between stages sits a small bounded queue, so a fast producer blocks when a consumer falls behind, giving back-pressure. Each stage can run on its own thread; virtual threads make this cheap. Since most commands are quick, a synchronous fallback where `emit` directly invokes the next stage is also viable.

### Early Termination

When a downstream stage has had enough (for example `head`), `emit` signals cancellation, via a return flag or a lightweight exception, so the producer's loop ends instead of pushing records nobody wants.

### Migration Path

Keep the old `out` working as a fallback that emits a single-string text record. Migrate commands in batches, starting with the list-style commands that return collections, since they gain the most from pipes. Status-only commands can stay as text for a long time. A mechanical refactor across about 50 commands is a good fit for AI-assisted tooling.

## Streams and Exit Status

- **Standard output:** the record stream between stages.
- **Error channel:** a separate stream, so errors never pollute the pipe. The client displays it distinctly.
- **Exit status:** each stage has one. The pipeline's status is the last stage's, as in bash, with an optional mode that fails if any stage fails.

## Command Declarations

Each command declares, in a very small way, what it accepts as input (nothing, text lines, records, or a specific record shape) and what it emits. Start coarse, such as "text lines" or "any record", and tighten over time. The shell uses these declarations to reject a bad pipeline before running anything, for example piping into a command that ignores its input.

## Long-Running Commands and Transport

Today a long command can time out because the call is a single request and response. With a streaming response (server-sent events, chunked HTTP, or a websocket), a slow command simply keeps emitting records and the client sees live progress. The transport should be pluggable so embedders can choose REST, websockets, SSH, or something else. Cancellation (the user pressing control-C) must interrupt the running pipeline on the server and let the queues unwind.

## Local Files and Objects

The server cannot see the client's files, so the server finds the file references and the client supplies the files.

Parsing happens only on the server. The client never parses the shell language, because a client may be written in Node, Go, or anything else, and a second parser would drift from the real one. Local files are resolved through a short exchange instead:

1. The client sends the command or script as typed.
2. The server parses it. If it finds at-sign file references that it does not yet hold, it executes nothing and answers with status 428 and a body listing what is missing, as described in the client-server protocol section.
3. The client uploads those files to staging and resends the request with their handles.
4. The server runs the pipeline.

A command with no local files costs a single round trip; only commands that use files pay for the extra exchange. Two rules keep it safe: the server detects references at parse time, before any stage executes, and the client uploads only a path that literally appears in what the user typed, so a server cannot ask for arbitrary files.

- **Staging:** when the server asks for a file, the CLI uploads it to a temporary object store with a short expiry and sends back an object handle or URL. The server resolves the reference to that object.
- **Explicit syntax:** an at-sign followed by a path marks a local file to upload, following the curl convention. Nothing is guessed from whether a string happens to match a path on disk.
- **Here documents:** content is already inline in the script, so it can ship as-is, or be staged the same way if large.
- **Output redirection:** redirecting to a local file means the server produces an object and the CLI downloads it and writes it locally.
- **Scripts:** a whole shell script can be run, with here documents sent inline and file references resolved through the same exchange.

## Security

Anyone embedding this will ask about security first, so it is built in from the start:

- Authentication hooks supplied by the host application.
- Per-command permissions, with a deny-by-default option.
- Audit logging through a pluggable auditor: one entry per pipeline, recording the line as typed, who ran it, and the final exit status. The host's existing audit log plugs in as the implementation.
- Limits on pipeline depth, output size, and execution time.

## Library Shape

- **Core engine:** tokenizer, pipeline planner, executor, queues, renderers. Uses picocli for per-command argument parsing, so it does not reinvent subcommands, options, or help text.
- **Small client:** line editing, local file staging, output rendering.
- **Host application:** supplies the commands and the security hooks.
- Before committing, do a quick survey of existing libraries (picocli, JLine, Spring Shell and similar) to confirm the gap.

## Phases

1. **Foundation:** record type, `emit`, bounded-queue pipes, error channel, exit status, command declarations, renderers.
2. **Migration:** convert the high-value list commands to emit records; keep `out` as a fallback; audit JSON coverage.
3. **Streaming transport:** chunked or event-stream responses and cancellation.
4. **Language layer:** variables, conditionals, loops, and scripts on top of a working pipeline executor.
5. **Client features:** local file staging, here documents, output download.
6. **Later refinements:** job control, additional transports, richer type declarations, and an MCP adapter.

## Open Questions

- How patchy is the existing JSON output, and how many commands print strings directly?
- Whether output redirection to a local file uses the same at-sign path form.
- Synchronous push versus threaded stages as the default executor.
- The name: Besh is the working name. It sounds close to bash when spoken, so revisit it if that causes confusion.

* Session state: variables must live somewhere between commands, so the server needs a session, which a plain REST call does not provide. Settled: the server stays stateless and the client carries the variables in request headers, as described in the client-server protocol section.
* Thread context: if stages run on their own threads, anything thread-bound, such as the security context or a database transaction, does not follow automatically. How is it propagated?
* Failure mid-pipe: if a middle stage fails after earlier stages have already changed things, what gets cancelled, and is a dry-run mode worth having?
* Interactivity: tab completion and confirmation prompts both need a round trip to the server. Completion is settled in the client-server protocol section. Confirmation prompts are still open.

## Extension Points

Every moving part of the library is an interface with a sensible default implementation, so embedders can replace any piece without forking the core.

| Interface | Responsibility | Default |
| --- | --- | --- |
| Command | Declares its name, accepted input, emitted output, and runs against an input stream and an output sink. Wraps a picocli command. | Annotation-based adapter over picocli |
| Record | The unit that flows through pipes: an ordered map of field names to values, with plain text as a one-string record. | Ordered map implementation |
| Pipe or Stage Connector | Moves records between stages, applies back-pressure, and propagates cancellation. | Bounded blocking queue |
| Executor | Decides how stages run: on the calling thread, or each on its own thread. | Synchronous push, with a virtual-thread option |
| Renderer | Turns records into output for a given audience, such as a text table or JSON. | Text table renderer and JSON renderer |
| Transport | Carries commands to the server and results back, including streamed output and cancellation. | Single HTTP endpoint with chunked responses |
| Authenticator | Establishes who is running the command, using the host application's identity system. | Host-supplied, no built-in default |
| Authorizer | Decides whether a given user may run a given command with given arguments. | Deny by default |
| Auditor | Records every command with user, arguments, timing, and exit status. | Logging-based auditor |
| File Stager | Issues short-lived upload targets, such as signed URLs, so the client uploads straight to object storage. Resolves staged objects for the server and issues download links for output objects. | In-memory store for testing, host-supplied for production |
| Command Registry | Discovers and looks up the commands available to a session. | Classpath scanning and explicit registration |
| Script Interpreter | Parses and evaluates variables, conditionals, and loops over the pipeline executor. | Added in the language-layer phase |

### Design Rules for Interfaces

- Keep each interface small, ideally a handful of methods, so replacing one is a quick job.
- The core depends only on the interfaces, never on a specific implementation or on the host application.
- Every interface ships with a default that works out of the box, so a first demo needs almost no configuration.
- Defaults for security are conservative: no command runs unless an Authorizer allows it.
- Interfaces are versioned and documented as the public API; anything else stays internal and can change freely.

With this in place, two earlier open questions are settled by design: synchronous versus threaded execution, and which transport to use, are both the embedder's choice.

## Shell Grammar

The grammar keeps the spirit of sh in a small core: pipelines, lists, redirection, variables, and flow control, with structured records as first-class citizens.

### Pipelines and Lists

- A **command** is a name plus arguments, with single and double quoting as in bash. Arguments are parsed per command by picocli.
- A **pipeline** is commands joined by the pipe character.
- A **list** joins pipelines with a semicolon (sequence), a double ampersand (run next only on success), or a double pipe (run next only on failure), all driven by exit status.
- **Redirection:** the greater-than operator sends output to a file or object, and the less-than operator reads input from one. Local file references are staged by the client as described in the local files section.
- **Here documents** supply inline input and travel inline with the script.

### Text and Records Together

The pipe carries records in-process and supports both structured and unstructured data. Commands declare whether they take and produce text lines or records, and the planner checks every pipe before running.

- Records rendered to text and text wrapped as a single-field record work as an automatic fallback, but the preferred approach is explicit converters visible in the pipeline.
- A mismatch that makes no sense, such as piping into a command that accepts no input, is rejected at planning time, with an error that suggests the converter to insert.
- **Wire format:** newline-delimited JSON (NDJSON, one JSON object per line) at the edges: server-to-client streaming and `echo` input. Redirects to files write a text record as a plain line when that is safe (not blank, not starting with `{`, no line break) and otherwise as its JSON form; structured records stay JSON lines. `\r\n` and a lone `\r` end a line wherever the engine splits lines: staged files and uploads (`<`, `cat`), `t2r` input (`--csv` splits only at line ends outside quotes, so cells that `r2t --csv` quoted around a line break round-trip), and unquoted line breaks in a script (each is one newline). One difference from before: other `t2r` modes read `r2t --template` (or any plain text) output holding a raw line break as several lines. Quoted script content is kept byte for byte, as in bash, with one exception: inside double quotes a backslash followed by a line end (LF, CRLF or a lone CR) continues the line and the pair is dropped. Single quotes have no escapes. Between stages in the same JVM, record objects pass through the queues directly, with no serialization.

### Sources and Converters

| Command | Role |
| --- | --- |
| echo | Injects input into a pipe. Takes a quoted string, which becomes a text record, or a record literal, which becomes a structured record. |
| cat | Reads a file or staged object as text lines. Always emits text. |
| t2r | Text to record. The format is an option: CSV, JSON, a delimiter, or a pattern. A quoted CSV cell with a line break inside a staged file (`< @f`, `cat @f`) is cut at that break by the line reader before `t2r --csv` sees it (a bogus record and "unterminated quote"); multi-line quoted cells survive only inside one text record. With no option it splits each line on whitespace, as awk does, into fields named f1, f2, f3. An option names the fields or takes the names from a header line. |
| r2t | Record to text. The format is an option: CSV, JSON, or a template. With no option it writes one compact JSON line per record, matching the default rendering. |

Example: cat a CSV file, pipe it to t2r with the CSV option, then pipe the records into any record-aware command. Because each stage declares its input and output, the planner can verify the whole chain first.

Two general converters replace a family of per-format commands. A new format is a new option on an existing command, which makes formats a natural plug-in point. Names such as from-csv and to-csv, used elsewhere in these notes, can exist as optional aliases.

### Built-in Record Toolbox

Small, record-aware versions of the classic Unix filters, so external tools are rarely needed:

- **select:** pick or rename fields, like cut.
- **grep, with an expression flag:** filter records; `where` is an alias for the expression form.
- **sort, uniq, head, tail, count:** take a field name when given records.
- **group or aggregate:** count or sum by a field, a poor man's SQL.
- **get:** reach into nested values, in the spirit of jq.

**each** is the iterator of the toolbox, a record-aware xargs. It runs a small block once per incoming record, with that record bound to a variable, and whatever the block outputs continues down the pipe. It is in the first version. The bash idiom of piping into `while read` can be supported later for compatibility.

### Naming Principle: Familiar Names That Adapt

Keep the familiar Unix names for muscle memory, and let them adapt to their input type. `grep` is the clearest case: with a plain pattern it matches the rendered text of each record, so it works on structured data too; with the expression flag it evaluates against fields. `sort`, `head`, `tail`, and `uniq` are polymorphic in the same way. The rule is explicit so flags never blur: a plain pattern means text match, the expression flag means field match.

### Filter Expressions

A tiny built-in expression language for field filtering: field names, comparisons, `and`, `or`, `not`, and a few string operators such as `contains` and `matches`. For example, `status == "active" and age > 30`. It sits behind an interface so other engines, such as jq or SpEL, can be plugged in.

### Variables and Flow Control (Still Open)

- Assignment with `name=value` and reading with a dollar sign; command substitution to capture output into a variable.
- `if`, `while`, and `for`, in bash style, with `for` iterating naturally over a list command's records.
- Open question: whether variables are string-only or hold records and lists of records. The current lean is that a variable holds a list of records, with a plain string as the one-field case, matching how the pipe treats text.

### Conditions and Exit Status

`if` and `while` run a pipeline and look only at its exit status, exactly as in Unix. There is no separate record-condition syntax in the control flow itself.

- **grep** follows the Unix convention: status zero if anything matched, one if nothing did, with a quiet flag to suppress output. Testing a stream for a condition is done by piping into grep, as in bash.
- **test** is a first-version command for comparing values, such as checking whether a variable exceeds a number. It reuses the same expression language as grep's expression form and reports the result through its exit status.

## Record Literals: Syntax Examples

Records are first-class values with their own literal syntax, parsed by the shell grammar itself. A brace-delimited JSON object is a record, and square brackets make a list. Plain quoted strings are always text, so the two are never confused, and a malformed literal fails at parse time before anything runs.

### Text versus record

```
echo 'hello'                         # text line
echo {"name": "alice", "age": 31}    # record, parsed at parse time
```

### Same characters, two meanings

```
echo '{"name": "alice"}'    # text line that happens to look like JSON
echo {"name": "alice"}      # actual record
```

### Piping literals into the toolbox

```
echo {"name": "alice", "age": 31} | select name
echo [{"n": 1}, {"n": 2}, {"n": 3}] | grep --where 'n > 1'
```

A list literal emits one record per element, which makes small test inputs easy to write.

### What may flow through a pipe

The pipe carries records only. Every element passing between stages is a record, never a bare scalar and never a bare array. If a list is needed in the stream, it is a field inside a record, such as a record with a `tags` field holding an array.

- **Top-level array of records:** as a convenience, it is expanded into one record per element, as in the `grep` example above.
- **Anything else bare:** a lone number, string, boolean, null, or an array of scalars used as a pipeline source is a parse-time error, with a message saying pipe elements must be records.
- **Plain text:** a text line is a record with one conventional field, so text commands keep working.
- **Variables and arguments:** these are not in the pipe, so they can hold any JSON value: strings, numbers, booleans, null, arrays, and nested objects. A literal of any JSON type is valid there.

The benefit is that every stage knows exactly what it receives, field access always works, and each converter has one job: turn something into records.

### Variables and interpolation

```
user={"name": "alice", "role": "admin"}
echo {"who": $user.name, "when": $(date)}
```

Variables hold records, fields are read with dot syntax, and variables and command substitutions can be interpolated inside a literal.

### Explicit spread and split

```
for u in $(list-users); do echo $u.name; done
audit-log ...$ids                      # spread a list into separate arguments
audit-log ...$(split ',' "$csv")        # split a string first, then spread
```

Nothing is split implicitly. Three dots spread a list you already have into separate arguments, and a separate split step chops a string first.

### Parse-time errors

```
echo {"name": "alice", "age": }     # error: expected value after ':' at column 28
```

### Lexer rule

A brace at the start of an argument, followed by a quoted key, begins a record literal. Brace expansion is not supported, so this does not conflict with anything planned.

## Bash Feature Scope

Start minimal and expand over time. Features fall into three buckets.

### First version

Pipes, lists with semicolon and the and-or operators, quoting, variables with dollar expansion, command substitution, output and input redirection, `if`, `for`, `while`, exit codes with the last-status variable, comments, basic script files, a test command for conditions, and the each command.

### Second round

Subshells, which are cheap and mostly about variable scoping; functions; here documents; the stderr redirect; default-value expansion; `case` statements; and globbing against server-side objects.

### Probably never

Background jobs, process substitution, arrays and associative arrays, arithmetic expansion, traps and signals, and file descriptor juggling. Most assume Unix processes or are the job control that was parked.

## Quoting and Expansion Rules

- **Single quotes:** fully literal, nothing expands, exactly as in bash.
- **Double quotes:** group text into one argument and expand variables, the dollar-brace forms, and command substitution. Backslash escapes work inside them; a backslash followed by LF, CRLF or a lone CR continues the line (all three are dropped), while `\\` followed by a line end is a backslash and a real line end.
- **Known difference from bash:** a backslash-newline (`\<LF>`, `\<CR>`, `\<CR><LF>`) continues a line only between words. Inside an unquoted word it does not join the word: `echo a\<LF>b` is `echo a\` followed by a command `b` (bash prints `ab`). Fixing it means changing the lexer's word scan and its escape handling together, so it is documented, not fixed.
- **No implicit word splitting:** a variable expands to exactly one argument. This deliberately removes a whole class of bash quoting accidents.
- **Explicit spread:** three dots before a value turn a list into separate arguments, as in Java varargs.
- **Explicit split:** a split operator chops a single string on whitespace or a delimiter, and can be sugar for the `parse` converter so there is one mechanism underneath.
- A dollar-single-quote form for newlines and tabs can wait.

## Command Interface

A command stays a picocli-annotated class and implements one method that receives an input, an output, and a context, and returns an exit status. Declarations of what it accepts and emits are annotations, matching picocli's style.

```java
@Command(name = "list-users")
@Accepts(InputKind.NONE)
@Emits(OutputKind.RECORDS)
public class ListUsers implements ShellCommand {

    @Option(names = "--role") String role;

    @Override
    public int run(Input in, Output out, Context ctx) {
        for (User u : users.findByRole(role)) {
            if (!out.emit(Record.of("name", u.name(), "role", u.role()))) {
                break;              // downstream has had enough
            }
        }
        return 0;
    }
}
```

### The three parameters

| Parameter | What it offers |
| --- | --- |
| Input | The incoming stream, viewed as records or as lines. Empty for a command at the head of a pipeline. |
| Output | `emit` for a record, `print` for a text line, and a separate error sink. `emit` reports when downstream wants no more. |
| Context | The authenticated user, session variables, and a cancellation check. |

### One stream, two views

There is a single stream between stages, not one for text and one for records. Separate streams would lose the ordering between text and records and double the plumbing in every pipe. The only truly separate stream is the error channel.

- A text line travels as a record with a single field named `line` holding the text, flagged as text so the renderer prints it plainly instead of as a one-column table.
- On output, `print` wraps its text as such a record; `emit` sends a structured record. Both go down the same stream, in order.
- On input, a command can read records, or read lines, in which case each record is handed over as its text.
- The accepts and emits annotations describe which kind of record a command consumes and produces. The planner uses them to check each pipe and to suggest a converter, such as from-csv, when the kinds do not match.

### Default rendering from records to text

When a command that emits records feeds a command that expects text, a default rendering applies automatically, with no converter needed.

- **Between commands:** each record becomes one compact JSON line. It is lossless, predictable, and easy to grep. This is what a plain-pattern grep matches against.
- **At the terminal:** the default is the human-friendly table. A table must see all rows to size its columns, so it is used only at the end of a pipeline, never between stages.
- **A specific shape:** pipe through to-csv or format explicitly.
- **Text to records stays explicit:** a text line only becomes real fields through a converter such as from-csv or parse. Without one it remains a single `line` field.

### Backwards compatibility through the base class

The existing commands extend a common base class, which becomes the adapter. It implements the interface, holds the input, output, and context as fields set before the command runs, and keeps the existing printf-style `out` method working by forwarding it to `print`. An `emit` method sits beside it.

All existing commands keep compiling unchanged and produce text records. Each is then converted to `emit` one at a time, and its annotation changes from text to records when it is done. The library can ship its own optional base class of the same shape for embedders who prefer it over the bare interface.

## Lessons from Other Shells

The syntax stays as bash-compatible as possible, and the core starts at roughly the size of dash.

| Shell | Lesson | Status |
| --- | --- | --- |
| dash | Restraint: a small, precisely specified core is fast and predictable. Write the core language down so scripts never depend on extensions by accident. | Adopted as the starting point |
| zsh | Unquoted variables are not split by default. | Adopted |
| zsh | Context-aware completion with a description per option. picocli already knows each command's options and help text. | Later |
| Nushell | Error messages point at the exact position in the line and say why. The parser tracks the position of every token from the start, since this is hard to retrofit. | Adopted |
| Nushell | `each`, a per-record iterator command. | Adopted, first version |
| Nushell | Format detection: opening a file picks the converter from its extension. | Left out of the core |
| Nushell | `describe`, which shows the fields and types coming down the pipe. | Adopted |
| Nushell | Cautionary: dropping bash syntax costs adoption. | Keep bash syntax |

cat always emits text. Turning text into records goes through an explicit converter such as from-csv, which is the preferred form. A separate open command that detects the format, or an explicit format flag on cat, could be added later as a shortcut.

### Comments

A hash sign starts a comment that runs to the end of the line, as in bash, but only where a new word could begin. A hash inside quotes, in the middle of a word, or inside a string in a record literal is an ordinary character. Scripts are sent to the server as written; the client does not strip comments.

## Client-Server Protocol

The client sends one stateless POST per command or script, and the server holds nothing between requests. The body is shaped like an email: headers, a blank line, then the script exactly as typed.

```
Var: env="staging"
Var: limit=50
Var: owner={"name": "alice", "role": "admin"}
Set: errexit nounset
File: ./users.csv=https://storage.example.com/staged/abc123
File: ./out.log=/dev/null

cat @./users.csv | t2r --csv --header | grep --where 'role == $owner.role' | head -n $limit
```

### Headers

| Header | Purpose |
| --- | --- |
| Var | An input variable for the script, as name and value. The value is JSON, so a variable can hold a string, a number, a record, or a list on one line. |
| Set | Flags in the manner of the bash set command, such as fail on the first error and fail on an undefined variable. |
| File | Maps a local file name used in the script to where the server finds it: a URL, or a special target such as /dev/null. |

### Resolve and resend

The server parses the script, finds the file references and variables, and looks them up in the headers.

1. If everything resolves, the server runs the script and streams the output.
2. If something is missing, the server runs nothing and answers with status 428 Precondition Required. The body describes each problem and, for a missing file, where to upload it.
3. The client uploads the files, adds the missing headers, and posts again.

```json
{
  "missing": [
    {"kind": "file", "name": "./users.csv", "upload": "https://storage.example.com/upload/xyz"},
    {"kind": "variable", "name": "limit"}
  ]
}
```

Status 428 is used only for this case, so a client never confuses it with a syntax error, which is a 400 carrying the position of the error. Because the response supplies the upload URL, the client needs no storage credentials. An undefined variable is reported only when the fail-on-undefined flag is set. The client still uploads only paths that literally appear in what the user typed.

### Direct uploads with signed URLs

File bytes never pass through the shell server. For each missing file, the server asks the file stager for a short-lived signed URL pointing at one object in a staging folder, and returns it in the 428 body. The client uploads straight to cloud storage, then reposts with a File header naming the staged object.

- **Google Cloud Storage:** a signed URL scoped to a single object, valid for minutes. For large files such as video, the signed URL starts a resumable upload, which sends in chunks and continues after a network drop.
- **A whole folder:** where one token for many files is preferable, a downscoped credential limited to the staging path prefix does the same job.
- **Cleanup:** a lifecycle rule on the staging bucket deletes staged objects after a short period, such as one day.
- **Other clouds:** the file stager interface hides the provider, so presigned URLs on S3 or shared access signatures on Azure plug in the same way.
- **Reading:** the server streams the staged object from storage when the pipeline runs, so large files are never held in memory.

The same mechanism works in reverse for output: the server writes a result object and returns a signed download URL for the client to fetch.

### Variables across interactive commands

The server is stateless, so the client carries the session. Each response ends with the final exit status and the final values of the variables. The client keeps them and sends them back as Var headers with the next command, so a variable set in one command is available in the next.

### Completion

Completion stays on the server, building on the existing endpoint where the client sends a prefix and the server returns candidates. The client sends the line, the cursor position, and the same headers as a normal request. The server parses as far as the cursor and answers according to the context.

| Cursor position | Candidates |
| --- | --- |
| Start of a line, or after a pipe, semicolon, or and-or operator | Command names the user is allowed to run |
| After a dash | The command's options, with their descriptions, taken from picocli |
| An option's value | The allowed values, where the command declares them |
| After a dollar sign | Variable names, taken from the Var headers |
| After a dot on a variable | Field names of the record the variable holds |
| After an at-sign | No candidates: the server answers that a local file belongs here, and the client completes the path from the local disk |

The request is stateless like any other, and only names of commands the caller may run are offered.

### Streaming responses

Results stream back over chunked HTTP as newline-delimited JSON, one line at a time as the pipeline produces them. Every line is a small JSON object whose type field says what it is.

```
{"type": "out", "record": {"name": "alice", "role": "admin"}}
{"type": "out", "record": {"name": "bob", "role": "viewer"}}
{"type": "err", "message": "warning: carol has no role"}
{"type": "out", "record": {"name": "dave", "role": "admin"}}
{"type": "end", "status": 0, "vars": {"limit": 50}}
```

| Type | Meaning |
| --- | --- |
| out | One record from the end of the pipeline. A text line is a record with the single field `line`. |
| err | One message from the error channel, in order with the output. |
| end | Sent exactly once, last. Carries the exit status and the final values of the variables. |

- The HTTP status is sent before any output, so 200 means only that the script was accepted and started. The end line is the real result.
- A response that stops without an end line was cut off, and the client reports it as such.
- The client loop is simple in any language: read a line, look at the type, then print the record, print the error, or finish.
- If the client closes the connection, the server cancels the running pipeline.
- The server flushes after each line, or at short intervals under heavy output, so slow commands show progress as they go.

### Still to settle

- The exact header names and the syntax for a name and value pair, including file names that contain unusual characters.
- Whether proxies between client and server buffer the stream, and whether an event-stream transport is needed as an alternative.

## Discoverability: the how Command

`how` takes a description in natural language and answers with the pipeline that accomplishes it. It builds a prompt from the command catalog, sends it to a language model, and prints the suggestion.

```
how "list the admin users created this week, newest first"
```

- **The catalog already exists.** picocli holds every command's name, options, and help text, and the accepts and emits declarations say what each command takes and produces. The prompt is assembled from those, plus a short description of the shell grammar.
- **Suggest, never run.** `how` prints the proposed pipeline with a brief explanation, and the user decides whether to run it. Nothing executes on the model's say-so.
- **Validate before showing.** The server runs the suggestion through the real parser and planner. If it does not parse, or a pipe does not type-check, the error goes back to the model for another attempt.
- **Respect permissions.** The prompt lists only the commands the caller may run.
- **Catalog only.** The prompt carries command descriptions, not application data.
- **Pluggable model.** The language model sits behind an interface, like every other part of the library, so embedders choose the provider. With none configured, `how` reports that it is unavailable.

`how` complements `describe`, which shows the fields and types flowing through a pipe, and the completion endpoint.

## MCP Adapter (Later Phase)

The shell can be offered to AI models through the Model Context Protocol by a thin adapter on the same engine, with no command written twice. The adapter is one more front end, beside the HTTP endpoint.

- **Two tools, not fifty.** The adapter exposes a run-script tool and a help tool. The model writes whole pipelines in one call, and the tool list stays small. Generating one tool per command from the picocli metadata remains possible for hosts that prefer it.
- **Nothing duplicated.** Command names, descriptions, options, and input and output kinds all come from picocli and the accepts and emits declarations already on each command.
- **A subset, by policy.** The full shell may reach every command while MCP exposes only some. Exposure is decided by the same authorizer that guards the shell: the MCP channel is a distinct caller, and the authorizer says which commands it may see and run. A host can drive this from an allowlist or from a marker on each command.
- **One filter everywhere.** Commands hidden from the MCP caller are absent from the help tool, from completion, and from the catalog that `how` builds.
- **Conservative defaults.** Nothing is exposed until the host allows it, and a read-only subset is the natural starting point.
- **Good fit for models.** Records come back as JSON, errors arrive on their own channel, and the exit status is explicit.

## Build and Release

The project lives on GitHub under the author's account, builds with Gradle, and publishes to Maven Central automatically when a release is tagged. The setup is done once; after that a release is a single tag.

### One-time setup

1. **Namespace.** Register on Maven Central's publisher portal. For a GitHub account the namespace is io.github followed by the account name, verified by signing in with GitHub. This becomes the group id.
2. **Signing key.** Create a GPG key and publish its public half to a key server. Central requires every artifact to be signed.
3. **Project metadata.** Each published module needs a name, description, project URL, license, developer, and source control details, plus a sources jar and a javadoc jar.
4. **Publishing plugin.** Sonatype has no official Gradle plugin for the portal, so use a community one. The Vanniktech Maven Publish plugin is the common choice: it builds the sources and javadoc jars, signs, and uploads in one task.
5. **Secrets.** Store the portal token and the signing key as GitHub Actions secrets. The build reads them from environment variables, so nothing sensitive is in the repository.

### Automated release

A GitHub Actions workflow runs on every push to build and test. A second workflow runs when a version tag is pushed: it builds, signs, publishes to Maven Central, and creates the GitHub release with notes.

### Modules

A multi-module Gradle build, with every module published under the same version.

| Module | Contents |
| --- | --- |
| core | Parser, planner, executor, record type, built-in commands, and the interfaces |
| http | The default transport: the POST endpoint, streaming responses, and completion |
| client | The command-line client with line editing and file upload |
| mcp | The MCP adapter, in a later phase |

### Before the first release

- The license is Apache 2.0, the usual choice for Java libraries. Add the license file and the license details in each module's metadata.
- Besh appears free on Maven Central. Still check GitHub for repositories of that name. No separate domain: the project stays on GitHub, and the io.github namespace needs none.
- Check these steps against Sonatype's current publishing guide and the plugin's documentation, since they were written from memory.
