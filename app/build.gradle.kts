plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.reborn.doctor"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.reborn.doctor"
        minSdk = 22          // older Fire TV sticks (Fire OS 5) included
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        // Reborn's server comes from the GitHub secret PROVIDER_SERVER, so it's never in the public code
        buildConfigField("String", "PROVIDER_SERVER", "\"${(System.getenv("PROVIDER_SERVER") ?: "").trim()}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so the APK installs straight away.
            // Swap for a proper Reborn signing key when you're ready.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.core:core:1.12.0") // FileProvider, for installing updates // QR code for the support report
}
