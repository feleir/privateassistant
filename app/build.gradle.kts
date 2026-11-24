import java.net.URI
import java.util.Base64

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * Release identity, all supplied from outside the repository. Each value is read from a Gradle property
 * (-P or ~/.gradle/gradle.properties) or else an environment variable of the same name. See docs/RELEASING.md.
 */
fun outside(name: String): String? = (findProperty(name) as String?)?.takeIf { it.isNotBlank() } ?: System.getenv(name)?.takeIf { it.isNotBlank() }

/** Number of commits up to HEAD; every build of a later commit gets a higher versionCode. CI must clone with full history. */
val commitCount: Int = outside("PA_VERSION_CODE")?.toInt() ?: runCatching {
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }.standardOutput.asText.get().trim().toInt()
}.getOrElse {
    logger.warn("w: Could not count git commits; versionCode falls back to 1. Set PA_VERSION_CODE to override.")
    1
}

/** "1.2.3" when building the tag v1.2.3, otherwise "0.1.<commit count>". */
val releaseVersionName: String = outside("PA_VERSION_NAME")
    ?: System.getenv("GITHUB_REF_NAME")?.takeIf { System.getenv("GITHUB_REF_TYPE") == "tag" }?.removePrefix("v")
    ?: runCatching {
        providers.exec { commandLine("git", "describe", "--tags", "--exact-match", "--match", "v*"); isIgnoreExitValue = true }
            .standardOutput.asText.get().trim().removePrefix("v").takeIf { it.isNotEmpty() }
    }.getOrNull()
    ?: "0.1.$commitCount"

/** The release key file: PA_KEYSTORE_FILE as is, or PA_KEYSTORE_BASE64 decoded into the build directory (never into the source tree). */
val releaseKeystore: File? = outside("PA_KEYSTORE_FILE")?.let { file(it) }
    ?: outside("PA_KEYSTORE_BASE64")?.let { encoded ->
        layout.buildDirectory.file("signing/release.keystore").get().asFile.apply {
            parentFile.mkdirs()
            writeBytes(Base64.getMimeDecoder().decode(encoded))
        }
    }
val releaseSigning: Boolean = releaseKeystore != null && listOf("PA_KEYSTORE_PASSWORD", "PA_KEY_ALIAS", "PA_KEY_PASSWORD").all { outside(it) != null }
if (!releaseSigning && gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }) {
    logger.warn(
        "w: No release key supplied (PA_KEYSTORE_FILE or PA_KEYSTORE_BASE64, PA_KEYSTORE_PASSWORD, PA_KEY_ALIAS, PA_KEY_PASSWORD). " +
            "The release APK is signed with the DEBUG key: fine for testing, but it cannot later be updated by a properly signed build without uninstalling.",
    )
}

android {
    namespace = "dev.privateassistant.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.privateassistant.app"
        minSdk = 33
        targetSdk = 36
        versionCode = commitCount
        versionName = releaseVersionName
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        if (releaseSigning) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = outside("PA_KEYSTORE_PASSWORD")
                keyAlias = outside("PA_KEY_ALIAS")
                keyPassword = outside("PA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Not debuggable: nobody with a USB cable can read the light and TV keys out of the app's storage.
            isDebuggable = false
            signingConfig = signingConfigs.getByName(if (releaseSigning) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    // Model files do not compress; storing them as-is keeps builds and first launch fast.
    androidResources { noCompress += listOf("onnx") }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Screenshot tests write PNGs of the real Compose UI into docs/ux/current.
                it.systemProperty("roborazzi.test.record", "true")
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                it.maxHeapSize = "3g"
                // Robolectric's own downloader is unreliable behind proxies; Gradle fetches its Android runtime instead.
                it.dependsOn("copyRobolectricRuntime")
                it.systemProperty("robolectric.offline", "true")
                it.systemProperty("robolectric.dependency.dir", rootProject.layout.projectDirectory.dir(".robolectric").asFile.path)
            }
        }
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        jniLibs.useLegacyPackaging = false
    }
}

