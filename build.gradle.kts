subprojects {
    apply(plugin = "java-library")
    group = "io.github.dimipaun"
    version = "0.1.0-SNAPSHOT"

    repositories { mavenCentral() }

    // shortcut: --release 21 on whatever JDK runs Gradle, not a 21 toolchain; switch to a toolchain when CI and dev JDKs diverge.
    tasks.withType<JavaCompile> { options.release = 21 }

    val libs = rootProject.extensions.getByType<VersionCatalogsExtension>().named("libs")
    dependencies {
        "api"(libs.findLibrary("picocli").get())
        "api"(libs.findLibrary("jackson-databind").get())
        "testImplementation"(platform(libs.findLibrary("junit-bom").get()))
        "testImplementation"(libs.findLibrary("junit-jupiter").get())
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
        "testImplementation"(libs.findLibrary("assertj").get())
    }

    tasks.withType<Test> {
        useJUnitPlatform()
        systemProperty("besh.repoRoot", rootProject.projectDir.path)
        systemProperty("besh.fixtures", rootProject.file("docs/protocol/fixtures").path)
    }
}
