plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    // Vitro, the Glassworks project's native Lovelace renderer, compiled as part of this app from its own folder
    // (../vitro: MPL-2.0 and MIT files with their notices, see ../vitro/README.md). Off unless switched on.
    sourceSets["main"].java.srcDir("../vitro/src/main/java")
    sourceSets["main"].res.srcDir("../vitro/src/main/res")
    sourceSets["main"].assets.srcDir("../vitro/src/main/assets")
    sourceSets["main"].resources.srcDir("../vitro/src/main/resources")   // Vitro's locale strings, theme variables and island scripts
    // The Music Assistant player (Sendspin), Glassworks' MIT player compiled from its own folder (../sendspin, see its README.md),
    // with its unit tests. It also holds the WebSocket client Vitro and the app use (dev.glassworks.sendspin.WsClient).
    sourceSets["main"].java.srcDir("../sendspin/src/main/java")
    sourceSets["test"].java.srcDir("../sendspin/src/test/java")
    sourceSets["test"].resources.srcDir("../sendspin/src/test/resources")

    namespace = "com.nimrod.mirrorkiosk"
    compileSdk = 35

    buildFeatures {
        buildConfig = true          // BuildConfig.VERSION_CODE: the version of the code actually running (AppUpdate)
    }

    defaultConfig {
        applicationId = "com.nimrod.mirrorkiosk"
        minSdk = 23          // the mirror runs Android 6.0.1 (API 23)
        targetSdk = 23       // keeps old-Android behavior: permissions granted at install, plain HTTP allowed
        // The app's version is its OWN, separate from the Home Assistant integration's (see CONTRIBUTING.md). Raise it only when the
        // app's code changes. versionCode must ALWAYS go up (Android refuses to install a lower one over a higher one).
        // From 0.13.8 on: versionCode = major x 1000000 + minor x 10000 + patch x 100 + test build (0.13.8 = 130800, test build
        // 0.13.8.1 = 130801, 1.0.0 = 1000000, 1.0.1 = 1000100). Test builds carry a fourth number; a release has three (its tag
        // app-vX.Y.Z must equal versionName). Nov 24-27, 2026 the test builds were all named 0.13.8.12 (versionCode 130812-130834);
        // they were going to be 0.14.0 (140000), and became release 1.0.0 instead (owner, Nov 28).
        // 1.0.1 (Dec 1, 2026): Vitro updated; the 2AO image keeps 1.0.0 built in and is offered 1.0.1 as its first update.
        // 1.1.0 (Dec 2, 2026): swipes apart from presence, one-sweep gesture setup, up and down, presence zone. Its test builds were
        // 1.1.0.1 to 1.1.0.7 (1010001-1010007), so a mirror that ran one of those takes the next release above 1010007, not this one.
        // 1.3.2 (Dec 15, 2026): a mirror on the native renderer reports "can't reach" again, so Home Assistant's new address reaches it.
        versionCode = 1040500
        versionName = "1.4.5"
        ndk { abiFilters += listOf("arm64-v8a") }   // the mirror's CPU; we only ship the 64-bit engine
    }

    // A release build normally runs Android's "lint" safety check first. With this project's mix of the Android Gradle Plugin and
    // GeckoView's newer Kotlin, the lint tool itself crashes (IncompatibleClassChangeError in its own code), which stopped the
    // first signed release. The app is small and CI compiles it on every push, so the release lint check is switched off.
    lint {
        checkReleaseBuilds = false
    }

    // Release signing. The key is NEVER in git: CI restores it from a GitHub secret and passes its location and passwords in
    // through these environment variables. Without them (a normal build on your own computer) no release key is used.
    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("GP_KEYSTORE_FILE")
            if (keystorePath != null && file(keystorePath).exists()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("GP_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("GP_KEY_ALIAS")
                keyPassword = System.getenv("GP_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // Java's newer library classes (java.time, streams) on Android 6, which lacks them: the build copies in what the code
        // uses. Vitro's energy dashboard and clock use java.time, and Glassworks builds Vitro the same way (desugar_jdk_libs below).
        isCoreLibraryDesugaringEnabled = true
    }
    androidResources {
        noCompress += "tflite"          // the wake-word models are read as they are
    }
    packaging {
        // Firefox's own APK ships its native libraries extracted; do the same.
        jniLibs { useLegacyPackaging = true }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // GeckoView is built with a newer Kotlin than some toolchains read; tolerate the newer metadata.
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    // Firefox 143's engine, 64-bit ARM only (same engine as the Firefox 143 that already runs on the mirror)
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:143.0.20251003115653")
    // live cameras (camera/): Android's ExoPlayer (Media3, Apache 2.0) plays Home Assistant's HLS camera streams. Not a WebRTC library:
    // GeckoView already carries Google's org.webrtc classes, and a second copy cannot be packed into the same app.
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    // casting (CastPlayer): DASH (.mpd, what Grayjay sends for most YouTube videos) and RTSP (most local cameras' own stream)
    implementation("androidx.media3:media3-exoplayer-dash:1.4.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.4.1")
    // Noise encryption for the ESPHome-style server (EspNoise.kt): Curve25519, ChaCha20-Poly1305. Signal's MIT build, pure Java.
    implementation("org.signal.forks:noise-java:0.1.1")
    // Runs the bundled wake-word models (WakeWord.kt). Apache-2.0; adds about 3.4 MB for the mirror's 64-bit CPU.
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    // Vitro's SVG pictures (picture cards, an SVG entity picture or theme image). Apache-2.0.
    implementation("com.caverock:androidsvg-aar:1.4")
    // the java.time and friends that isCoreLibraryDesugaringEnabled (above) copies in for Android 6. GPL-2.0 with the Classpath
    // exception, from Google (Android's own build tools); same version Glassworks builds Vitro with.
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    testImplementation("junit:junit:4.13.2")
    // The Sendspin tests read and write JSON; Android's own org.json is only a stub in unit tests.
    testImplementation("org.json:json:20250517")
}
