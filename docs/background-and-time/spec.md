# `&` and `time`

Status: draft, 2026-12-27

## Why

People type long commands at a prompt. Closing the connection (Ctrl-C, a dropped network) cancels the script. Background
runs exist (`Detach: true`), but only as a request header, so nobody at a prompt can ask for one. They also want to know
how long a command took.

## Goals

- `rebuild-index --all | count &` does what `Detach: true` does today.
- `time a | b` reports how long the pipeline took.

Not goals: `nohup` (a detached job already survives the connection), `jobs`/`fg`/`kill` (the host's own commands list and
cancel jobs), rescuing a script that already runs in the foreground, backgrounding part of a script.

## Approaches

| Approach | Trade-off |
| --- | --- |
| **Trailing `&`, handled by the server (chosen)** | Known from Bash, works for every client, reuses the `Detacher` handoff. Only at the end of a script. |
| Leading `nohup`, handled by the server | Same work, but in Unix `nohup` alone does not free the prompt. |
| `nohup` or `&` handled in each client | No server change, but every client must implement it. |
| A background command in the engine | Works anywhere in a script, but core has no access to the `Detacher`, and a prompt does not need it. |

## `&`

- Allowed once, as the last token of the script; only blank lines and comments may follow. The script before it must be one
  statement: a pipeline, a `&&`/`||` chain or a compound such as `if ... fi`.
- Refused, as a 400 with `where` = `script` at the `&`: `a; b &` (Bash would run `a` in the foreground), `a & b`, and `&`
  inside a block, substitution or compound.
- The request is then treated as `Detach: true` with the script without its `&`. Authorization, planning, the confirmation
  token, the audit entry, the `@path` refusal and the `detached` answer stay as they are. The `Detacher` never sees the `&`.
- `&` together with `Detach: true` is the same as either alone.
- `Render: text` is ignored with `&`: a prompt may send it with every line, and the answer holds no records. (`Detach` with
  `Render` stays a 400.)
- Without a `Detacher`: a 400 with `where` = `script`, "background runs are not supported".
- `Shell.run` and `Shell.prepare` called directly with a trailing `&` refuse it: only the HTTP module has a `Detacher`.

### JavaScript client

- `run` must return `{ kind: 'detached', id }` also when the caller did not pass `detach`. Today it ignores the event and
  reports a normal end with status 0, so **a client released before this change starts the job but does not show its id**.
- `typedPaths` needs no change: it already names no files for a line with a single `&`, so nothing is uploaded, and the
  server refuses `@path`.

## `time`

- A keyword in front of a pipeline, wherever a pipeline may start. As in Bash, `time a | b` times both, and
  `time a && b` times only `a`. `time` alone and `time time a` are errors.
- When the pipeline ends, with any status, one message goes to the error channel (the `err` event; stderr in the Node
  example): `real 12.345s`. It never enters a pipe or a redirect. The status is the pipeline's own.
- `time a | b &` puts the message in the job's output.
- It is syntax, not a command: the commands behind it are authorized, confirmed and audited as usual, `time` itself is not,
  and it cannot be denied or renamed.
- **Breaking:** a host command named `time` must now be called as `'time'`.
- Completion offers commands after `time `.

## Delivery

Two pull requests, `&` first. Each has tests, the changelog and the documents it affects (`protocol.md`, `embedding.md`,
`agents.md`, `client/README.md`), and `&` also a protocol fixture. The v1 spec lists job control as out of scope; that stays true.

Left to the builder: how the parser hands the trailing `&` to the HTTP module, and the exact error texts.
