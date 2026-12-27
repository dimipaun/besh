# Changelog

Changes a host can notice, for `besh-core` and `besh-http`.

## 0.2.0 (unreleased)

Every method and constructor of the 0.1.0 API is still there.

### Check before you upgrade

- **A bad argument is found before anything runs.** Arguments known before the run are now checked for the whole script first: a 400 with the position, and nothing runs, where 0.1.0 ran the commands before it. This includes code that would not run, so `cmd --bogus || echo no` is refused. A converter that looks up what an earlier command creates now fails; look it up in `run`.
- **Commands are created and bound while planning too**, several times per request and also when they never run. Constructors, setters, converters and `mayRun(user, command, args)` must have no side effects.
- **Planning has a time limit**, `maxExecutionTime`, besides that of the run. One HTTP request plans twice, so it can take up to three times the limit. Interrupting the thread that called `prepare` now stops planning.
- **An attached value never becomes another option.** `--opt=--all`, where the value of `--opt` is optional, used to switch on `--all`. It is now refused with `invalid arguments`; so are `--opt=--` and `--opt=` with the name of a subcommand.
- **`nounset` asks for the right variables.** `${x.f}` with no `x` now gives a 428 for `x`, not an error while running. `$?` no longer gives a 428.
- **Aliases work.** `@Command(aliases = ...)` was ignored. An alias now runs its command, under the canonical name for the authorizer and the audit. An alias that equals another name or alias, a built-in's (`sort`, `test`, `count`...) included, makes `build()` fail. For a clash with a built-in, use `renameBuiltin`.
- **Registration errors come from `build()`.** An invalid command class or a name that is taken used to throw from `ShellBuilder.command(...)` or `commands(...)`.
- **Interactive options and parameters never read standard input.** One with `interactive = true` typed without its value used to prompt on the server's console. It is now an ordinary argument that needs its value in the script, and `build()` fails where picocli makes that impossible, for example in an `@ArgGroup`.
- **The argument check gets its own copy of the list.** An `Authorizer` that edits the list it receives no longer changes what the command gets.
- **Besh no longer interrupts the thread that calls it** when a client leaves a silent run; it asks `ResultSink.cancelled()` about every 100 ms and stops its own thread. The default is false, so a class that wraps a `ResultSink` or an `EventSink` must forward `cancelled()` or `abandoned()`, or such a run is not stopped. An interrupt you send to that thread still cancels the run.
- **Source changes for code that uses the protocol classes.** The sealed `Event` has a new case, `Detached`, so an exhaustive `switch` over it no longer compiles. `ScriptRequest` has an eighth component, so a record pattern needs it too. `DefaultProtocolHandler` has a second constructor with seven arguments, so a literal `null` as the seventh needs a cast.

### New

- `ConfirmWhen`: a command asks for confirmation only for some of its options. `@Confirm` still asks every time. Status 125 means that a command was refused while running because nobody was asked, or because a value computed while running would have become an option.
- `ShellBuilder.parsePolicy(ParsePolicy)`: the host adjusts the option parser, rewrites old spellings before the authorizer sees them, and chooses the text of a parse error. Built-ins ignore it. Some settings change what your argument rules must check; see `docs/embedding.md`.
- `ShellBuilder.renameBuiltin(from, to)`: gives a built-in another name, so that a host command can have it. Review the authorizer rules of both names: a rule that allowed the built-in now allows the host's command. `each` cannot be renamed.
- `Besh.handler()`: serves besh from a server you already have.
- `Besh.detacher(Detacher)`: scripts sent with the new `Detach: true` header are checked and confirmed, then handed to the host to run in the background. The client gets a new `detached` event with the host's id for the job. Without a `Detacher` the header is a 400. `ShellService.DETACH` is the `prepare` flag behind it.
- A detached script has two request entries in the audit: one with status 0 when it is ready to be handed over, which stays if the `Detacher` then fails, and one for its later run.

See [docs/embedding.md](docs/embedding.md) for how to use them.
