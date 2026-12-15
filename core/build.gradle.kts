dependencies {
    // implementation, not api: RE2/J types must never appear in a public signature (see util.SafeRegex).
    implementation(libs.re2j)
}
