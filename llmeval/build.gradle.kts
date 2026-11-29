// Measures the on-device language model on this computer: the same LiteRT-LM library (its desktop
// build), tools and limits as the app, over the assistant's evaluation cases. The command model is
// skipped unless --rules on. FunctionGemma with the app's own prompt (the short format):
//
//   ./gradlew :llmeval:run --args="--model /path/to/command.litertlm --format short --out build/reports/fg"
//
// See docs/LLM-EVAL.md.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":assistant"))
    implementation(libs.litertlm.jvm)
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
}

application {
    mainClass.set("dev.privateassistant.llmeval.MainKt")
    applicationDefaultJvmArgs = listOf("-Xmx2g")
}

tasks.named<JavaExec>("run") {
    // Relative --out paths land in this module's folder, not wherever Gradle was started.
    workingDir = projectDir
}

tasks.test {
    // A test reads the app's engine source to keep the two engines' settings in step.
    systemProperty("app.engine.source", rootProject.file("app/src/main/kotlin/dev/privateassistant/app/llm/LiteRtLlmEngine.kt").path)
    // A real model enables the end-to-end smoke test: -Pllmeval.model=/path/model.litertlm
    (findProperty("llmeval.model") as String?)?.let { systemProperty("llmeval.model", it) }
    // And the bridge engine's: -Pllmeval.gguf=/path/model.gguf -Pllmeval.llamaServer=/path/llama-server
    (findProperty("llmeval.gguf") as String?)?.let { systemProperty("llmeval.gguf", it) }
    (findProperty("llmeval.llamaServer") as String?)?.let { systemProperty("llmeval.llamaServer", it) }
    maxHeapSize = "2g"
}
