import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Tor: only the native executable from the Tor Project's Android package, not its service classes.
// The app runs and controls the process itself, as Crypto Pigeon does.
val torBinary: Configuration by configurations.creating
val packagedAbis = listOf("arm64-v8a", "x86_64")
val extractTor = tasks.register<Sync>("extractTor") {
    from({ torBinary.map { zipTree(it) } })
    include(packagedAbis.map { "jni/$it/libtor.so" })
    into(layout.buildDirectory.dir("generated/tor"))
}
tasks.named("preBuild") { dependsOn(extractTor) }

android {
    namespace = "app.pocketcalc"
    compileSdk = 36
    // Needed only to strip libsignal's debug symbols (~100 MB per ABI unstripped).
    ndkVersion = "28.2.13676358"

    defaultConfig {
        // Neutral on purpose: this ID is visible in Settings and cannot change after release.
        applicationId = "app.pocketcalc"
        minSdk = 26
        targetSdk = 36
        // Only ever goes up, whatever the name says: Android refuses an update with a lower one.
        versionCode = 4
        versionName = "0.1.0-alpha"
        // -PactivationKey=<base64>: the public half of the website's key (one download, one phone). Without it, as in
        // any build from source, the app asks for no activation.
        buildConfigField("String", "ACTIVATION_KEY", "\"${findProperty("activationKey") ?: ""}\"")
        // Phones are arm64; x86_64 is only for the emulator.
        ndk { abiFilters += packagedAbis }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                // The pet's model is built for phones (debug adds the emulator, below), and always as an optimized
                // build: a debug llama.cpp is far too slow to judge anything by.
                abiFilters("arm64-v8a")
                arguments += "-DCMAKE_BUILD_TYPE=Release"
            }
        }
    }

    // llama.cpp for the pet's model: src/main/cpp.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    // The release key never lives in the repo: -PreleaseSigning=<path to a .properties file with
    // storeFile, storePassword, keyAlias, keyPassword>. Without it the release APK is left unsigned.
    signingConfigs {
        (findProperty("releaseSigning") as String?)?.let { path ->
            val key = Properties().apply { file(path).inputStream().use { load(it) } }
            create("release") {
                storeFile = file(key.getProperty("storeFile"))
                storePassword = key.getProperty("storePassword")
                keyAlias = key.getProperty("keyAlias")
                keyPassword = key.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // The pet's model on the emulator too, to check it works there. Its timings mean nothing for a phone.
            externalNativeBuild { cmake { abiFilters("x86_64") } }
            // Only for checking UI on a device: build with -PallowScreenshots=true. Never on by default.
            buildConfigField("boolean", "ALLOW_SCREENSHOTS", (findProperty("allowScreenshots") == "true").toString())
        }
        release {
            // -PreleaseTest=true: the release build under another app ID, to try it on a phone next to the real app.
            if (findProperty("releaseTest") == "true") applicationIdSuffix = ".rtest"
            signingConfig = signingConfigs.findByName("release")
            buildConfigField("boolean", "ALLOW_SCREENSHOTS", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // libsignal uses java.time and other APIs newer than minSdk 26.
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // -PwithBrain=<folder holding the pet's .gguf>: the complete setup APK (about 1 GB), for a first install. Updates
    // are built without it: the brain, once unpacked, stays on the phone (PetModelFile).
    (findProperty("withBrain") as String?)?.let { sourceSets["main"].assets.srcDir(file(it)) }
    androidResources { noCompress += "gguf" }

    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/tor/jni"))

    packaging {
        resources {
            // libsignal-client ships desktop natives for JVM tests; the APK only needs the Android ones.
            excludes += listOf(
                "libsignal_jni*.dylib",
                "signal_jni*.dll",
                "libsignal_jni*.dll",
                "libsignal_jni*.so",
                "META-INF/versions/**",
            )
        }
        jniLibs {
            excludes += "**/libsignal_jni_testing.so"
            // Tor runs as its own process, so libtor.so must be extracted to disk where it can be executed.
            useLegacyPackaging = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.bouncycastle)
    implementation(libs.libsignal.android)
    implementation(libs.libsignal.client)
    implementation(libs.sqlcipher) { artifact { type = "aar" } }
    implementation(libs.androidx.sqlite)
    implementation(libs.zxing.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    // Mochi in 3D: Filament renders her and gltfio plays her clips (assets/pet/mochi.glb).
    implementation(libs.filament.android)
    implementation(libs.gltfio.android)
    torBinary(libs.tor.android) { artifact { type = "aar" } }

    coreLibraryDesugaring(libs.desugar.jdk.libs)

    testImplementation(libs.junit)
    // Android's org.json is a stub on the JVM; the real library lets the import parsers run in unit tests.
    testImplementation(libs.org.json)

    // On-phone checks of the pet's model: timing, memory and sample replies.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.junit)
}
