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
        versionCode = 2
        versionName = "2.0"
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
}

dependencies {
    implementation("com.alphacephei:vosk-android:0.3.75")          // mot d'activation + reconnaissance vocale hors ligne
    implementation("com.google.mlkit:translate:17.0.3")             // traduction hors ligne
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.1") // cerveau IA local (Gemma 4 E2B)
    implementation("net.java.dev.jna:jna:5.18.1@aar")
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
