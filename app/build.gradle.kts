plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.assistantbadge"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.assistantbadge"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    // Cle fixe (usage perso, depot prive) : les mises a jour s'installent par-dessus sans desinstaller
    signingConfigs {
        create("badge") {
            storeFile = file("badge.jks"); storePassword = "badge-local"
            keyAlias = "badge"; keyPassword = "badge-local"
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("badge") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.alphacephei:vosk-android:0.3.75")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
}
