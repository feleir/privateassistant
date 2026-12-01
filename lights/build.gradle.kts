import java.util.Base64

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

    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/licenceAssets"))
}

// Bundle Apache-2.0 LICENSE, NOTICE and casambi/NOTICE into assets/licenses/ for in-app viewing (Apache-2.0 §4(d)).
val licenceAssets by tasks.registering(Copy::class) {
    into(layout.buildDirectory.dir("generated/licenceAssets/licenses"))
    from(rootProject.file("LICENSE"))
    from(rootProject.file("NOTICE"))
    from(rootProject.file("casambi/NOTICE")) { rename { "casambi-NOTICE" } }
}

tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("Assets") || name.startsWith("generate") && name.endsWith("Assets")) {
        dependsOn(licenceAssets)
    }
}

// Compose UI tests use the debug-only test manifest; disable release unit tests as in :app.
androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enableUnitTest = false }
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
