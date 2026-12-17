dependencies {
    // implementation, not api: RE2/J types must never appear in a public signature (see util.SafeRegex).
    implementation(libs.re2j)
}

// ReleaseWorkflowTest reads these files: a workflow edit must rerun it.
tasks.test {
    inputs.files(
        rootProject.file(".github/workflows/release.yml"),
        rootProject.file("docs/pending-workflows/release.yml"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
}
