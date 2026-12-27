plugins { alias(libs.plugins.maven.publish) apply false }

subprojects {
    apply(plugin = "java-library")
    apply(plugin = "com.vanniktech.maven.publish")
    group = "io.github.dimipaun"
    version = providers.gradleProperty("VERSION_NAME").getOrElse("0.3.0-SNAPSHOT") // release.yml sets it from the v* tag

    repositories { mavenCentral() }

    // shortcut: --release 21 on whatever JDK runs Gradle, not a 21 toolchain; switch to a toolchain when CI and dev JDKs diverge.
    tasks.withType<JavaCompile> { options.release = 21 }

    // Internal packages may leave out Javadoc comments. doclint is all or nothing per package, so the compiler
    // checks the rest (broken links, bad HTML) everywhere.
    tasks.named<JavaCompile>("compileJava") { options.compilerArgs.add("-Xdoclint:all/protected,-missing") }
    val internal = listOf("complete", "engine.interp", "engine.plan", "engine.registry", "expr", "lang", "lang.*", "toolbox.*", "util")
    tasks.withType<Javadoc> {
        (options as StandardJavadocDocletOptions).addBooleanOption("Xdoclint/package:" + internal.joinToString(",") { "-io.github.dimipaun.besh.$it" }, true)
    }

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

    extensions.configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
        publishToMavenCentral(automaticRelease = false) // explicit: a Central release is irreversible, keep it manual
        // Signing when a key is supplied; a release (non-SNAPSHOT) without one fails closed instead of going out unsigned.
        val key = providers.gradleProperty("signingInMemoryKey").orNull
        if (!key.isNullOrEmpty()) signAllPublications()
        else if (!version.toString().endsWith("-SNAPSHOT"))
            throw GradleException("Release version $version needs a non-empty signingInMemoryKey; refusing to build unsigned.")
        coordinates("io.github.dimipaun", "besh-${project.name}", version.toString())
        pom {
            name = "besh-${project.name}"
            description = "Besh, a backend shell embedded in a JVM service: ${project.name} module."
            url = "https://github.com/dimipaun/besh"
            licenses {
                license {
                    name = "Apache-2.0"
                    url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                }
            }
            developers {
                developer {
                    id = "dimipaun"
                    name = "Dimi Paun"
                    url = "https://github.com/dimipaun"
                }
            }
            scm {
                url = "https://github.com/dimipaun/besh"
                connection = "scm:git:https://github.com/dimipaun/besh.git"
                developerConnection = "scm:git:ssh://git@github.com/dimipaun/besh.git"
            }
        }
    }
}
