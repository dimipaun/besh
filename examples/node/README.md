# Besh example client (Node)

This is an **example**: a small terminal program on [`besh-client`](../../client/README.md), the JavaScript client for besh. It is **unpublished**: no package, no releases, no support promise. It shows how a terminal should ask, print and cancel. Copy it if it helps; in your own project, install `besh-client`.

- `besh.mjs` is the terminal: arguments, prompts, typed-ahead input, Ctrl-C and messages. The protocol, the file transfer and its guards are `besh-client`'s; [its README](../../client/README.md#files-in-node) says which files a script can read and write.
- It needs Node 22.13 or later, and once, in this folder: `npm ci`.
- Interactive: one script per line. `node examples/node/besh.mjs <endpoint-url>` (or set `BESH_URL`). Set `BESH_TOKEN` to send `Authorization: Bearer <token>` to the script endpoint (never to upload or download URLs).
- Options: `--raw` (do not send `Render: text`), `--set "errexit pipefail"` (these two and `nounset`), `--max-bytes N` (cap on each upload and download, default 50 MiB).
- It carries variables between commands, uploads only `@path` words you typed as inputs, saves a file only to a `> @path` target you typed, in the folder you started it in, and asks before it overwrites a file or confirms a command.
- A script that ends in `&`, such as `slow-count &`, runs in the background if the server allows it (besh 0.4.0 or later): the program prints `besh: runs in the background as <id>`. How to follow or cancel the job is up to the server.

## Changed when it moved to `besh-client`

Before, it was one file with its own copy of the protocol and no dependencies. Two differences to know:

- It needs `npm ci` first.
- A variable that the server rejects stops the run. Before, the client dropped the variable and ran the script without it, so that `$name` was an empty string. The program then forgets the variable, so that the next script works: run the script again if it does not need it.

## What it takes care of

**Server text.** Everything the server sends goes through `clean` or `oneLine` of the package before it is printed, so it cannot rewrite the screen. A confirm prompt is one line behind a fixed `besh: server asks:` marker, so it cannot look like the program's own prompt. An unexpected error ends the program with a fixed `besh: internal error`. A malformed `BESH_TOKEN` (CR, LF, NUL or a non-Latin-1 character) is refused with a message that omits the value.

**Prompts.** Only `y` or `yes` confirms or overwrites. For a variable, an empty line is the empty string; a line that is JSON is sent as that value, any other as text, and so is JSON that cannot be sent (a number like `1e400`, or more than 1,000 levels). End of input is not an answer: a variable prompt then prints `input ended before the variable was provided` and nothing runs, and the other prompts decline.

**Typed-ahead input.** Lines typed or pasted while a command runs are queued and run at the `besh>` prompt, also when the input has ended. Every other prompt discards them first and prints `besh: discarded N lines of typed-ahead input`, so that a pasted block cannot answer a question. The queue holds at most 1,000 lines or 1 MiB, and one line at most 64 KiB. On overflow the whole queue goes, with every further line until that notice is printed, so that nothing runs without the lines before it.

**Ctrl-C** during a command closes the connection, which cancels the script, and ends an open prompt. At `besh>` it ends the program.

**A lost answer.** When no complete answer came, the program says that the script may have run. Check before you run it again.

## Known gaps

- A fragment typed ahead **without** Enter (such as `y`) is not discarded: the terminal holds it, and Enter at a later `[y/N]` prompt then answers `y`. Do not type ahead before a destructive command.
- A paste that still arrives after the notice cannot be told from new typing and is accepted. A paste without a line break is read in full before the cap applies.
- An integer above 2^53 loses precision in output shown as JSON (`--raw`) and when you type it at a variable prompt. In variables that scripts set, it stays exact.
- A host name that resolves to a private address is accepted for uploads and downloads. This and the other limits of file transfer are in [the package's README](../../client/README.md#files-in-node).

## Tests

```
cd examples/node && npm ci && node --test
```

The tests drive the program as a child process against the fake server of `client/test/support.mjs`. With `BESH_URL` set, they also run it against that server, which must be the demo host (`./gradlew -q :http:demo`). The tests of the protocol, the files and the URLs are in `client/test`.
