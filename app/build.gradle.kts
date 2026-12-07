import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: point CAMPIP_SIGNING (or ~/.android-keys/campip-release.properties) at a
// properties file with storeFile, storePassword, keyAlias, keyPassword. Without one, release
// builds fall back to the debug key so anyone can build and sideload.
val signingFile = file(System.getenv("CAMPIP_SIGNING") ?: "${System.getProperty("user.home")}/.android-keys/campip-release.properties")
val signingProps = Properties().apply { if (signingFile.exists()) signingFile.inputStream().use { load(it) } }

android {
    namespace = "com.alden.campip"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.alden.campip"
        minSdk = 28
        // 34 on purpose: the box runs Android 14, and 35 adds boot-start limits on media services.
        targetSdk = 34
        versionCode = 2
        versionName = "1.0.0"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    signingConfigs {
        if (signingProps.isNotEmpty()) create("release") {
            storeFile = file(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    // Optional personal resource overrides (e.g. a different launcher icon), kept out of git:
    // build with -PlocalRes to use the files in local/res instead of the defaults.
    if (project.hasProperty("localRes")) sourceSets["release"].res.srcDir("../local/res")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(17) }
}

dependencies {
    val media3 = "1.8.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-rtsp:$media3")
    implementation("androidx.core:core-ktx:1.15.0")
}
