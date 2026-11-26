plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(libs.coroutines.core)
    implementation(libs.serialization.json)
    implementation(libs.bouncycastle.pkix)
    // Only for the read-only playback link (playback/TvShell.kt); control stays on the remote protocol.
    implementation(libs.dadb)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
}
