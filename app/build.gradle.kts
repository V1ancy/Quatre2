plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.quatre"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.quatre"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_shared") } }
    }
    buildFeatures { prefab = true }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    // Clé de signature fixe, pour que chaque APK puisse mettre à jour le précédent.
    // Clé et mot de passe sont publics dans ce dépôt (choix assumé : app perso, installée seulement depuis ses Releases).
    val ks = file("quatre.p12")
    val signPw = "quatre-sideload"
    val hasKey = ks.exists()
    signingConfigs {
        if (hasKey) create("sideload") {
            storeFile = ks
            storeType = "PKCS12"
            storePassword = signPw
            keyAlias = "quatre"
            keyPassword = signPw
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasKey) signingConfig = signingConfigs.getByName("sideload")
        }
        debug {
            if (hasKey) signingConfig = signingConfigs.getByName("sideload")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.google.oboe:oboe:1.9.3")
}
