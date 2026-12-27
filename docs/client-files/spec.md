# File transfer for `besh-client` (0.2.0)

**Status: approved by the owner on 2026-12-27. T54 to T57 of [the plan](implementation-plan.md) are implemented. The release of 0.2.0 and the example (T58) are not.**

## Goal

A Node script can use `cat @./users.csv` and `users > @./out.json`, and the repository keeps one client instead of two. This is the follow-up O12 of [the first version](../js-client/reconciliation.md).

```js
import { BeshClient } from 'besh-client';
import { localFiles } from 'besh-client/files';

const client = new BeshClient({
  endpoint,
  files: localFiles({ folder: './data', overwrite: (name) => askUser(name) }),
});
```

## What it does

- **Off by default.** Without `files`, everything works as in 0.1.0, and browsers never load the file code.
- **Uploads** only a file the script names as an input. If that fails, nothing ran, and a new result `fileFailed` gives the name and the reason.
- **Downloads** only to a `> @path` in the script. The `end` result says which files were saved and why any were not. The script has already run by then, so a failed download does not change its status.
- **Existing files** are kept unless `overwrite` returns `true`.
- **The example's protections move over with their tests:** nothing outside the folder, no symlinks, a 50 MiB cap, no credentials or redirects on file URLs, and no private network addresses except the server's own origin.

## Approaches

- **A separate `besh-client/files` part (chosen):** safe by default, and the main package stays browser-friendly.
- **Callbacks only:** less code here, but every user would have to rewrite the protections.
- **Built into the main package:** would break browsers.

## Order

1. File transfer in the package, tested on the existing fixtures and the real server.
2. The owner releases 0.2.0, the first release through `client-release.yml`.
3. The example becomes a thin terminal program on the package. It then needs `npm install`; today it is one file with no dependencies. The Gradle build runs its tests (`NodeClientE2ETest`), so it needs that step too.

## Not included

Files in browsers, files in background jobs (the server refuses `@path` there), folders and wildcards, resuming transfers, and storage on a private address other than the server's own origin.
