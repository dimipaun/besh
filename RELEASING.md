# Releasing

Artifacts: `io.github.dimipaun:besh-core` and `io.github.dimipaun:besh-http`, published to Maven Central by the Vanniktech Maven Publish plugin when a `v*` tag is pushed. Every step below is run by the owner; no agent touches the portal, the GPG key, the secrets or the tag.

## Owner steps (once)

1. Sign in to https://central.sonatype.com with GitHub. If the namespace `io.github.dimipaun` is not provisioned automatically, add it under View Namespaces and verify it with the public verification repository the portal names. Also confirm the `besh-*` artifact names are free (U1).
2. Generate a portal user token at https://central.sonatype.com/usertoken. Its username and password are the two Central secrets below. The token cannot be shown again.
3. `gpg --full-generate-key`, then `gpg --keyserver keyserver.ubuntu.com --send-keys <KEYID>`.
4. Export the key with `gpg --export-secret-keys --armor <KEYID>` and add these GitHub secrets: `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`, `SIGNING_IN_MEMORY_KEY`, `SIGNING_IN_MEMORY_KEY_PASSWORD`.
5. `cp docs/pending-workflows/release.yml .github/workflows/release.yml`, then commit and push.

## Each release

`git tag v0.1.0 && git push origin v0.1.0`. The workflow builds, strips the `v` to set the version, runs `publishAndReleaseToMavenCentral` (publishes and releases without a manual portal click) and creates the GitHub release. Use `publishToMavenCentral` instead in the workflow if you prefer to release by hand in the portal.

Local build: `./gradlew publishToMavenLocal` works with no key; signing is applied only when `signingInMemoryKey` is set.

## Verified against live documentation (U2), 2026-12-15

- Plugin `com.vanniktech.maven.publish` latest release is 0.37.0 (GitHub releases; requires JDK 17+ and Gradle 9.0.0+; this build uses Gradle 9.9.4). Pinned in `gradle/libs.versions.toml`.
- Plugin docs (vanniktech.github.io/gradle-maven-publish-plugin/central/): `publishToMavenCentral()` targets the Central Portal; `signAllPublications()` enables signing; credentials and key come from Gradle properties `mavenCentralUsername`, `mavenCentralPassword`, `signingInMemoryKey`, optional `signingInMemoryKeyId` and `signingInMemoryKeyPassword`, which the workflow sets as `ORG_GRADLE_PROJECT_*` environment variables. The docs describe no skip switch, so `build.gradle.kts` calls `signAllPublications()` only when `signingInMemoryKey` is present.
- Central docs: `io.github.<user>` namespaces are provisioned automatically when signing up with GitHub, otherwise add and verify via a public repo; user tokens come from central.sonatype.com/usertoken. The fetched pages did not state what the token username and password are called or the automatic-vs-manual release trade-off; the `publishAndReleaseToMavenCentral` task name was confirmed from `./gradlew tasks`. Not verified: an actual upload, which only the owner can do.
