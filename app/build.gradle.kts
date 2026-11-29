import java.net.URI
import java.security.MessageDigest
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
        // On-device measurements (app/src/androidTest, docs/MODEL-PLAN.md). Run with am instrument, never
        // connectedAndroidTest, which uninstalls the app and its data afterwards.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    androidResources { noCompress += listOf("onnx", "bin") }

    // The command models (docs/NLU.md): model.bin, vocab.txt and intents.json under assets/nlu/<pack>, one folder per
    // language pack (its `nlu` key in lang/<tag>/pack.properties: nlu/en for English).
    sourceSets.getByName("main").assets.srcDir(rootProject.file("nlu/assets"))

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Screenshot tests write PNGs of the real Compose UI into app/build/screenshots (untracked; a few are copied to docs/media/screenshots by scripts/update-screenshots.sh).
                it.systemProperty("roborazzi.test.record", "true")
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                it.maxHeapSize = "3g"
                // Robolectric's own downloader is unreliable behind proxies; Gradle fetches its Android runtime instead.
                it.dependsOn("copyRobolectricRuntime")
                it.systemProperty("robolectric.offline", "true")
                it.systemProperty("robolectric.dependency.dir", rootProject.layout.projectDirectory.dir(".robolectric").asFile.path)
                // The demo video's frames (DemoVideoFrames, scripts/demo-video.sh): rendered only when a folder is given.
                (project.findProperty("demoVideoFrames") as String?)?.let { dir -> it.systemProperty("demoVideo.frames", dir) }
            }
        }
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES")
        // The jars' licences and Apache NOTICE files are kept (Apache-2.0 §4(d), MIT): files of the same name from
        // several jars are joined into one rather than dropped (docs/LICENSING.md, checklist item 2).
        resources.merges += setOf("META-INF/LICENSE*", "META-INF/NOTICE*")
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
 *
 * Every file is checked against the SHA-256 pinned below (the same values as ModelCatalog in the app),
 * so a replaced release asset cannot slip into the APK.
 */
abstract class FetchSpeechModels : DefaultTask() {
    @get:Input abstract val baseUrl: Property<String>
    @get:Input abstract val sha256: MapProperty<String, String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:javax.inject.Inject abstract val fs: FileSystemOperations
    @get:javax.inject.Inject abstract val archives: ArchiveOperations

    private fun hashOf(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun download(path: String): File {
        val expected = sha256.get()[path] ?: throw GradleException("No pinned SHA-256 for $path")
        val target = File(temporaryDir, path.substringAfterLast('/'))
        // A cached copy from an earlier build is used only if it still matches.
        if (target.exists() && hashOf(target) == expected) return target
        target.delete()
        val part = File(temporaryDir, target.name + ".part")
        var last: Exception? = null
        repeat(4) { attempt ->
            try {
                URI("${baseUrl.get()}/$path").toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
                val actual = hashOf(part)
                if (actual != expected) {
                    part.delete()
                    throw GradleException("$path has SHA-256 $actual, expected $expected")
                }
                if (!part.renameTo(target)) throw GradleException("Could not move $path into place")
                return target
            } catch (e: Exception) {
                last = e
                Thread.sleep(5000L * (attempt + 1))
            }
        }
        throw GradleException("Could not download $path", last)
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
        // Wake phrase: only the full-precision files the app loads, plus the vocabulary used to split a typed phrase,
        // and the README that states the model's licence (Apache-2.0) and its training data (GigaSpeech).
        unpack(
            "kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2",
            "*/encoder-epoch-12-avg-2-chunk-16-left-64.onnx", "*/decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            "*/joiner-epoch-12-avg-2-chunk-16-left-64.onnx", "*/tokens.txt", "*/bpe.model", "*/README.md",
        )
        // Moonshine's MIT licence and README travel with it (the MIT notice must be in every copy).
        unpack(
            "asr-models/sherpa-onnx-moonshine-tiny-en-int8.tar.bz2",
            "*/preprocess.onnx", "*/encode.int8.onnx", "*/uncached_decode.int8.onnx", "*/cached_decode.int8.onnx", "*/tokens.txt",
            "*/LICENSE", "*/README.md",
        )
        // The answering voice: Cori, public domain (docs/SPEECH.md, "Voice licences"), with its model card.
        unpack("tts-models/vits-piper-en_GB-cori-medium.tar.bz2", "*/*.onnx", "*/tokens.txt", "*/espeak-ng-data/**", "*/MODEL_CARD")
        download("asr-models/silero_vad.onnx").copyTo(File(models, "silero_vad.onnx"), overwrite = true)
    }
}

val fetchSpeechModels = tasks.register<FetchSpeechModels>("fetchSpeechModels") {
    baseUrl.set("https://github.com/k2-fsa/sherpa-onnx/releases/download")
    sha256.set(
        mapOf(
            "kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2" to "f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a",
            "asr-models/sherpa-onnx-moonshine-tiny-en-int8.tar.bz2" to "d5fe6ec4334fef36255b2a4010412cad4c007e33103fec62fb5d17cad88086f2",
            "tts-models/vits-piper-en_GB-cori-medium.tar.bz2" to "49c9a5361bbdd95d7ca9687c4de11e5908481f65e7c7c368960df79949fdac2b",
            "asr-models/silero_vad.onnx" to "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
        ),
    )
    outputDir.set(layout.buildDirectory.dir("speechModels"))
}

/**
 * The texts the app's "Open-source licences" page shows (ui/Licences.kt), as `assets/licenses/`: the repository's
 * NOTICE and THIRD_PARTY_NOTICES.md, the licence texts in LICENSES/ (not the Gemma terms: no Gemma model is in the
 * APK), ONNX Runtime's licence and notices (app/licenses/onnxruntime/, as sherpa-onnx's AAR carries none), and
 * LiteRT-LM's LICENSE and THIRD_PARTY_NOTICE.txt, taken unchanged from its AAR. The names are the ones
 * `LicenceDoc` lists; a missing file fails the build.
 */
abstract class LicenceAssets : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val licenceTexts: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val notice: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val thirdPartyNotices: RegularFileProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val onnxRuntime: DirectoryProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val liteRtLmAar: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:javax.inject.Inject abstract val fs: FileSystemOperations
    @get:javax.inject.Inject abstract val archives: ArchiveOperations

