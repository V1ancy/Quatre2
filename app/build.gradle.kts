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
    }

    // Clé de signature fixe, pour que chaque APK puisse mettre à jour le précédent.
    // app/quatre.p12 est chiffré (AES-256) ; son mot de passe n'est PAS dans le dépôt :
    // sur GitHub il vient du secret QUATRE_SIGN_PASSWORD, en local de la variable d'environnement du même nom.
    val ks = file("quatre.p12")
    val signPw: String? = System.getenv("QUATRE_SIGN_PASSWORD")
    val hasKey = ks.exists() && !signPw.isNullOrEmpty()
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
