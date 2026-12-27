plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Stand-ins with the real package names, so the emulator tests exercise the real detection.
android {
    namespace = "com.zombieplay.fakeapps"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1"
    }
    flavorDimensions += "app"
    productFlavors {
        create("tiktok") { applicationId = "com.zhiliaoapp.musically" }
        create("youtube") { applicationId = "com.google.android.youtube" }
        create("whatsapp") { applicationId = "com.whatsapp" }
        create("store") { applicationId = "com.android.vending" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
