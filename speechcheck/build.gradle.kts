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
    // The app's listening logic is plain Kotlin kept in one folder, so it is compiled here as well
    // and checked against the real models rather than a copy of it.
    sourceSets.getByName("test").kotlin.srcDir(rootProject.file("app/src/main/kotlin/dev/privateassistant/app/voice/pipeline"))
}

dependencies {
    testImplementation(project(":core"))
    testImplementation(project(":assistant"))
    testImplementation(libs.sherpa.onnx.jvm)
    testRuntimeOnly(libs.sherpa.onnx.linux.x64)
    testImplementation(libs.serialization.json)
    testImplementation(libs.kotlin.test)
}

tasks.test {
    // The models are the ones packaged into the APK.
    dependsOn(":app:fetchSpeechModels")
    systemProperty("speech.models", rootProject.layout.projectDirectory.dir("app/build/speechModels/models").asFile.path)
    systemProperty("nlu.model", rootProject.layout.projectDirectory.dir("nlu/assets/nlu").asFile.path)
    // Desktop natives are published for Linux x64 only; elsewhere the check is skipped rather than failed.
    onlyIf { System.getProperty("os.name").lowercase().contains("linux") && System.getProperty("os.arch") in setOf("amd64", "x86_64") }
    maxHeapSize = "2g"
}
