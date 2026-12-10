plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "gonzalo.chachalaca"
    compileSdk = 35

    defaultConfig {
        applicationId = "gonzalo.chachalaca"
        minSdk = 29
        targetSdk = 35
        // El workflow pone el número de compilación.
        val numero = (System.getenv("NUMERO") ?: "1").toInt()
        versionCode = numero
        versionName = "1.0-$numero"
    }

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
        checkReleaseBuilds = false
        abortOnError = false
    }
}

