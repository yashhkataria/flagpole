rootProject.name = "flagpole"

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories { mavenCentral() }
}

include("flagpole-core", "flagpole-sdk-java", "flagpole-server", "demo-calculator")
