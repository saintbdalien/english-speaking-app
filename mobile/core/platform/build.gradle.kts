plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
}

kotlin {
    androidTarget()
    iosArm64()
    iosSimulatorArm64()
    sourceSets.commonMain.dependencies { implementation(libs.coroutines.core) }
    sourceSets.commonTest.dependencies { implementation(kotlin("test")) }
}

android {
    namespace = "app.engtutor.platform"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
}
