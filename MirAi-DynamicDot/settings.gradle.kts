pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // API Xposed (utilisée par LSPosed / Vector), seulement à la compilation
        maven("https://api.xposed.info/")
    }
}
rootProject.name = "MirAiDynamicDot"
include(":app")
include(":soma")
