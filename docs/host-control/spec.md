# Host control: what a large existing shell needs from besh

- Owner: Dimi Paun
- Checked against: `v0.1.0` and `main` at `c093cb4`, by reading the code and by running the released jars
- Target: `0.2.0`

## Why

The first real host is about to move onto besh: an operations shell with 71 picocli commands (about 25,000 lines),
used daily by people, by runbooks and by scripts. It is a Spring application with its own token check. Moving it
today would break spellings people rely on, or force the host to work around besh. This spec lists the smallest
library changes that remove those workarounds.

Success: that host registers its commands with no change to their option declarations, every option spelling that
parses today still parses, and nothing destructive runs unconfirmed.

## Non-goals

- Migrating the host. That is planned in the host's repository.
- A job queue, job storage or job history in besh. Besh stays stateless.
- New script syntax (`${x:-default}`, `include`, here documents).
- Passing host exception messages through to the caller. Commands catch their own and call `err`.

## Rules that must survive

- Unknown and denied commands stay indistinguishable (F50). No new hook runs for a command the user may not run
  by name.
- The run-time `mayRun(user, command, args)` always sees exactly the arguments that get bound.
- Script input never reaches the file system or the environment through picocli.
- With none of the new settings used, behaviour is that of 0.1.0, except the early argument errors in part 3.

## Part 1: the host controls option parsing

### Today

`PicocliAdapter` builds a default `CommandLine`, and the host cannot reach it. With a probe command that has
`-t <enum>`, `--name`, `--dry-run` and the alias `pb`, on the 0.1.0 jars:

| Script | 0.1.0 | The host needs |
| --- | --- | --- |
| `probe -t info` (constant is `INFO`) | `probe: invalid arguments` | accepted |
| `probe --name a --name b` | `probe: invalid arguments` | the last one wins |
| `probe -dry-run` (old single-dash spelling) | `probe: invalid arguments` | host rewrites it to `--dry-run` |
| `probe --bogus` | `probe: invalid arguments` | the message names the option |
| `pb x` (picocli alias) | not available | runs `probe` |

### Wanted

One host interface in `spi`, set with `ShellBuilder.parsePolicy(...)`. The name is the implementer's choice.

```java
public interface ParsePolicy {
    /** Adjusts picocli's parser, for example case-insensitive enums or repeated options. */
    default void configure(CommandLine commandLine) { }

    /** Rewrites the expanded arguments before they are authorized and bound, for example an old option name. */
    default List<Object> rewrite(CommandSpec spec, List<Object> args) { return args; }

    /** The text shown for a parse error; null keeps the fixed "invalid arguments". */
    default @Nullable String describe(CommandLine.ParameterException error) { return null; }
}
```

`@Nullable` is illustrative: say it in the Javadoc if the project has no such annotation.

Requirements:

1. It applies to host commands only. Built-ins keep the strict parser, so scripts using them behave the same on
   every host.
2. **`rewrite` runs before the run-time `mayRun`.** The order is: expand, rewrite, authorize, bind. The authorizer,
   the auditor's command entry, `Context.rawArgs()` and the binder all receive the rewritten list. Otherwise a rule
   that refuses `--remove-all` is bypassed by typing its old name.
3. `rewrite` receives typed values. Values it does not touch, `Block` included, pass through as the same object.
4. After `configure`, besh re-applies its own safety settings (`setExpandAtFiles(false)`, on subcommands too), so a
   host cannot turn them off by accident. Check for other picocli switches that reach files, system properties or
   the environment, and pin those as well.
5. An exception from `rewrite` or `describe` gives the fixed "invalid arguments". One from `configure` fails
   `build()`, not a request.
6. `describe` is opt-in because picocli's text can echo an argument value. Its result has the usual
   `line:column: command:` prefix.
7. Completion offers the options and enum values of the configured parser.

**Aliases.** `@Command(aliases = ...)` works. An alias resolves to the canonical name before authorization, so
`mayRun` and the audit only see canonical names. An alias that clashes with any name or alias fails `build()`.
Completion offers canonical names only. A denied alias looks like an unknown command and echoes what was typed.

## Part 2: built-in names that clash

### Today

