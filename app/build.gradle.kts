import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.privateassistant.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.privateassistant.app"
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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
