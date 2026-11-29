// Runs the speech models that ship in the app through the desktop build of the same speech library:
// the bundled voice says a sentence, and the bundled wake-word, voice-detection and recognition models
// have to hear it. This is the only automated check that the model files and settings work together.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// The speech library publishes desktop natives for these hosts; elsewhere the check is skipped rather than failed.
val host = System.getProperty("os.name").lowercase() to System.getProperty("os.arch")
val natives = when {
    host.first.contains("linux") && host.second in setOf("amd64", "x86_64") -> libs.sherpa.onnx.linux.x64
    host.first.contains("mac") && host.second == "aarch64" -> libs.sherpa.onnx.osx.aarch64
    else -> null
}

dependencies {
    testImplementation(project(":core"))
    testImplementation(project(":assistant"))
    // The app's listening logic (the voicepipeline module), checked against the real models rather than a copy of it.
    testImplementation(project(":voicepipeline"))
    testImplementation(libs.sherpa.onnx.jvm)
    if (natives != null) testRuntimeOnly(natives)
    testImplementation(libs.serialization.json)
    testImplementation(libs.kotlin.test)
}

tasks.test {
    // The models are the ones packaged into the APK.
    dependsOn(":app:fetchSpeechModels")
    systemProperty("speech.models", rootProject.layout.projectDirectory.dir("app/build/speechModels/models").asFile.path)
    systemProperty("nlu.model", rootProject.extra["defaultNluModel"] as String)
    onlyIf { natives != null }
    maxHeapSize = "2g"
    // Show which phrase or case missed in the build log, not only the line number.
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
