plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "gonzalo.chachalaca"
    compileSdk = 35
    // El workflow usa el NDK que ya trae el servidor de GitHub (si no, Gradle baja el suyo).
    System.getenv("NDK_VERSION")?.takeIf { it.isNotBlank() }?.let { ndkVersion = it }

    defaultConfig {
        applicationId = "gonzalo.chachalaca"
        minSdk = 29
        targetSdk = 35
        // El workflow pone el número de compilación.
        val numero = (System.getenv("NUMERO") ?: "1").toInt()
        versionCode = numero
        versionName = "2.0-$numero"
        // Solo 64 bits ARM (el Redmagic); la librería de WebP se compila con el NDK.
        ndk { abiFilters += "arm64-v8a" }
    }

    // libwebp (stickers animados de WhatsApp). El workflow descarga su código en app/src/main/cpp/libwebp.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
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
