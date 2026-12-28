plugins {
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.sqldelight)
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
}

kotlin {
    androidTarget()
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        commonMain.dependencies {
            api(project(":core:domain"))
            implementation(project(":core:platform"))
            implementation(libs.ktor.core)
            implementation(libs.sqldelight.flow)
            implementation(libs.serialization.json)
        }
        androidMain.dependencies {
            implementation(libs.ktor.okhttp)
            implementation(libs.sqldelight.android)
        }
        iosMain.dependencies {
            implementation(libs.ktor.darwin)
            implementation(libs.sqldelight.native)
        }
        commonTest.dependencies {
            implementation(libs.ktor.mock)
            implementation(libs.coroutines.test)
        }
        androidUnitTest.dependencies { implementation(libs.sqldelight.sqlite) }
    }
    sourceSets.commonTest.dependencies { implementation(kotlin("test")) }
}

android {
    namespace = "app.engtutor.data"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
}

sqldelight {
    databases {
        create("PracticeDatabase") { packageName.set("tutor.data.local") }
    }
}
