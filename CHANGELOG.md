# Changelog

Changes a host can notice, for `besh-core` and `besh-http`.

## 0.2.0 (unreleased)

Every method and constructor of the 0.1.0 API is still there.

### Check before you upgrade

- **Aliases work.** `@Command(aliases = ...)` was ignored. An alias now runs its command, under the canonical name for the authorizer and the audit. An alias that equals another name or alias, a built-in's (`sort`, `test`, `count`...) included, makes `build()` fail. For a clash with a built-in, use `renameBuiltin`.
- **Registration errors come from `build()`.** An invalid command class or a name that is taken used to throw from `ShellBuilder.command(...)` or `commands(...)`.
- **Interactive options and parameters never read standard input.** One with `interactive = true` typed without its value used to prompt on the server's console. It is now an ordinary argument that needs its value in the script, and `build()` fails where picocli makes that impossible, for example in an `@ArgGroup`.
- **The argument check gets its own copy of the list.** An `Authorizer` that edits the list it receives no longer changes what the command gets.
- **Besh no longer interrupts the thread that calls it** when a client leaves a silent run; it asks `ResultSink.cancelled()` about every 100 ms and stops its own thread. The default is false, so a class that wraps a `ResultSink` or an `EventSink` must forward `cancelled()` or `abandoned()`, or such a run is not stopped. An interrupt you send to that thread still cancels the run.
- **Source changes for code that uses the protocol classes.** The sealed `Event` has a new case, `Detached`, so an exhaustive `switch` over it no longer compiles. `ScriptRequest` has an eighth component, so a record pattern needs it too. `DefaultProtocolHandler` has a second constructor with seven arguments, so a literal `null` as the seventh needs a cast.

### New

- `ShellBuilder.parsePolicy(ParsePolicy)`: the host adjusts the option parser, rewrites old spellings before the authorizer sees them, and chooses the text of a parse error. Built-ins ignore it.
- `ShellBuilder.renameBuiltin(from, to)`: gives a built-in another name, so that a host command can have it. Review the authorizer rules of both names: a rule that allowed the built-in now allows the host's command. `each` cannot be renamed.
- `Besh.handler()`: serves besh from a server you already have.
- `ConfirmWhen`: a command decides from its options whether it needs confirmation. A confirmation the user was not asked for is refused while running, with status 125.
- `Detacher` and the request header `Detach: true`: hand a checked script to the host to run later. Without a `Detacher` the header is a 400, as before, with another text.

See [docs/embedding.md](docs/embedding.md) for how to use them.
