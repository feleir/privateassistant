import java.io.File
import java.util.Base64
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

fun outside(name: String): String? =
    (findProperty(name) as String?)?.takeIf { it.isNotBlank() } ?: System.getenv(name)?.takeIf { it.isNotBlank() }

val commitCount: Int = outside("PA_VERSION_CODE")?.toInt() ?: runCatching {
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }.standardOutput.asText.get().trim().toInt()
}.getOrElse { 1 }

val releaseVersionName: String = outside("PA_VERSION_NAME")
    ?: System.getenv("GITHUB_REF_NAME")?.takeIf { System.getenv("GITHUB_REF_TYPE") == "tag" }?.removePrefix("v")
    ?: runCatching {
        providers.exec { commandLine("git", "describe", "--tags", "--exact-match", "--match", "v*"); isIgnoreExitValue = true }
            .standardOutput.asText.get().trim().removePrefix("v").takeIf { it.isNotEmpty() }
    }.getOrNull()
    ?: "0.1.$commitCount"

val releaseKeystore: File? = outside("PA_KEYSTORE_FILE")?.let { file(it) }
    ?: outside("PA_KEYSTORE_BASE64")?.let { encoded ->
        layout.buildDirectory.file("signing/release.keystore").get().asFile.apply {
            parentFile.mkdirs()
            writeBytes(Base64.getMimeDecoder().decode(encoded))
        }
    }
val releaseSigning: Boolean = releaseKeystore != null &&
    listOf("PA_KEYSTORE_PASSWORD", "PA_KEY_ALIAS", "PA_KEY_PASSWORD").all { outside(it) != null }

android {
    namespace = "dev.privateassistant.lights"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.privateassistant.lights"
        minSdk = 33
        targetSdk = 36
        versionCode = commitCount
        versionName = releaseVersionName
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
            isDebuggable = false
            signingConfig = signingConfigs.getByName(if (releaseSigning) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                it.maxHeapSize = "2g"
                it.dependsOn(":app:copyRobolectricRuntime")
                it.systemProperty("robolectric.offline", "true")
                it.systemProperty("robolectric.dependency.dir", rootProject.layout.projectDirectory.dir(".robolectric").asFile.path)
            }
        }
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/{AL2.0,LGPL2.1}",
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            "META-INF/DEPENDENCIES",
        )
        resources.merges += setOf("META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

abstract class LightsLicenceAssets : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val license: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val notice: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val casambiNotice: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val dir = File(outputDir.get().asFile, "licenses")
        dir.deleteRecursively()
        dir.mkdirs()
        license.get().asFile.copyTo(File(dir, "LICENSE"))
        notice.get().asFile.copyTo(File(dir, "NOTICE"))
        casambiNotice.get().asFile.copyTo(File(dir, "casambi-NOTICE"))
    }
}

// Bundle Apache-2.0 LICENSE, NOTICE and casambi/NOTICE into assets/licenses/ via AGP's generated-assets API (Apache-2.0 §4(d)).
val licenceAssets = tasks.register<LightsLicenceAssets>("licenceAssets") {
    license.set(rootProject.layout.projectDirectory.file("LICENSE"))
    notice.set(rootProject.layout.projectDirectory.file("NOTICE"))
    casambiNotice.set(rootProject.layout.projectDirectory.file("casambi/NOTICE"))
    outputDir.set(layout.buildDirectory.dir("generated/licenceAssets"))
}

// Compose UI tests use the debug-only test manifest; disable release unit tests as in :app.
androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enableUnitTest = false }
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(licenceAssets, LightsLicenceAssets::outputDir)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":casambi"))

    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
