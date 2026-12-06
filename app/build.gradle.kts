import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("androidx.baselineprofile")
}

// Release signing: keystore.properties (not versioned) at the project root,
// with storeFile, storePassword, keyAlias and keyPassword. Without this file, the release is not signed.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

// Client ID of the Simkl application of Télé (AUTH V2, no secret): from the SIMKL_CLIENT_ID secret of the
// repository in the release build, empty elsewhere (each user then enters the ID of their own Simkl app). Letters
// and digits only: it is written into the generated code.
val simklClientId = (System.getenv("SIMKL_CLIENT_ID") ?: providers.gradleProperty("simklClientId").orNull).orEmpty().trim()
    .takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }.orEmpty()

// Version set by semantic-release in gradle.properties; versionCode = MAJOR * 1000000 + MINOR * 1000 + PATCH.
// A dev build ("1.0.0-dev.12") has the code of its core version: it updates over the same release, never over a newer one.
val appVersion = providers.gradleProperty("appVersion").get()
val appVersionCode = appVersion.substringBefore('-').split(".").map { it.toInt() }.let { (major, minor, patch) ->
    major * 1_000_000 + minor * 1_000 + patch
}.coerceAtLeast(1)

android {
    namespace = "io.github.sim7b.tele"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.sim7b.tele"
        minSdk = 26
        // 35, not 36 yet: from 36 predictive back is on by default and the Back key no longer reaches
        // the app as a key event (side panels, favorite move mode handle it as such)
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersion
        buildConfigField("String", "SIMKL_CLIENT_ID", "\"$simklClientId\"")

        vectorDrawables {
            useSupportLibrary = true
        }
        // Only native code: Conscrypt. Android TV devices are ARM; x86_64 for the emulator
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        if (keystoreProperties.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // VERSION_NAME in the user agent of the subtitle requests
        buildConfig = true
    }

    // Robolectric tests (app startup) read the merged resources
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // README screenshots (ReadmeScreenshots): written only with -Ptele.screenshots=<folder from the root>
        unitTests.all { test ->
            providers.gradleProperty("tele.screenshots").orNull?.let {
                test.systemProperty("tele.screenshots", rootProject.file(it).absolutePath)
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // Core Android & Lifecycle
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.activity:activity-compose:1.13.0")

    // Jetpack Compose for TV (Official modern TV UI)
    implementation("androidx.tv:tv-foundation:1.0.0")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-core:1.7.8")

    // AndroidX Media3 (ExoPlayer - Modern Video Player engine)
    val media3Version = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")
    // Player HTTP transport through OkHttp: connections shared with the API, headers controlled per host
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version")
    // Chromecast (phones and tablets only: never initialized on a TV). Its Compose button is not used:
    // without its Compose BOM, the app keeps its own Compose versions (the TV runs the same libraries)
    implementation("androidx.media3:media3-cast:$media3Version") {
        exclude(group = "androidx.compose")
        exclude(group = "androidx.compose.material3")
    }
    // Device picker and Chromecast dialogs (AppCompat dialogs), at the versions media3-cast was built with
    implementation("androidx.mediarouter:mediarouter:1.9.0")
    // "Play next" row of the Android TV home (movies and series started)
    implementation("androidx.tvprovider:tvprovider:1.1.0")
    implementation("androidx.appcompat:appcompat:1.8.0")

    // QR codes of the API key pages (encoder only)
    implementation("com.google.zxing:core:3.5.4")

    // Installs the startup profile (src/main/generated/baselineProfiles) on the TVs that sideload the APK
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    baselineProfile(project(":baselineprofile"))

    // Image loading for Channel Logos (Coil)
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Coroutines for background M3U streaming & network operations
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // HTTP Client (OkHttp for resilient IPTV streams)
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    // DNS over HTTPS (Settings → Playback → DNS): same project and version as OkHttp
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:5.5.1")
    // TLS 1.3 on Android 9 and older (their system TLS stops at 1.2), see TlsCompat
    implementation("org.conscrypt:conscrypt-android:2.9.0")

    // Streaming JSON reader (okio-based, shared with OkHttp) for the large provider lists
    implementation("com.squareup.moshi:moshi:1.15.2")

    testImplementation("junit:junit:4.13.2")
    // Real org.json implementation: the Android stub throws in local unit tests
    testImplementation("org.json:json:20260814")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    // Android runtime on the JVM: the ViewModel is built as at app startup
    testImplementation("org.robolectric:robolectric:4.18.1")
    // Main dispatcher of the tests: runs coroutines at once, as Dispatchers.Main.immediate on the device
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    // Compose UI tests on the JVM (Robolectric): focus and remote navigation of the screens
    testImplementation("androidx.compose.ui:ui-test-junit4:1.11.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.11.0")
}

// The startup profile is generated on request (Baseline profile workflow), not at every build, and kept in the sources
baselineProfile {
    automaticGenerationDuringBuild = false
    saveInSrc = true
    mergeIntoMain = true
}

// JVM unit tests: Conscrypt from Robolectric (conscrypt-openjdk-uber, with its Linux library), not the Android one
// of the app, whose native library only exists on Android (Robolectric installs Conscrypt before every test)
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "org.conscrypt", module = "conscrypt-android")
}

configurations.configureEach {
    if (name == "compileClasspath" || name == "runtimeClasspath"
            || name.endsWith("CompileClasspath") || name.endsWith("RuntimeClasspath")) {
        resolutionStrategy.activateDependencyLocking()
    }
}
