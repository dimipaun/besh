# Changelog

Changes a host can notice, for `besh-core` and `besh-http`.

## 0.4.0 (unreleased)

Every public method and constructor of 0.3.0 is still there.

### Check before you upgrade

- **`time` is now a keyword.** If you have a command or an alias named `time`, scripts must call it in quotes, as `'time'`, or as `time''` when it stands without arguments in front of a pipe. Without quotes, `time` measures the command after it.
- **Users can start jobs by typing `&`**, if you set a `Detacher`. Before, only a client that sent `Detach: true` could. The script is checked and confirmed in the same way, and your `Detacher` gets it without the `&`. Without a `Detacher`, `&` is still a 400.
- **Update clients first.** `besh-client` before 0.3.0 starts a job for `cmd &` but does not show its id. Move to `besh-client` 0.3.0 before you upgrade the server. A client of your own must show the id of a `detached` event also when it did not send `Detach: true`.
- **An exhaustive `switch` may not compile.** `Token.Type` has a new constant, `AMPERSAND`, and `Node` a new case, `Node.Time`: add them.

### New

- **`cmd &` runs a command in the background**, the same as sending `cmd` with `Detach: true`. The `&` must end the script and follow one statement; it cannot be used with `@path`. See "Background runs" in [docs/embedding.md](https://github.com/dimipaun/besh/blob/main/docs/embedding.md).
- **`time cmd` tells how long a command or pipeline took.** When it ends, also after a failure, a message such as `real 12.345s` goes to the error channel. The output and the status do not change.

## 0.3.0 (2026-12-27)

Every public method and constructor of 0.2.0 is still there, and nothing changes for clients that do not send the new header.

### New

- **A repeated request does not run twice.** A client can give each request an id in the HTTP header `Besh-Request-Id`; a second request with the same id is a 409 and does not run. Browsers can repeat a request by themselves when a connection breaks. Requests without the header work as before. If something in front of besh answers the CORS preflight or filters request headers, let this one through. The ids are kept for 10 minutes in the memory of one process: see "Repeated requests" in [docs/embedding.md](https://github.com/dimipaun/besh/blob/main/docs/embedding.md).

## 0.2.0 (2026-12-26)

Every public method and constructor of 0.1.0 is still there. The first list is ordered by how likely you are to notice the change.

### Check before you upgrade

- **A bad argument is found before anything runs.** Arguments known before the run are checked for the whole script first. An error is a 400 with the position, and nothing runs; 0.1.0 answered 200 and ran the commands before it. The audit has one request entry with status 2 and no command entries, where the request entry used to have the status of the run, for example 1. This includes code that would not run: `cmd --bogus || echo no` is now refused. Correct such scripts. If a converter looks up what an earlier command creates, do the lookup in `run` instead.
- **Commands are created and bound while planning too**, and the authorizer's `mayRun(user, command, args)` is asked then: several times per request, also for commands that never run. Remove side effects from constructors, setters, converters and that check.
- **Aliases work.** `@Command(aliases = ...)` was ignored; now an alias runs its command, and the authorizer and the audit see the command's own name. An alias that equals another name or alias, also a built-in's (`sort`, `test`, `count`...), makes `build()` fail: remove it, or rename the built-in with `renameBuiltin`.
- **Registration errors come from `build()`**, not from `ShellBuilder.command(...)` or `commands(...)`: an invalid command class, or a name that is taken. Move any `catch` or test that expects them.
- **Interactive options and parameters never read standard input.** With `interactive = true` and no value, 0.1.0 prompted on the server's console. Now the value must be in the script, where it is audited, so do not ask for passwords this way. `build()` fails where picocli makes this impossible, for example in an `@ArgGroup`: remove `interactive` there.
- **Besh no longer interrupts the thread that calls it** when a client leaves a silent run. It asks `ResultSink.cancelled()` about every 100 ms and stops its own thread. If you wrap a `ResultSink` or an `EventSink`, forward `cancelled()` or `abandoned()`: the default is false, and such a run would go on. Interrupting the calling thread yourself still cancels the run.
- **Planning has its own time limit**, also `maxExecutionTime`. One HTTP request plans twice, so it can take up to three times the limit: check your proxy and client timeouts. Interrupting the thread that called `prepare` now stops planning.
- **`nounset` asks for the right variables.** `${x.f}` with no `x` is now a 428 for `x`, not an error while running, and `$?` no longer gives a 428. A client that answers 428 needs no change.
- **An old picocli no longer works.** Besh is built with picocli 4.7.7. If your build forces an older one, `build()` can fail with `NoSuchMethodError` (4.3.1 does; 0.1.0 worked with it). Use 4.7.7.
- **An attached value never becomes another option.** If the value of `--opt` is optional, `--opt=--all` used to switch on `--all`. It is now an argument error, and so are `--opt=--` and `--opt=` with the name of a subcommand. A group of short options that ends in `=`, such as `-vo= x`, is an error too. Write the options as separate words.
- **Code that uses the protocol classes may not compile.** `Event` has a new case, `Detached`: add it to an exhaustive `switch`. `ScriptRequest` has an eighth component: add it to a record pattern. `DefaultProtocolHandler` has a second constructor with seven arguments: cast a literal `null` in the seventh place.
- **The argument check gets its own copy of the list.** An `Authorizer` that edits it no longer changes what the command gets. To change arguments, use a `ParsePolicy`.

### New

- `ConfirmWhen`: a command asks for confirmation only for some of its options. `@Confirm` still asks every time. The new status 125 means that such a command was refused while running, because the user was not asked, or because a value computed while running looked like an option.
- `ShellBuilder.parsePolicy(ParsePolicy)`: adjusts the option parser for your own commands, rewrites old spellings before the authorizer sees them, and chooses the text of a parse error. Some settings change what your argument rules must check.
- `ShellBuilder.renameBuiltin(from, to)`: gives a built-in, except `each`, another name, so that your command can have it. Review the authorizer rules of both names: a rule that allowed the built-in now allows your command.
- `Besh.handler()`: serves besh from a server you already have.
- `Besh.detacher(Detacher)`: a script sent with the new `Detach: true` header line is checked and confirmed, then handed to you to run in the background. The client gets a new `detached` event with your id for the job. Without a `Detacher` the line is a 400. A detached script has two request entries in the audit: one with status 0 when it is ready to be handed over, which stays if the `Detacher` then fails, and one for its later run.

[docs/embedding.md](https://github.com/dimipaun/besh/blob/main/docs/embedding.md) says how to use them.
