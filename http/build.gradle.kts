dependencies { api(project(":core")) }

// The fixtures are read by path, so declare them as an input: editing one must rerun the tests.
tasks.test { inputs.dir(rootProject.file("docs/protocol/fixtures")).withPathSensitivity(PathSensitivity.RELATIVE) }
// NodeClientE2ETest runs the example client against the real server, so editing it must rerun that test.
tasks.test { inputs.files(rootProject.fileTree("examples/node") { exclude("node_modules") }, rootProject.file("client/test/support.mjs")).withPathSensitivity(PathSensitivity.RELATIVE) }
// DocSnippetsTest compares the docs with the code, so a doc-only edit must rerun it.
tasks.test { inputs.files(rootProject.file("README.md"), rootProject.file("docs/embedding.md"), rootProject.file("docs/agents.md")).withPathSensitivity(PathSensitivity.RELATIVE) }

// The JavaScript client's tests start the demo host with this; it serves until its standard input closes.
tasks.register<JavaExec>("demo") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "io.github.dimipaun.besh.http.demo.DemoMain"
    standardInput = System.`in`
}
