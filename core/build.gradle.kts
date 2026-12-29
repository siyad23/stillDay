// Platform-neutral planner logic shared by the Android app and the desktop app.
plugins {
    kotlin("multiplatform")
    id("com.android.library")
    kotlin("plugin.serialization")
}
kotlin {
    androidTarget()
    jvm("desktop")
    jvmToolchain(17)
    sourceSets {
        commonMain.dependencies {
            api(project(":domain"))
            api("androidx.datastore:datastore-preferences-core:1.1.7")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
            api("com.squareup.okhttp3:okhttp:4.12.0")
        }
        val desktopTest by getting {
            dependencies {
                implementation("junit:junit:4.13.2")
                implementation("com.squareup.okhttp3:mockwebserver:4.12.0")
            }
        }
    }
}
android {
    namespace = "dev.stillday.core"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
