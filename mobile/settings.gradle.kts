pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "EnglishSpeaking"
include(":androidApp", ":composeApp", ":core:platform", ":core:model", ":core:domain", ":core:data", ":core:ui")
