plugins {
    `java-library`
    alias(libs.plugins.jmh)
}

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    // Test-only: reads testdata/bucketing-vectors.json. Core's runtime stays dependency-free.
    testImplementation(platform(libs.jackson.bom))
    testImplementation(libs.jackson.databind)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    // The shared hash vectors live at the repository root (every SDK reads them).
    systemProperty("flagpole.testdata", rootProject.layout.projectDirectory.dir("testdata").asFile.absolutePath)
    inputs.dir(rootProject.layout.projectDirectory.dir("testdata")).withPathSensitivity(PathSensitivity.RELATIVE)
}

jmh {
    jmhVersion = libs.versions.jmh.core.get()
    warmupIterations = 3
    warmup = "1s"
    iterations = 5
    timeOnIteration = "1s"
    fork = 2
    profilers = listOf("gc")
    resultFormat = "JSON"
}

// flagpole-core must stay pure: no runtime dependencies at all (CLAUDE.md).
val verifyNoRuntimeDependencies = tasks.register("verifyNoRuntimeDependencies") {
    description = "Fails if flagpole-core gains a runtime dependency."
    group = "verification"
    val components = configurations.runtimeClasspath.map {
        it.incoming.resolutionResult.allComponents.map { c -> c.id.displayName }
    }
    doLast {
        val external = components.get().filter { !it.startsWith("project ") }
        check(external.isEmpty()) { "flagpole-core has runtime dependencies: $external" }
    }
}
tasks.check { dependsOn(verifyNoRuntimeDependencies) }
