plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Build-Nummer kommt von GitHub Actions → jede neue APK hat eine höhere Version
val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "de.feuerholzweber.canlab"
    compileSdk = 34

    defaultConfig {
        applicationId = "de.feuerholzweber.canlab"
        minSdk = 28
        targetSdk = 28          // Radio läuft mit Android 9
        versionCode = runNumber
        versionName = "0.2.$runNumber"
    }
    // Fester Schlüssel, damit sich Updates über die alte Version installieren lassen
    signingConfigs {
        create("fest") {
            storeFile = file("canlab.keystore")
            storePassword = "canlab"
            keyAlias = "canlab"
            keyPassword = "canlab"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("fest")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fest")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
