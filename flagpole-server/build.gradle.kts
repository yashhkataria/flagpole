plugins { alias(libs.plugins.spring.boot) }

dependencies {
    implementation(platform(libs.spring.boot.dependencies))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.spring.boot.starter.data.redis)
    implementation(project(":flagpole-core"))
    implementation(project(":flagpole-json"))
    runtimeOnly(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)

    testImplementation(project(":flagpole-sdk-java")) // the SDK against the real server
    testImplementation(platform(libs.spring.boot.dependencies))
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    systemProperty("flagpole.flags", rootProject.layout.projectDirectory.dir("flags").asFile.absolutePath)
    inputs.dir(rootProject.layout.projectDirectory.dir("flags")).withPathSensitivity(PathSensitivity.RELATIVE)
}

// Seed files and other relative paths resolve from the repository root.
tasks.bootRun { workingDir = rootProject.layout.projectDirectory.asFile }
