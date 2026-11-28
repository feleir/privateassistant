import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

/**
 * llama.cpp as a JNI library (src/main/cpp), CPU only, arm64-v8a, pinned to a release; and LlamaCppEngine on top.
 * See docs/MODEL-PLAN.md, "The llama.cpp engine".
 *
 * The native build needs the Android NDK below. It runs when that NDK is installed in the SDK (or with
 * -Pllamacpp.native=true, which lets AGP install it); otherwise the module builds without native code and the
 * engine can only load the official prebuilt libraries from a directory (tools/build-jni-prebuilt.sh), which is
 * how its tablet benchmark ran. -Pllamacpp.src=DIR builds from a local llama.cpp checkout at the same tag instead
 * of downloading the tarball.
 */
val ndkPinned = "29.0.14206865" // what llama.cpp's own Android release build of v1.1.0 uses (unchanged since b12756)
val sdkDir: String? = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: rootProject.file("local.properties")
    .takeIf { it.isFile }?.let { f -> Properties().apply { f.inputStream().use { load(it) } }.getProperty("sdk.dir") }
val nativeBuild: Boolean = (findProperty("llamacpp.native") as String?)?.toBoolean()
    ?: (sdkDir != null && File(sdkDir, "ndk/$ndkPinned").isDirectory)
if (!nativeBuild) logger.info("llamacpp: NDK $ndkPinned not installed; building without libpa_llama.so")

android {
    namespace = "dev.privateassistant.llamacpp"
    compileSdk = 36

    defaultConfig {
        minSdk = 33
        ndk { abiFilters += listOf("arm64-v8a") }
        if (nativeBuild) {
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static")
                    (findProperty("llamacpp.src") as String?)?.let { arguments += "-DLLAMA_CPP_SRC=$it" }
                    cFlags += listOf("-O3")
                    cppFlags += listOf("-O3")
                }
            }
        }
    }
    if (nativeBuild) {
        ndkVersion = ndkPinned
        externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    }
    buildTypes {
        // The native library is built optimised in both; debug only keeps symbols for stack traces.
        debug { isJniDebuggable = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(project(":assistant"))
    implementation(libs.coroutines.core)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
}
