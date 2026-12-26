import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    packaging {
        // Both engines ship FFmpeg 9; the app's own copy (below) is MPV's fuller build and wins.
        jniLibs.pickFirsts += listOf("avcodec", "avformat", "avutil", "swresample", "swscale").map { "lib/*/lib$it.so" }
    }

    namespace = "com.morivia.tv"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.morivia.tv"
        minSdk = 24
        targetSdk = 37
        // versionCode +1 per build.
        versionCode = 396
        versionName = "0.1"
        // The TV's processors and the emulator's.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86") }
        // The account server: Morivia's own Supabase project (public client values kept in local.properties).
        buildConfigField("String", "ACCOUNT_URL", "\"${localProps.getProperty("MORIVIA_SUPABASE_URL", "")}\"")
        buildConfigField("String", "ACCOUNT_KEY", "\"${localProps.getProperty("MORIVIA_SUPABASE_KEY", "")}\"")
        // Where new versions are published: nowhere yet, so the app does not look for updates.
        buildConfigField("String", "UPDATE_URL", "\"${localProps.getProperty("MORIVIA_UPDATE_URL", "https://api.github.com/repos/OckePocke9/MoriviaTVApplication/releases")}\"")
        buildConfigField("String", "SIMKL_ID", "\"${localProps.getProperty("SIMKL_CLIENT_ID", "")}\"")
        buildConfigField("String", "MDBLIST_ID", "\"${localProps.getProperty("MDBLIST_CLIENT_ID", "")}\"")
        buildConfigField("String", "TRAKT_ID", "\"${localProps.getProperty("TRAKT_CLIENT_ID", "")}\"")
        // Test builds only (-PofflineTrailer=true): Trailer opens the trailer screen with every YouTube request still
        // shut off, so going back from it can be tried without YouTube. Always false in builds that are handed out.
        buildConfigField("boolean", "OFFLINE_TRAILER_TEST", (project.findProperty("offlineTrailer") == "true").toString())
        buildConfigField("String", "TRAKT_SECRET", "\"${localProps.getProperty("TRAKT_CLIENT_SECRET", "")}\"")
    }

    signingConfigs {
        create("morivia") {
            val releaseStore = localProps.getProperty("MORIVIA_RELEASE_STORE_FILE")
            if (releaseStore != null) {
                storeFile = file(releaseStore)
                storePassword = localProps.getProperty("MORIVIA_RELEASE_STORE_PASSWORD")
                keyAlias = localProps.getProperty("MORIVIA_RELEASE_KEY_ALIAS")
                keyPassword = localProps.getProperty("MORIVIA_RELEASE_KEY_PASSWORD")
            } else {
                // This computer's Android debug key, so every local build updates the installed app.
                storeFile = file("${System.getProperty("user.home")}/.android/debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("morivia")
        }
        debug {
            signingConfig = signingConfigs.getByName("morivia")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The app's languages; libraries' other translations are left out.
    androidResources {
        localeFilters += listOf(
            "en", "b+sr+Latn", "be", "bg", "br", "bs", "ca", "cs", "cy", "da", "de", "el", "es", "et", "eu", "fi", "fo", "fr",
            "fy", "ga", "gd", "gl", "hr", "hu", "is", "it", "lb", "lt", "lv", "mk", "mt", "nb", "nl", "nn", "no", "pl", "pt-rPT",
            "rm", "ro", "ru", "se", "sk", "sl", "sq", "sr", "sv", "uk", "b+smn", "an", "b+smj", "b+sms", "cv", "ba", "kw", "gv", "b+csb", "wa", "b+sma", "ji", "li", "ka", "hy", "b+fur", "la", "b+dsb", "b+hsb", "b+ast", "sc", "b+gsw", "b+nds", "co", "oc", "tt", "kk", "az", "tr",
        )
    }

    // The app changes its own language, so every language stays in the app (also if it is ever built as a bundle).
    bundle {
        language { enableSplit = false }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

// The texts are read by a test (NamesInLanguagesTest), so a changed text runs the tests again.
tasks.withType<Test>().configureEach { inputs.dir("src/main/res") }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.05.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.13.0")
    // Installs the baseline profile on sideloaded installs, so screens and animations run compiled code from the start.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    // QR codes for signing in from a phone.
    implementation("com.google.zxing:core:3.5.4")
    // Plugins: QuickJS (Apache 2.0) runs the providers, jsoup (MIT) reads web pages for them.
    implementation("io.github.dokar3:quickjs-kt-android:1.1.3")
    implementation("org.jsoup:jsoup:1.24.1")
    // Torrent (P2P) sources: libtorrent through its Java binding (MIT). Off until the viewer turns it on.
    val torrent = "2.1.0-39"
    implementation("org.libtorrent4j:libtorrent4j:$torrent")
    for (abi in listOf("arm64", "arm", "x86")) implementation("org.libtorrent4j:libtorrent4j-android-$abi:$torrent")
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-ui-compose:$media3")
    implementation("androidx.media3:media3-session:$media3")
    // The second player engine, for files Media3 cannot handle: libmpv (GPL 3.0). Listed before the
    // decoder library so its fuller FFmpeg build is the one packaged.
    implementation("dev.jdtech.mpv:libmpv:1.1.0")
    // FFmpeg decoders for sound the device cannot decode itself, such as DTS and TrueHD (GPL 3.0).
    implementation("io.github.anilbeesetti:nextlib-media3ext:$media3-0.19.0")
    // Subtitle sync to speech: ONNX Runtime (MIT) runs the Silero voice model, downloaded when first used.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    testImplementation("junit:junit:4.13.2")
    // The real org.json, so account answers can be read in unit tests (Android's is only a stub there).
    testImplementation("org.json:json:20261213")
}

// The decoder library and MPV both carry FFmpeg 9 under the same file names. MPV needs its fuller
// build, which also serves the decoders, so it is unpacked here and packaged as the app's own.
val fullFfmpeg: Configuration by configurations.creating { isTransitive = false }
dependencies { fullFfmpeg("dev.jdtech.mpv:libmpv:1.1.0@aar") }
val unpackFfmpeg = tasks.register<Sync>("unpackFfmpeg") {
    from({ zipTree(fullFfmpeg.singleFile) }) {
        include("jni/*/libav*.so", "jni/*/libsw*.so")
        eachFile { path = path.removePrefix("jni/") }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("ffmpeg-full"))
}
android.sourceSets.getByName("main").jniLibs.directories.add("build/ffmpeg-full")
tasks.named("preBuild") { dependsOn(unpackFfmpeg) }
