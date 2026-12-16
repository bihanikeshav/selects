plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "app.selects.mobile"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.selects.mobile"
        minSdk = 28
        targetSdk = 36
        versionCode = 35
        versionName = "0.3.29"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4) }
    }
    buildTypes {
        // What runs on the phone day to day: optimised by R8 and AOT-compiled from the bundled
        // Compose profiles. Signed with the debug key so it installs over a debug build and keeps data.
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
            // -Pphones: what people download leaves out the parts only emulators need.
            if (providers.gradleProperty("phones").isPresent) ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }
    // Media3 marks its whole editing API "unstable", meaning it can change between versions. The
    // version is pinned below, so using it is a choice made once, not per call.
    lint { disable += "UnsafeOptInUsageError" }
    // Qualcomm's NPU libraries must exist as files on disk for the DSP to load them.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // Qualcomm's drivers for its graphics chip and its older DSP: the app only uses the AI chip (HTP).
            excludes += listOf("**/libQnnGpu.so", "**/libQnnDsp*.so")
            // What people download leaves out the AI chip's own files, two thirds of the app: a
            // phone with a Snapdragon fetches the ones for its chip (ml/ChipFiles.kt).
            if (providers.gradleProperty("phones").isPresent) excludes += listOf("**/libQnnHtpPrepare.so", "**/libQnnHtpV*.so")
        }
    }
}
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.material3:material3")
    // Icons: Material Symbols Rounded (Icons.Rounded.*) from the extended set, one family app-wide.
    implementation("androidx.compose.material:material-icons-extended")
    // Glass (background blur) for the floating chrome. 1.7.1 is the newest stable built against this
    // app's Compose 1.9 / Kotlin 2.2.21; 1.7.2+ and 2.x force Compose 1.10-1.12 and a newer Kotlin.
    implementation("dev.chrisbanes.haze:haze:1.7.1")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    // Photos saved smaller, as HEIC.
    implementation("androidx.heifwriter:heifwriter:1.1.0")
    // Videos: hardware re-encode to 720p and trims (Transformer), and playing a clip.
    implementation("androidx.media3:media3-transformer:1.8.0")
    implementation("androidx.media3:media3-effect:1.8.0")
    implementation("androidx.media3:media3-common:1.8.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    // Reading text in screenshots, tickets and documents, on the phone (bundled model, no download).
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Installs the libraries' baseline profiles so Compose is compiled ahead of time.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core:1.7.0")
    // Screenshot tests: real Compose screens rendered on the JVM (Robolectric native graphics).
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // On-device ML. ONNX Runtime (with Qualcomm's NPU provider) runs Qualcomm's quantized ONNX
    // models; LiteRT with Qualcomm's delegate runs AI-Hub-compiled .tflite models. Both share
    // Qualcomm's runtime libraries; other phones fall back to the CPU (or GPU for LiteRT).
    implementation("com.microsoft.onnxruntime:onnxruntime-android-qnn:1.29.0")
    implementation("com.google.ai.edge.litert:litert:1.4.1")
    implementation("com.google.ai.edge.litert:litert-gpu:1.4.1")
    implementation("com.qualcomm.qti:qnn-litert-delegate:2.51.0")
    implementation("com.qualcomm.qti:qnn-runtime:2.51.0")
    // On-device benchmarks (EmbeddingBenchmark, LiteRtBenchmark).
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
}
