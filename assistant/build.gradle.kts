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
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)
    api(project(":core"))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
}

// Prints the rule-based path's results on a sample home. The language model is measured on the tablet.
tasks.register<JavaExec>("eval") {
    group = "verification"
    description = "Runs the assistant evaluation against a sample home (rules only)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("dev.privateassistant.assistant.eval.SampleHome")
}
