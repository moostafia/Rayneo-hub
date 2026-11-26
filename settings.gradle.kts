pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        // GeckoView (Firefox's engine) for :sample-browser.
        maven("https://maven.mozilla.org/maven2/") { content { includeGroup("org.mozilla.geckoview") } }
    }
}
rootProject.name = "rayneo-x3-spatial-sdk"
include(":xrspatial-core", ":xrspatial", ":xrspatial-scene", ":sample", ":sample-scene", ":sample-input", ":sample-pointer", ":sample-browser",
    ":xrlink-protocol", ":phone-app", ":glasses-app", ":engine")
