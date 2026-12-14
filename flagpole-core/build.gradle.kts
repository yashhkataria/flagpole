plugins { `java-library` }

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.platform.launcher)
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