`ShellBuilder` always registers the built-ins. A host command called `group` fails with
`command 'group' is already registered`, and there is no way out. The host has had a `group` command for years, with
a different meaning. Any built-in added later could break another host in the same way.

### Wanted

```java
Shell.builder().renameBuiltin("group", "group-by").command(GroupCommand.class)
```

1. The built-in is reachable only under its new name. The authorizer, audit, completion and its own error messages
   all use that name.
2. It works in any order relative to `.command(...)`. This means checking for clashes in `build()`.
3. Renaming something that is not a built-in, or to a name already taken, fails `build()`.
4. There is never a silent override: an unresolved clash still fails, and the message mentions `renameBuiltin`.
5. The planner hard-codes `t2r` for its "insert 't2r'" hint. The hint must follow a rename.

There is no "remove a built-in" setting: renaming resolves the clash, and the authorizer already hides what a host
does not want.

## Part 3: confirmation that depends on the options

### Today

`@Confirm` covers a whole command class. The host has 134 places in 41 commands that need confirmation, nearly all
tied to one option: `company --info 101` is a read, while `company --remove-all 101` is destructive. Annotating the
class would prompt on every read, and people would learn to press `y`.

### Wanted

An optional interface in `api`, implemented by the command class:

```java
public interface ConfirmWhen {
    /** Called after the options are bound. Empty: no confirmation needed. */
    Optional<String> confirmPrompt();
}
```

It must depend only on the bound options, with no input or output: besh may call it several times, and before the
run-time authorizer check. `@Confirm` keeps working and always prompts. A class with both uses the `ConfirmWhen` text
when there is one.

The host decides what "already confirmed" means. A command with its own `--confirm` flag returns empty when that flag
is typed, so runbooks keep working unattended. A dry run also returns empty.

### Planning

The 428 is sent before anything runs, so planning has to bind the arguments early. An argument is **static** if it
holds only literals, quoted text and request variables that the script never binds. Everything else is **dynamic**:
`$(...)`, a variable the script assigns or loops over, `$?`, any variable inside a block, a spread, an `@path`.

1. **All arguments static:** expand, rewrite and bind a throwaway instance, then call `confirmPrompt()`.
2. **Some dynamic:** bind with a visible placeholder in place of each dynamic argument, so the prompt reads for
   example `Remove company <computed>?`. If the placeholder cannot be bound (an integer option, say), issue a generic
   item: `<command>: arguments are computed while running; it may need confirmation`.
3. Items keep today's wire format and token. The token already covers the script and its variables, so it covers
   static prompts.

### Running

A dynamic value can change what the command does, so check again after the real bind. For a `ConfirmWhen` command:

1. If the real instance returns a prompt but planning issued no item for that place in the script, refuse the command:
   error `needs confirmation`, a distinct non-zero status, and `run` is never called.
2. If a dynamic argument expands to a value starting with `-` before any `--`, refuse the command. Without this,
   confirming `user --remove $x` could run a different option hidden in the data. A single token such as
   `--company=$x` is fine.

A loop issues one item per command in the script, not one per iteration.

### Early argument errors

Since static arguments are now bound at planning, report their parse errors there too: a 400 with the position, and
nothing runs. This applies to every command, and it comes after the 403 for denied commands. It gives hosts a real
"validate this script" through `prepare`.

This is the one change to default behaviour. In 0.1.0 a bad option on line 9 is only discovered after lines 1 to 8
have run. State it in the release notes.

## Part 4: long runs

### Today

`maxExecutionTime` can be set to hours, and a host can build a second `Shell` with other `Limits` for background
work. That needs no change. Two things are missing:

- When the client goes away, the run is cancelled, and a silent run has its thread interrupted. That is right for a
  query and wrong for a data repair halfway through.
- Over HTTP there is no way to say "run this in the background". A host that builds its own endpoint for it loses
  the authentication order, the 428 loop and the confirmation token.

### Wanted: hand a ready request to the host

A body header `Detach: true` and one host interface, set on `Besh`:

```java
public interface Detacher {
    /** Queues a checked script and returns the host's id for it. Must return quickly. */
    String detach(String user, String script, Map<String, Object> vars, Set<String> flags);
}
```

