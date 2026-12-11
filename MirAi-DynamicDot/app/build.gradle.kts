plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mirai.dynamicdot"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mirai.dynamicdot"
        minSdk = 33          // S7 LineageOS 21 = Android 14, A52 UN1CA = Android 15
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
        // Téléphones : arm64 seulement. Pour les VM de test (émulateurs Intel sans traduction ARM, ex. Android 13) :
        // ./gradlew :app:assembleDebug -Pmirai.abis=arm64-v8a,x86_64
        ndk { abiFilters += (findProperty("mirai.abis") as String?)?.split(",")?.map { it.trim() } ?: listOf("arm64-v8a") }
    }
    ndkVersion = "29.0.14206865"
    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" }
    }
    packaging {
        // bibliothèque native gardée non compressée dans l'APK : chargée telle quelle par le processus Bluetooth
        jniLibs { useLegacyPackaging = false }
        // métadonnées Kotlin lues seulement par kotlin-reflect, absent du projet
        resources { excludes += "**/*.kotlin_builtins" }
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
}

// remplace kotlinOptions (déprécié en Kotlin 2.x) : même cible JVM 17
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    compileOnly("de.robv.android.xposed:api:82")
}
