plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// One permanent signing key, so each new APK installs over the last one (Android refuses an update signed
// with a different key). The key file is never committed: CI writes it to signing/sms-cleaner.p12 from the
// ANDROID_KEYSTORE_B64 secret, and its password comes from ANDROID_KEYSTORE_PASSWORD. See signing/README.md.
// Without them, Android's usual throwaway debug key is used.
val signingPassword: String? = System.getenv("ANDROID_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val signingFile = rootProject.file("signing/sms-cleaner.p12")

android {
    namespace = "com.smscleaner"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.smscleaner"
        minSdk = 29 // RoleManager (needed to become the default SMS app for deleting)
        targetSdk = 35
        // CI passes the build number so every new APK counts as newer; local builds stay at 1.
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = "1.0.$versionCode"
    }
    signingConfigs {
        if (signingPassword != null && signingFile.exists()) create("shared") {
            storeFile = signingFile
            storePassword = signingPassword
            keyAlias = "smscleaner"
            keyPassword = signingPassword
        }
    }
    buildTypes {
        getByName("debug") { signingConfigs.findByName("shared")?.let { signingConfig = it } }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
