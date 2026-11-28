// Command understanding: a small BERT encoder for intents and slots, in plain Kotlin so it runs
// unchanged on the JVM (tests, evaluation) and on Android. The training code lives in train/.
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
    implementation(libs.serialization.json)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.serialization.json)
}

tasks.test {
    // The shipped model files, read from where the app packages them: the default pack's folder, nlu/assets/nlu/en
    // (the root build reads it from lang/en/pack.properties).
    systemProperty("nlu.model", rootProject.extra["defaultNluModel"] as String)
}