1. The handler does everything it does today, up to and including confirmation, and then calls `detach` instead of
   running. The host later calls `ShellService.run(..., confirmed = true, sink)` from its own job, on a shell with
   its own limits.
2. Response: 200, one new event `{"type": "detached", "id": "..."}`, then `end` with status 0 and the variables
   unchanged. Clients already ignore unknown events.
3. No `Detacher` configured: 400 with `where` = `header`.
4. A script with any `@path`, as input or as output, is refused with a 400 when detached: handles expire before a
   queued job may start.
5. `Detach` with `Complete` or `Render` is a 400.
6. `Detach` is part of what the confirmation token covers. A token issued for a foreground run must not start a
   background one.
7. The request holds its concurrency permit only until `detach` returns.
8. Status, output, history and cancelling belong to the host, normally as ordinary commands.
9. The request is audited once when it is detached. The later `run` audits as usual.

Document in `embedding.md`: two shells with different limits, cancelling a job by interrupting the thread that called
`run`, and that a command which never calls `emit` or checks `isCancelled()` stops only if it honours interruption.

## Part 5: mounting besh in an existing server

### Today

`Besh.start()` always opens its own port. The host already has a server, TLS, a token check and rate limits, and
wants besh on one of its own paths. The parts are public (`DefaultProtocolHandler`, `NdjsonEventWriter`), but the
wiring between them (the ping scheduler, and the interrupt when a ping fails) is private to `start()`, so each host
would have to copy it.

### Wanted

`Besh.handler()` returns the `ProtocolHandler` that `start()` would serve, wired the same way, without opening a port.
`start()` uses it too.

1. It needs an authenticator, as `start()` does.
2. `close()` releases the scheduler in both cases. Using both `handler()` and `start()` on one `Besh` is an error.
3. The interrupt besh sends to the calling thread must not leak: it is cleared before `handle` returns, because the
   thread belongs to the host's pool. An interrupt that came from the host is left set.
4. No servlet dependency. Add a short servlet example to `embedding.md`: flush after each event, build the headers
   with `ProtocolHandler.headers`, and pass the cancellation on when a write fails.

## Order and release

Parts 1, 2 and 5 block the host's first step. Part 3 blocks moving its destructive commands. Part 4 can come last.
Parts 1, 2, 4 and 5 are independent; part 3 needs the rewrite step from part 1.

Everything is additive to the public API. Update `api.md`, `embedding.md`, `agents.md` and `protocol.md` with the
part that changes them, and add protocol fixtures for `Detach` and for an option-dependent confirmation.

## Acceptance tests

1. Every row of the part 1 table gives the wanted result with a policy, and the 0.1.0 result without one, aliases
   excepted: those work either way.
2. With a rewrite from `--old` to `--new`, an authorizer that refuses `--new` also refuses `--old`, and the audit
   entry shows `--new`.
3. A policy that calls `setExpandAtFiles(true)` still cannot read a file.
4. A host `group` and the built-in as `group-by` run in one pipeline. `t2r`, renamed, shows its new name in the hint.
5. `cmd --info x` gives no 428. `cmd --remove x` gives one. `cmd --remove x --confirm` gives none when the command
   treats that flag as confirmed.
6. `for u in $(list); do cmd --remove $u; done` gives one item. After confirmation every iteration runs, except one
   where `$u` starts with `-`, which is refused.
7. `cmd $x`, with `x` assigned from `$(...)` and expanding to `--remove`, never reaches `run`.
8. `good; cmd --bogus` runs nothing and answers 400 at the position of `cmd`. If the user may not run `cmd`, the
   answer is the usual 403.
9. A detached destructive script asks for confirmation first, then calls the `Detacher` once. The same token without
   `Detach` is ignored.
10. All existing protocol fixtures pass through `handler()` mounted in a second server.

## Open questions for the owner

1. **Early argument errors for every command?** Recommended: yes. The alternative is `ConfirmWhen` commands only,
   which keeps 0.1.0 behaviour but leaves half-run scripts.
2. **`Detach` in besh, or in the host?** Recommended: in besh, because only besh can verify the confirmation token.
   If it is dropped, part 4 is documentation only and the host starts jobs through a command of its own.
