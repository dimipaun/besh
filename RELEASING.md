# Releasing

Artifacts: `io.github.dimipaun:besh-core` and `io.github.dimipaun:besh-http`, published to Maven Central by the Vanniktech Maven Publish plugin when a `v*` tag is pushed. Every step below is run by the owner; no agent touches the portal, the GPG key, the secrets or the tag.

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

That release holds only the generated list of pull requests. Replace it with the version's section of `CHANGELOG.md`, which says what a host must check before it upgrades. From an up-to-date checkout of `main`, for 0.2.0:

```
awk -v v=0.2.0 '/^## /{p = ($2 == v); next} p' CHANGELOG.md > /tmp/release-notes.md
cat /tmp/release-notes.md    # read it: it must not be empty
gh release edit v0.2.0 --notes-file /tmp/release-notes.md
```

Then sign in to https://central.sonatype.com, open Deployments, wait for the deployment to pass validation, check it holds `besh-core` and `besh-http` at the right version, signed, and click Publish. The release is manual on purpose: a Central release is irreversible (versions cannot be deleted or replaced), so a human looks at the staged artifacts first. Drop the deployment in the portal instead if something is wrong. The GitHub release is created before this manual Publish, so if you drop the deployment you must also delete the GitHub release and the tag (`gh release delete vX.Y.Z --cleanup-tag`).

Local build: `./gradlew publishToMavenLocal` works with no key; signing is applied only when `signingInMemoryKey` is set. A non-SNAPSHOT `VERSION_NAME` without a key fails the build (fail closed). Pin check for that guard (both lines must behave as commented): `./gradlew help -PVERSION_NAME=1.0.0` fails with the signing message; `./gradlew help -PVERSION_NAME=1.0.0-SNAPSHOT` succeeds. The release workflow builds as SNAPSHOT and sets the release version only for the publish step.

## Verified against live documentation (U2), 2026-12-15

- Plugin `com.vanniktech.maven.publish` latest release is 0.37.0 (GitHub releases; requires JDK 17+ and Gradle 9.0.0+; this build uses Gradle 9.9.4). Pinned in `gradle/libs.versions.toml`.
- Plugin docs (vanniktech.github.io/gradle-maven-publish-plugin/central/): `publishToMavenCentral()` targets the Central Portal; `signAllPublications()` enables signing; credentials and key come from Gradle properties `mavenCentralUsername`, `mavenCentralPassword`, `signingInMemoryKey`, optional `signingInMemoryKeyId` and `signingInMemoryKeyPassword`, which the workflow sets as `ORG_GRADLE_PROJECT_*` environment variables. The docs describe no skip switch, so `build.gradle.kts` calls `signAllPublications()` only when `signingInMemoryKey` is present.
- Central docs: `io.github.<user>` namespaces are provisioned automatically when signing up with GitHub, otherwise add and verify via a public repo; user tokens come from central.sonatype.com/usertoken. The fetched pages did not state what the token username and password are called. Not verified: an actual upload, which only the owner can do.