// Screenshot tests need the debug-only test activity; running them for release too only fails and overwrites the images.
androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enableUnitTest = false }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

/**
 * Downloads the speech models once per build machine and unpacks only the files the app loads.
 * They are packaged into the APK so voice works straight after install, with no download on the tablet.
 * The 2.6 GB language model is deliberately not included.
 */
abstract class FetchSpeechModels : DefaultTask() {
    @get:Input abstract val baseUrl: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:javax.inject.Inject abstract val fs: FileSystemOperations
    @get:javax.inject.Inject abstract val archives: ArchiveOperations

    private fun download(path: String): File {
        val target = File(temporaryDir, path.substringAfterLast('/'))
        if (!target.exists()) {
            val part = File(temporaryDir, target.name + ".part")
            var last: Exception? = null
            repeat(4) { attempt ->
                try {
                    URI("${baseUrl.get()}/$path").toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
                    part.renameTo(target)
                    return target
                } catch (e: Exception) {
                    last = e
                    Thread.sleep(5000L * (attempt + 1))
                }
            }
            throw GradleException("Could not download $path", last)
        }
        return target
    }

    @TaskAction
    fun fetch() {
        val models = outputDir.get().dir("models").asFile
        fs.delete { delete(models) }
        models.mkdirs()
        fun unpack(path: String, vararg keep: String) {
            val archive = download(path)
            fs.copy {
                from(archives.tarTree(archives.bzip2(archive)))
                include(*keep)
                into(models)
            }
        }
        // Wake phrase: only the full-precision files the app loads, plus the vocabulary used to split a typed phrase.
        unpack(
            "kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2",
            "*/encoder-epoch-12-avg-2-chunk-16-left-64.onnx", "*/decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            "*/joiner-epoch-12-avg-2-chunk-16-left-64.onnx", "*/tokens.txt", "*/bpe.model",
        )
        unpack("asr-models/sherpa-onnx-moonshine-tiny-en-int8.tar.bz2", "*/preprocess.onnx", "*/encode.int8.onnx", "*/uncached_decode.int8.onnx", "*/cached_decode.int8.onnx", "*/tokens.txt")
        unpack("tts-models/vits-piper-en_US-lessac-medium.tar.bz2", "*/*.onnx", "*/tokens.txt", "*/espeak-ng-data/**")
        download("asr-models/silero_vad.onnx").copyTo(File(models, "silero_vad.onnx"), overwrite = true)
    }
}

val fetchSpeechModels = tasks.register<FetchSpeechModels>("fetchSpeechModels") {
    baseUrl.set("https://github.com/k2-fsa/sherpa-onnx/releases/download")
    outputDir.set(layout.buildDirectory.dir("speechModels"))
}

androidComponents {
    onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(fetchSpeechModels, FetchSpeechModels::outputDir) }
}

val robolectricRuntime: Configuration by configurations.creating { isTransitive = false }

// Kept outside build/ so `clean` does not throw away a 200 MB download.
val robolectricDir = rootProject.layout.projectDirectory.dir(".robolectric")

tasks.register<Copy>("copyRobolectricRuntime") {
    onlyIf { robolectricDir.asFile.listFiles { f -> f.name.endsWith(".jar") }.isNullOrEmpty() }
    from(robolectricRuntime)
    into(robolectricDir)
}

dependencies {
    // Must match the Android version in ScreenshotTest's @Config(sdk = …).
    robolectricRuntime("org.robolectric:android-all-instrumented:15-robolectric-13954326-i7")

    implementation(project(":core"))
    implementation(project(":assistant"))
    implementation(project(":casambi"))
    implementation(project(":androidtv"))

    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.service)

    implementation(libs.litertlm)
    implementation(libs.sherpa.onnx)
    implementation(libs.commons.compress)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
