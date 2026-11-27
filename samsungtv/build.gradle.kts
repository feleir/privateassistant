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

// Samsung Smart TV (Tizen) volume and mute: the remote-control WebSocket and UPnP RenderingControl (docs/TV.md).
// No HTTP or WebSocket library: both are small enough to speak over plain sockets, which also keeps Android's
// cleartext-HTTP policy (it applies to HttpURLConnection, not to sockets) out of a LAN-only protocol.
dependencies {
    api(libs.coroutines.core)
    implementation(libs.serialization.json)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
}