    @TaskAction
    fun generate() {
        val dir = outputDir.get().dir("licenses").asFile
        fs.delete { delete(outputDir) }
        dir.mkdirs()
        fs.copy { from(licenceTexts); into(dir) }
        notice.get().asFile.copyTo(File(dir, "NOTICE.txt"))
        thirdPartyNotices.get().asFile.copyTo(File(dir, "THIRD_PARTY_NOTICES.txt"))
        fs.copy {
            from(onnxRuntime)
            include("LICENSE.txt", "ThirdPartyNotices.txt")
            rename { "onnxruntime-$it" }
            into(dir)
        }
        val aar = liteRtLmAar.singleFile
        fs.copy {
            from(archives.zipTree(aar))
            include("LICENSE", "THIRD_PARTY_NOTICE.txt")
            rename { if (it == "LICENSE") "LiteRT-LM-LICENSE.txt" else "LiteRT-LM-$it" }
            into(dir)
        }
        for (name in listOf("LiteRT-LM-THIRD_PARTY_NOTICE.txt", "LiteRT-LM-LICENSE.txt", "onnxruntime-ThirdPartyNotices.txt", "GPL-3.0-or-later.txt")) {
            if (!File(dir, name).isFile) throw GradleException("Licence asset $name is missing (from ${aar.name} or the repository)")
        }
    }
}

/** LiteRT-LM's AAR itself, only to read its notice files. */
val liteRtLmAar: Configuration by configurations.creating { isTransitive = false }

val licenceAssets = tasks.register<LicenceAssets>("licenceAssets") {
    licenceTexts.from(rootProject.fileTree("LICENSES") { include("*.txt"); exclude("LicenseRef-*") })
    notice.set(rootProject.layout.projectDirectory.file("NOTICE"))
    thirdPartyNotices.set(rootProject.layout.projectDirectory.file("THIRD_PARTY_NOTICES.md"))
    onnxRuntime.set(layout.projectDirectory.dir("licenses/onnxruntime"))
    liteRtLmAar.from(configurations.named("liteRtLmAar"))
    outputDir.set(layout.buildDirectory.dir("licenceAssets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(fetchSpeechModels, FetchSpeechModels::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(licenceAssets, LicenceAssets::outputDir)
    }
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
    implementation(project(":samsungtv"))
    implementation(project(":llamacpp"))
    implementation(project(":voicepipeline"))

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
    liteRtLmAar(libs.litertlm)
    implementation(libs.sherpa.onnx)
    implementation(libs.commons.compress)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.junit)
}
