plugins { `java-library` }

dependencies {
    api(project(":flagpole-core"))
    implementation(project(":flagpole-json"))
    implementation(platform(libs.jackson.bom))
    implementation(libs.jackson.databind)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// The SDK runs inside other people's apps: it may depend on flagpole-core,
// flagpole-json and Jackson only (design section 10). Anything else on its
// runtime classpath fails the build.
val verifySdkDependencies = tasks.register("verifySdkDependencies") {
    description = "Fails if the SDK depends on anything but flagpole-core, flagpole-json and Jackson."
    group = "verification"
    val allowedGroups = setOf("tools.jackson", "tools.jackson.core", "com.fasterxml.jackson.core")
    val components = configurations.runtimeClasspath.map {
        it.incoming.resolutionResult.allComponents.map { c -> c.id.displayName }
    }
    doLast {
        val bad = components.get()
            .filter { !it.startsWith("project ") }
            .filter { it.substringBefore(':') !in allowedGroups }
        check(bad.isEmpty()) { "flagpole-sdk-java has disallowed runtime dependencies: $bad" }
    }
}
tasks.check { dependsOn(verifySdkDependencies) }

// The SDK and everything it needs in one folder, for scripts/MeasureSdk.java.
tasks.register<Sync>("runtimeLibs") {
    from(tasks.jar, configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("runtime-libs"))
}
