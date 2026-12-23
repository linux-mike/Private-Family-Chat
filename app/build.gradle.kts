import java.util.Properties
import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// The release signing key lives outside the repository (see README). Without it, release builds are unsigned.
val keystoreProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".familychat/keystore/keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

// Which server the app talks to: -PserverUrl=https://chat.your-domain.example on the command line, or a line
// familychat.serverUrl=https://chat.your-domain.example in local.properties (which is not in the repository).
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
val exampleServerUrl = "https://chat.example.com"
val serverUrl: String = (providers.gradleProperty("serverUrl").orNull ?: localProps.getProperty("familychat.serverUrl") ?: exampleServerUrl).trimEnd('/')
// Where the pictures of the map come from. OpenStreetMap's own servers by default (see their usage policy);
// another source: -PmapTiles=… or familychat.mapTiles=… in local.properties.
val mapTiles: String = providers.gradleProperty("mapTiles").orNull ?: localProps.getProperty("familychat.mapTiles") ?: "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
val serverHost: String = URI(serverUrl).host ?: error("serverUrl is not a web address: $serverUrl")

android {
    namespace = "app.familychat.android"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "app.familychat.android"
        minSdk = 26
        targetSdk = 37
        versionCode = 27
        versionName = "0.13.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "SERVER_URL", "\"$serverUrl\"")
        buildConfigField("String", "MAP_TILES", "\"$mapTiles\"")
        manifestPlaceholders["serverHost"] = serverHost   // invite links https://<host>/i/… open the app
    }
    signingConfigs {
        if (keystoreProps.containsKey("storeFile")) {
            create("release") {
                storeFile = File(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }
    buildTypes {
        debug {
            ndk { abiFilters += setOf("arm64-v8a", "x86_64") }   // x86_64 for the emulator
        }
        release {
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            ndk { abiFilters += "arm64-v8a" }
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    packaging {
        jniLibs.excludes += "**/libsignal_jni_testing.so"
        // libsignal-client ships desktop native libraries that are useless on Android
        resources.excludes += setOf("libsignal_jni*.so", "libsignal_jni*.dylib", "signal_jni*.dll", "META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation(project(":core"))
    implementation(libs.libsignal.android)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.core.ktx)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.service)
    implementation(libs.lifecycle.process)
    implementation(libs.navigation.compose)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.sqlcipher)
    implementation(libs.zxing.core)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    // Converts videos to a smaller size on the phone before sending. Works offline; no service behind it.
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    // The camera inside the app (photos, videos, round video notes). Works on the phone alone: no Google services.
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.video)
    implementation(libs.camera.view)
    // Calls: sound and picture from phone to phone. Google's WebRTC, as built and published by the LiveKit project.
    implementation(libs.webrtc)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)   // the empty screen that UI tests draw into; not in the release
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.kotlin.test)
    androidTestImplementation(libs.coroutines.test)
}

// Room writes the database layout of every schema version here; the files are committed so migrations can be checked.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// An app for phones that points at the example address would be of no use to anyone.
val serverIsExample = serverUrl == exampleServerUrl
tasks.matching { it.name in setOf("assembleRelease", "bundleRelease", "packageRelease") }.configureEach {
    doFirst {
        check(!serverIsExample) { "Set your server first: -PserverUrl=https://… or familychat.serverUrl=https://… in local.properties (see README)." }
    }
}
