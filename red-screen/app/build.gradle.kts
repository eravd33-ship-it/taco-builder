plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.zombieplay.redscreen"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.zombieplay.redscreen"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }

    // The release APK comes out unsigned on purpose: the signing key is not kept in this public project.
    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = false
        disable += setOf("HardcodedText", "SetTextI18n")
    }
}

// No libraries: less that can crash.
dependencies {
    testImplementation("junit:junit:4.13.2")
}
