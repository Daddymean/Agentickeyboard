plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.androidx.room)
  alias(libs.plugins.roborazzi)
}

android {
  namespace = "io.github.daddymean.agentickeyboard"
  compileSdk { version = release(37) { minorApiLevel = 2 } }

  defaultConfig {
    applicationId = "com.aistudio.agentickeyboard.vqkymt"
    // :core (the personal context platform SDK) requires minSdk 34, and this
    // single-user platform targets Android 16. ML Kit GenAI's floor of 26 is
    // still satisfied. Never tools:overrideLibrary :core: it would crash on
    // older devices.
    minSdk = 34
    targetSdk = 36
    // KEYBOARD-048: must be > any pre-encryption APK (all of which shipped as 1).
    // Android then refuses a downgrade instead of letting an old build open the
    // encrypted file with framework SQLite and delete it as "corrupt".
    versionCode = 2
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    // Single source of truth for the Gemini model; the endpoint path is built
    // from this at runtime rather than hardcoded in the Retrofit annotation.
    buildConfigField("String", "GEMINI_MODEL", "\"gemini-3.5-flash\"")
  }

  androidResources {
    noCompress += listOf("tflite", "litertlm")
  }

  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      // The model benchmark harness is debug-only and never ships.
      buildConfigField("boolean", "MODEL_BENCHMARK", "false")
      // R8 shrinking/obfuscation, exercised by CI's assembleRelease step on
      // every push. Library consumer rules plus proguard-rules.pro cover the
      // reflective surfaces (see that file for the reasoning).
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Sign only when the upload keystore is actually available (local box or
      // release pipeline with secrets); otherwise produce an unsigned APK so
      // plain CI can still compile and verify the R8 build.
      val uploadKeystore = file(System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks")
      if (uploadKeystore.exists()) {
        signingConfig = signingConfigs.getByName("release")
      }
    }
    debug {
      // Model bake-off harness (src/debug/.../bench). Off by default; only a
      // debug build with -PmodelBenchmark=true enables the screen.
      val modelBenchmark = (project.findProperty("modelBenchmark") as String?) == "true"
      buildConfigField("boolean", "MODEL_BENCHMARK", modelBenchmark.toString())
      manifestPlaceholders["modelBenchmarkEnabled"] = modelBenchmark.toString()
      // Use the checked-in debug keystore only when present; otherwise fall back
      // to the default Android debug signing so fresh clones build unmodified.
      if (file("${rootDir}/debug.keystore").exists()) {
        signingConfig = signingConfigs.getByName("debugConfig")
      }
    }
  }
  // ABI splits replace the old ndk abiFilters (AGP rejects setting both).
  // LiteRT-LM ships arm64-v8a (~22 MB) + x86_64 (~26 MB) native libs.
  // ABI splits: one APK per ABI instead of bundling every ABI in one APK.
  // Phone installs use the arm64-v8a APK; the x86_64 APK is for emulators.
  // No per-ABI versionCode offset, so every split keeps defaultConfig.versionCode
  // and installs in place over the previous universal APK.
  // Output names become app-<abi>-<buildType>.apk (no app-<buildType>.apk).
  splits {
    abi {
      isEnable = true
      reset()
      include("arm64-v8a", "x86_64")
      isUniversalApk = false
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
}

// litertlm-android 0.19.1 ships Java 21 class files and Kotlin 2.4 metadata, so
// building requires JDK 21 (Kotlin 2.4.21 compiles directly against the AAR in
// LiteRtGemmaEngine, LiteRtTextEmbedder, and the debug LiteRtBenchRunner).

// Room schema history (exportSchema = true) so migrations are auditable.
//
// The Room Gradle plugin owns the schema directory rather than passing it to KSP
// as a bare argument. Every variant used to be pointed at this one directory, so
// a single Gradle invocation that builds more than one of them - `assemble`, or
// anything CodeQL's autobuild runs - had kspDebugKotlin and kspReleaseKotlin
// running Room's processor against it concurrently under org.gradle.parallel.
// One would read a schema the other was still writing and the build died on
// "Expected start of the object '{', but had 'EOF'". The plugin gives each
// variant its own output and reconciles them, so the race cannot happen.
room { schemaDirectory("$projectDir/schemas") }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(project(":core"))
  implementation(platform(libs.androidx.compose.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.concurrent.futures.ktx)
  // implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  // implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.mlkit.genai.proofreading)
  implementation(libs.mlkit.genai.rewriting)
  implementation(libs.mlkit.genai.summarization)
  implementation(libs.mlkit.genai.prompt)
  // genai-prompt pulls genai-common beta3; pin it so the beta1 task
  // libraries above resolve against the same (compatible) common version.
  implementation(libs.mlkit.genai.common)
  // KEYBOARD-037: handwriting recognition on the device. Its model (~20 MB) is downloaded from Google once,
  // only after Keith approves it in the journal; see docs/twin-handwriting.md.
  implementation(libs.mlkit.digital.ink)
  // LiteRT-LM 0.19.1 (Apache-2.0) for optional on-device EmbeddingGemma 2
  // and Gemma 4 E2B. Weights are downloaded after opt-in, never bundled.
  // The AAR is only reached through Java reflection, so kotlin-reflect is not needed.
  implementation(libs.litertlm.android) {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
  }
  // LiteRT 2.4.2 and the Google Tensor NPU runtime are deferred until a real Parakeet decoder exists.
  // LiteRT pulled in proprietary Google Play delivery libraries and FOREGROUND_SERVICE_DATA_SYNC,
  // and the Tensor runtime ships under redistribution-restricted terms (PR #274 review).
  implementation(libs.moshi.core)
  // KEYBOARD-048: SQLCipher 4 (BSD-3-Clause, Zetetic LLC) encrypts agentic_keyboard_database
  // with a random key wrapped by the Android Keystore; see db/KeyboardDbCrypto.kt.
  implementation(libs.sqlcipher.android)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}
