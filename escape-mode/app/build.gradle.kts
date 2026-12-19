plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.zombieplay.escapemode"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.zombieplay.bricha"
        minSdk = 26
        targetSdk = 35
        // The build workflow sets these, so every published build gets a higher number.
        versionCode = System.getenv("ESCAPE_VERSION_CODE")?.toIntOrNull() ?: 2
        versionName = System.getenv("ESCAPE_VERSION_NAME") ?: "1.1"
    }

    // The same key must sign every version, otherwise Android refuses to update the app.
    // The key is kept in the project (signing-key.p12), as the owner chose, so every build,
    // here or on GitHub, can install over the previous one. ESCAPE_KEYSTORE_FILE overrides it.
    signingConfigs {
        create("stable") {
            storeFile = file(System.getenv("ESCAPE_KEYSTORE_FILE") ?: "signing-key.p12")
            storePassword = "escapemode"
            keyAlias = "escapemode"
            keyPassword = "escapemode"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("stable")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("stable")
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
