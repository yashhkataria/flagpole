plugins {
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spotless)
}

val javaVersion = 25
// Modules that run inside other people's apps support an older Java than the server.
val libraryJavaVersion = 21
val libraries = setOf("flagpole-core", "flagpole-json", "flagpole-sdk-java")
val unitOnly = providers.gradleProperty("unitOnly").isPresent
val googleJavaFormatVersion = libs.versions.google.java.format.get()

allprojects {
    group = "io.github.yashhkataria.flagpole"
    version = "0.1.0-SNAPSHOT"
}

subprojects {
    apply(plugin = "java")
    apply(plugin = "com.diffplug.spotless")

    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion = JavaLanguageVersion.of(javaVersion)
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release = if (project.name in libraries) libraryJavaVersion else javaVersion
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror", "-parameters"))
    }

    tasks.withType<Test>().configureEach {
        // -PunitOnly skips the tests that need Docker (`make test-unit`).
        useJUnitPlatform { if (unitOnly) excludeTags("docker") }
        testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }

    extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
        java {
            googleJavaFormat(googleJavaFormatVersion)
            removeUnusedImports()
            trimTrailingWhitespace()
            endWithNewline()
        }
    }
}

// The SDK and the two libraries it brings along can be used from other projects.
// `make publish-local` puts them in ~/.m2; a public repository comes in Phase 5A.
configure(subprojects.filter { it.name in libraries }) {
    apply(plugin = "java-library")
    apply(plugin = "maven-publish")
    extensions.configure<JavaPluginExtension> { withSourcesJar() }
    extensions.configure<PublishingExtension> {
        publications { register<MavenPublication>("library") { from(components["java"]) } }
    }
}

spotless {
    kotlinGradle {
        target("*.gradle.kts", "*/*.gradle.kts")
        trimTrailingWhitespace()
        endWithNewline()
    }
}
