dependencies { api(project(":core")) }

// The fixtures are read by path, so declare them as an input: editing one must rerun the tests.
tasks.test { inputs.dir(rootProject.file("docs/protocol/fixtures")).withPathSensitivity(PathSensitivity.RELATIVE) }
