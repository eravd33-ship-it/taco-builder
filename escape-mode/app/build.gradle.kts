plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.zombieplay.escapemode"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.zombieplay.escape"
        minSdk = 26
        targetSdk = 35
        // The build workflow sets these, so every published build gets a higher number.
        versionCode = System.getenv("ESCAPE_VERSION_CODE")?.toIntOrNull() ?: 2
        versionName = System.getenv("ESCAPE_VERSION_NAME") ?: "1.1"
    }

    // The same key must sign every version, otherwise Android refuses to update the app.
    // The workflow writes it from the ESCAPE_MODE_KEYSTORE secret; without it, the debug key is used.
    val keystorePath = System.getenv("ESCAPE_KEYSTORE_FILE")
    signingConfigs {
        if (keystorePath != null) {
            create("stable") {
                storeFile = file(keystorePath)
                storePassword = "escapemode"
                keyAlias = "escapemode"
                keyPassword = "escapemode"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("stable") ?: signingConfigs.getByName("debug")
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Play services pulls in an old Fragment that breaks permission requests; use a current one.
    implementation("androidx.fragment:fragment-ktx:1.8.5")

    testImplementation("junit:junit:4.13.2")
}
