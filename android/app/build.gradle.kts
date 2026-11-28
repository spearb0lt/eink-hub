plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing comes from environment variables so no secret lives in the repo:
//   EINKHUB_KEYSTORE (path to .jks), EINKHUB_KEYSTORE_PASS, EINKHUB_KEY_ALIAS (default "einkhub")
val ksPath: String? = System.getenv("EINKHUB_KEYSTORE")
val ksPass: String? = System.getenv("EINKHUB_KEYSTORE_PASS")

android {
    namespace = "io.github.spearb0lt.einkhub"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.spearb0lt.einkhub"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }

    signingConfigs {
        if (ksPath != null && ksPass != null) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = ksPass
                keyAlias = System.getenv("EINKHUB_KEY_ALIAS") ?: "einkhub"
                keyPassword = ksPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
