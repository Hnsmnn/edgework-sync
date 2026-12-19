plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val run = System.getenv("GITHUB_RUN_NUMBER") ?: "1"
val keystore = System.getenv("KEYSTORE_FILE")

android {
    namespace = "de.edgework.sync"
    compileSdk = 35
    defaultConfig {
        applicationId = "de.edgework.sync"
        minSdk = 26
        targetSdk = 34
        versionCode = run.toInt()
        versionName = "1.0.$run"
    }
    signingConfigs {
        create("release") {
            if (keystore != null) {
                storeFile = file(keystore)
                storePassword = System.getenv("KEYSTORE_PASS")
                keyAlias = "edgework"
                keyPassword = System.getenv("KEYSTORE_PASS")
                storeType = "pkcs12"
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
