# Changelog

Changes you can notice in `besh-client`. The server has [its own changelog](https://github.com/dimipaun/besh/blob/main/CHANGELOG.md).

## 0.3.0 (unreleased)

- A script that ends in `&`, such as `slow-count &`, gives a `detached` result with the id of the job, also without `detach: true`. This needs besh 0.4.0 or later: an older server refuses the `&` with a 400. Before, the client ignored the job's id. `client.vars` stays as it was.

## 0.2.0 (2026-12-27)

File transfer in Node. Without the new `files` option, and in browsers, everything works as in 0.1.0.

- `localFiles` from `besh-client/files`, given as the `files` option, uploads the files a script reads with `@path` and saves those it writes with `> @path`. It stays inside one folder, takes files of up to 50 MiB, and replaces an existing file only when your `overwrite` returns `true`.
- With `files`, an `end` result says in `files` which files were saved and why any were not. `skippedFiles` names those that were not.
- A new result, `fileFailed`, says that a file could not be uploaded and nothing ran. It comes only with `files`, but in TypeScript a `switch` that must handle every `kind` needs a case for it.

## 0.1.0 (2026-12-27)

The first version, for Node 22.13 or later and current browsers.

- `BeshClient.run` runs a script, hands you its output while it arrives, and gives one result that says how it ended and whether the script may have run.
- `confirm` and `variable` callbacks answer the server's questions. Nothing is confirmed without your code.
- Every request has an id, so that besh 0.3.0 or later does not run a script twice when a browser repeats a request by itself.
- `detach: true` starts a script as a background job.
- `BeshClient.complete` gives completions.
- `client.vars` carries the variables from one script to the next, with large integers kept exact.
- A `signal` cancels a run.
- `clean` and `oneLine` make server text safe to print in a terminal.

It does not transfer files.
