plugins { `java-library` }

// The flag model's JSON mapping, shared by the server and the SDK. The SDK runs
// inside other people's apps, so nothing but flagpole-core and Jackson belongs here
// (flagpole-sdk-java's verifySdkDependencies checks it).
dependencies {
    api(project(":flagpole-core"))
    api(platform(libs.jackson.bom))
    api(libs.jackson.databind)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    // The seed files must stay readable.
    systemProperty("flagpole.flags", rootProject.layout.projectDirectory.dir("flags").asFile.absolutePath)
    inputs.dir(rootProject.layout.projectDirectory.dir("flags")).withPathSensitivity(PathSensitivity.RELATIVE)
}
