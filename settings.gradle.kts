pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Yandex Mobile Ads SDK 仓库
        maven { url = uri("https://ads.maven.yandex.net/") }
    }
}

rootProject.name = "JJSou"
include(":app")
