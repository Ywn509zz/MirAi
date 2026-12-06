plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Sōma : l'assistant de MirAi (appui long sur le bouton latéral, comme Gemini).
android {
    namespace = "com.mirai.soma"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mirai.soma"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
