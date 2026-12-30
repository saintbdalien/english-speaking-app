plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
}

kotlin {
    androidTarget()
    iosArm64()
    iosSimulatorArm64()
    sourceSets.commonMain.dependencies {
        api(project(":core:model"))
        api(libs.coroutines.core)
        implementation(libs.serialization.json)
    }
    sourceSets.commonTest.dependencies {
        implementation(libs.coroutines.test)
        implementation(kotlin("test"))
    }
}

android {
    namespace = "app.engtutor.domain"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
}
