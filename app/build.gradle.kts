import com.android.build.api.variant.FilterConfiguration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ABIs that ship every native lib: litertlm-android has no armeabi-v7a or x86 .so, so a 32-bit APK could not translate.
val shippedAbis = listOf("arm64-v8a", "x86_64")
// Offset added to versionCode * 10 per APK; the higher code wins when several APKs fit a device.
val abiVersionOffset = mapOf("arm64-v8a" to 2, "x86_64" to 1)
// -Ptextify.abi=<abi>|universal builds that one APK (scripts/ci.py); unset = one APK per ABI plus a universal one.
val abiSelection = providers.gradleProperty("textify.abi").orNull
require(abiSelection == null || abiSelection == "universal" || abiSelection in shippedAbis) {
    "expected textify.abi in ${shippedAbis + "universal"}, got $abiSelection"
}
val splitAbis = when (abiSelection) {
    null -> shippedAbis
    "universal" -> emptyList()
    else -> listOf(abiSelection)
}
val baseVersionCode = 3

android {
    namespace = "us.jhangy.textify"
    compileSdk = 36

    defaultConfig {
        applicationId = "us.jhangy.textify"
        minSdk = 26
        targetSdk = 36
        versionCode = baseVersionCode
        versionName = "0.0.1"
    }

    splits {
        abi {
            isEnable = abiSelection != "universal"
            reset()
            include(*splitAbis.toTypedArray())
            isUniversalApk = abiSelection == null
        }
    }
    if (abiSelection == "universal") defaultConfig { ndk { abiFilters += shippedAbis } }

    // Release signing: env vars when TEXTIFY_STORE_FILE is in the environment (CI secrets; blank = explicitly unsigned,
    // scripts/ci.py --unsigned), else <root>/signing/keystore.properties (gitignored, store path relative to the root).
    // Neither present = fail: a missing key file must never silently produce a differently signed APK.
    val signingFile = rootProject.file("signing/keystore.properties")
    val signingProps = Properties()
    if (System.getenv("TEXTIFY_STORE_FILE") == null) {
        check(signingFile.isFile) {
            "expected TEXTIFY_STORE_FILE in the environment or ${signingFile} with TEXTIFY_STORE_FILE/STORE_PASSWORD/KEY_ALIAS/KEY_PASSWORD, got neither"
        }
        signingFile.reader().use(signingProps::load)
    }
    fun signingValue(name: String) =
        (if (signingProps.isEmpty) System.getenv(name) else signingProps.getProperty(name))?.takeIf { it.isNotBlank() }
    val storeFile = signingValue("TEXTIFY_STORE_FILE")
    if (storeFile != null) {
        signingConfigs {
            create("release") {
                this.storeFile = rootProject.file(storeFile)
                storePassword = checkNotNull(signingValue("TEXTIFY_STORE_PASSWORD")) { "TEXTIFY_STORE_PASSWORD missing" }
                keyAlias = checkNotNull(signingValue("TEXTIFY_KEY_ALIAS")) { "TEXTIFY_KEY_ALIAS missing" }
                keyPassword = checkNotNull(signingValue("TEXTIFY_KEY_PASSWORD")) { "TEXTIFY_KEY_PASSWORD missing" }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (storeFile != null) signingConfig = signingConfigs.getByName("release")
        }
        // Same key as release, so debug and release builds install over each other without uninstalling.
        debug {
            if (storeFile != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        viewBinding = true
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.firstOrNull { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
            output.versionCode.set(baseVersionCode * 10 + (abiVersionOffset[abi] ?: 0))
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")

    // On-device OCR. Every selected script's recognizer runs on the same screenshot in parallel and the
    // results are merged (OcrMerge.kt); the Chinese model also covers Latin/English.
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")

    // Traditional Chinese output (translation spec decision 7): OpenCC s2twp via the pure-Java opencc4j port.
    // 1.14.0 = Maven Central latest (2025-09-05); pulls heaven 0.13.0 + nlp-common 0.0.5 (~2.9 MB), jieba stays optional.
    implementation("com.github.houbb:opencc4j:1.14.0")

    // Translation routing (translation spec §2): bundled language identification (translation itself is the on-device LLM).
    // Google Maven latest, verified 2026-10-11.
    implementation("com.google.mlkit:language-id:17.0.6")

    // Hy-MT3-1.8B on-device LLM translation (GPU). Google Maven latest 0.20.1, verified 2026-12-04 (Hy-MT3 LiteRT card needs >= 0.20.0); needs Kotlin >= 2.3.
    // No R8 keep rules: release builds are not minified (LiteRT-LM issue #3739 needs them once minify is on).
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")

    // Hayai OCR re-read of Japanese bubbles (HayaiOcr.kt). Maven Central latest 1.31.0, verified 2026-10-19.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.31.0")

    testImplementation("junit:junit:4.13.2")
    // JVM unit tests run the real model on the desktop build (same ai.onnxruntime API, desktop natives).
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.31.0")
}

// The Android AAR has the same ai.onnxruntime classes but only Android natives: keep it off the unit-test classpaths.
configurations.configureEach {
    if (name.contains("UnitTest") && name.endsWith("Classpath")) {
        exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
    }
}
