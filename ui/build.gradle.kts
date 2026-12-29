// Compose screens shared by the Android app and the desktop app. Platform features come from PlatformServices.
plugins {
    kotlin("multiplatform")
    id("com.android.library")
    kotlin("plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}
kotlin {
    androidTarget()
    jvm("desktop")
    jvmToolchain(17)
    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
            api(compose.runtime)
            api(compose.foundation)
            api(compose.material3)
            api(compose.ui)
            implementation(compose.materialIconsExtended)
            implementation(compose.components.resources)
            api("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
        }
        androidMain.dependencies {
            implementation("androidx.core:core-ktx:1.16.0")
        }
        val desktopTest by getting {
            dependencies {
                implementation("junit:junit:4.13.2")
                implementation(compose.desktop.currentOs)
                @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
                implementation(compose.uiTest)
            }
        }
    }
}
compose.resources {
    packageOfResClass = "dev.stillday.ui.resources"
}
android {
    namespace = "dev.stillday.ui"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
