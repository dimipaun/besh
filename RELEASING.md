# Releasing

Artifacts: `io.github.dimipaun:besh-core` and `io.github.dimipaun:besh-http`, published to Maven Central by the Vanniktech Maven Publish plugin when a `v*` tag is pushed. The npm package `besh-client` is released separately: see [The JavaScript client](#the-javascript-client). Every step below is run by the owner; no agent touches the portal, the GPG key, the secrets or the tag.

## Owner steps (once)

1. Sign in to https://central.sonatype.com with GitHub. If the namespace `io.github.dimipaun` is not provisioned automatically, add it under View Namespaces and verify it with the public verification repository the portal names. Also confirm the `besh-*` artifact names are free (U1).
2. Generate a portal user token at https://central.sonatype.com/usertoken. Its username and password are the two Central secrets below. The token cannot be shown again.
3. `gpg --full-generate-key`, then `gpg --keyserver keyserver.ubuntu.com --send-keys <KEYID>`.
4. Export the key with `gpg --export-secret-keys --armor <KEYID>` and add these GitHub secrets: `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`, `SIGNING_IN_MEMORY_KEY`, `SIGNING_IN_MEMORY_KEY_PASSWORD`.
5. Recommended: create a GitHub Environment named `release` (Settings > Environments). Put the four secrets above in it as environment secrets, not repository secrets. Add a deployment tag rule `v*` and yourself as required reviewer. The `publish` job declares `environment: release`, so it waits for your approval and only then sees the secrets.
6. `cp docs/pending-workflows/release.yml .github/workflows/release.yml`, then commit and push.

## Each release

First replace "unreleased" with the date in that version's section of [CHANGELOG.md](CHANGELOG.md), and merge it. Then update your checkout, because the tag goes on the commit you have checked out: `git switch main && git pull --ff-only`, and check with `git log -1` that it is the commit you want to release.

`git tag vX.Y.Z && git push origin vX.Y.Z` (the tag must be `vMAJOR.MINOR.PATCH` on a commit already in `main`; the copy of the workflow on `main` refuses anything else, but a tag on another commit runs that commit's own workflow file, so the `release` environment's `v*` rule and required reviewer are what actually protect the secrets). The `publish` job builds, strips the `v` to set the version and runs `publishToMavenCentral` (signs and uploads the bundle as a user-managed deployment and does not release; the Gradle task skips waiting for validation, Central validates after the upload); it holds the secrets and only `contents: read`. The `release` job then creates the GitHub release and holds only `contents: write`.

That release holds only the generated list of pull requests. Replace it with the version's section of `CHANGELOG.md`, which says what a host must check before it upgrades. From an up-to-date checkout of `main`, for 0.3.0:

```
awk -v v=0.3.0 '/^## /{p = ($2 == v); next} p' CHANGELOG.md > /tmp/release-notes.md
cat /tmp/release-notes.md    # read it: it must not be empty
gh release edit v0.3.0 --notes-file /tmp/release-notes.md
```

Then sign in to https://central.sonatype.com, open Deployments, wait for the deployment to pass validation, check it holds `besh-core` and `besh-http` at the right version, signed, and click Publish. The release is manual on purpose: a Central release is irreversible (versions cannot be deleted or replaced), so a human looks at the staged artifacts first. Drop the deployment in the portal instead if something is wrong. The GitHub release is created before this manual Publish, so if you drop the deployment you must also delete the GitHub release and the tag (`gh release delete vX.Y.Z --cleanup-tag`).

Local build: `./gradlew publishToMavenLocal` works with no key; signing is applied only when `signingInMemoryKey` is set. A non-SNAPSHOT `VERSION_NAME` without a key fails the build (fail closed). Pin check for that guard (both lines must behave as commented): `./gradlew help -PVERSION_NAME=1.0.0` fails with the signing message; `./gradlew help -PVERSION_NAME=1.0.0-SNAPSHOT` succeeds. The release workflow builds as SNAPSHOT and sets the release version only for the publish step.

## The JavaScript client

The npm package `besh-client` (`client/`) has its own version, its own notes in `client/CHANGELOG.md` and its own tags, `client-vX.Y.Z`; they do not match the `v*` of the Maven release. A release is staged first and goes live only when you approve it with 2FA. Every step here is yours too, and no npm token is stored in GitHub.

### Owner steps (once)

1. Once `client/` is complete on `main` (it has `test/e2e/browser.test.mjs`): `cp docs/pending-workflows/client*.yml .github/workflows/`, then commit and push. Copy both files: `client-release.yml` runs the checks of `client.yml`.
2. Create a GitHub Environment named `npm` (Settings > Environments) with the deployment tag rule `client-v*` and yourself as required reviewer. It holds no secret. As with the Maven release, a tag on another commit runs that commit's own workflow file, so this rule and the reviewer, and then your approval on npm, are the real protection.
3. Turn on 2FA for your npm account.
4. In `client/CHANGELOG.md` replace "unreleased" with the date, delete the paragraph "This works once 0.1.0 is published…" from `client/README.md`, and merge both: the package holds these files, and a published version cannot be corrected. Then stage and approve 0.1.0 by hand, because npm accepts a trusted publisher only for a package that exists. **Do not push the tag `client-v0.1.0`**: it would start the workflow for a version that exists. This version has no provenance. From an up-to-date, clean checkout of `main`, with Node 22.14 or later and npm 11.15.0 or later:

   ```
   cd client
   npm ci && npm test
   npm login
   npm stage publish      # prints the stage id; npm also makes a public 0.0.0-stage placeholder
   ```

   Then look at it and approve it as described below, and run `npm logout`: the login leaves a token on your machine. If you reject it, fix it on `main` and repeat this step, without a tag. Once it is approved, remove "once 0.1.0 is published" from `README.md`, `docs/agents.md` (twice), `docs/protocol.md` and `examples/node/README.md`.

### Before the second release: the trusted publisher

Do this only when the next release is merged and ready to tag. **A new trusted publisher expires if its first publish does not succeed within 2 days**, and npm does not say whether a stage alone counts, so tag, stage and approve within that time. If it expires, delete it and add it again.

On npmjs.com, open the settings of `besh-client` > Trusted Publisher > GitHub Actions, and enter user `dimipaun`, repository `besh`, workflow filename `client-release.yml`, environment `npm`. Leave `npm publish` and `npm dist-tag` unchecked under the allowed actions, so that the workflow can only stage. npm does not check these values when you save them; a wrong one shows up as a failed stage: delete the publisher, add it again and re-run the failed `stage` job, without a new tag. Once the first release from the workflow is live, choose "Require two-factor authentication and disallow tokens" under Publishing access.

### Each release

1. In `client/`, run `npm version X.Y.Z --no-git-tag-version` and write that version's section in `client/CHANGELOG.md`. Merge both.
2. Tag the merged commit: `git switch main && git pull --ff-only`, check it with `git log -1`, then `git tag client-vX.Y.Z && git push origin client-vX.Y.Z`. The workflow refuses a tag that is not `client-v` plus the version in `client/package.json`, or a commit that is not on `main`.
3. When the tests have passed, approve the `stage` job in GitHub. It uploads the version to npm's staging area and prints the stage id.
4. Look at the staged version and approve it, as follows.

### Look, then approve

```
npm stage list besh-client
npm stage view <stage-id>        # the name and the version
npm stage download <stage-id>    # the tarball: list it with `tar -tzf`; it holds dist, package.json, LICENSE, README.md and CHANGELOG.md
npm stage approve <stage-id>     # asks for 2FA; `npm stage reject <stage-id>` drops it instead
npm view besh-client dist-tags   # `latest` must be the new version
```

The Staged Packages tab on npmjs.com does the same. A published version cannot be replaced, so look first. Before you approve the first version staged by the workflow, look for "Provenance statement published" in the log of the `stage` job; npm's documentation does not say that a staged version gets provenance (U10). If you reject a version that the workflow staged, delete its tag (`git push origin --delete client-vX.Y.Z`), fix it on `main` and release the next version number.

## Verified against live documentation (U2), 2026-12-15

- Plugin `com.vanniktech.maven.publish` latest release is 0.37.0 (GitHub releases; requires JDK 17+ and Gradle 9.0.0+; this build uses Gradle 9.9.4). Pinned in `gradle/libs.versions.toml`.
- Plugin docs (vanniktech.github.io/gradle-maven-publish-plugin/central/): `publishToMavenCentral()` targets the Central Portal; `signAllPublications()` enables signing; credentials and key come from Gradle properties `mavenCentralUsername`, `mavenCentralPassword`, `signingInMemoryKey`, optional `signingInMemoryKeyId` and `signingInMemoryKeyPassword`, which the workflow sets as `ORG_GRADLE_PROJECT_*` environment variables. The docs describe no skip switch, so `build.gradle.kts` calls `signAllPublications()` only when `signingInMemoryKey` is present.
- Central docs: `io.github.<user>` namespaces are provisioned automatically when signing up with GitHub, otherwise add and verify via a public repo; user tokens come from central.sonatype.com/usertoken. The fetched pages did not state what the token username and password are called. Not verified: an actual upload, which only the owner can do.
