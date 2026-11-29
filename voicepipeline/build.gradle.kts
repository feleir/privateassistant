// The voice loop's logic without Android or the speech library: listening sessions, the wake seed, barge-in, the cued
// and tapped takes, the microphone runner. The app runs it on the tablet; speechcheck runs it against the bundled models
// on a desktop; its own tests run here on any JVM, without Robolectric. The package stays dev.privateassistant.app.voice.pipeline,
// where it lived inside the app.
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

dependencies {
    implementation(project(":core"))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
}
