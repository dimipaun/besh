# Changelog

Changes you can notice in `besh-client`. The server has [its own changelog](https://github.com/dimipaun/besh/blob/main/CHANGELOG.md).

## 0.1.0 (unreleased)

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
