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
    implementation(project(":nlu"))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
}

// The default pack's command model (nlu/assets/nlu/en; the root build reads the folder from lang/en/pack.properties).
val nluModel = rootProject.extra["defaultNluModel"] as String

tasks.test {
    systemProperty("nlu.model", nluModel)
    // The tests load the shipped command model from there: a retrained model must run them again, not reuse results.
    inputs.dir(nluModel).withPropertyName("nluModel").withPathSensitivity(PathSensitivity.RELATIVE)
}

// Scores the command model on a sample home: eval/templates.json and the hand-written sets in nlu/data.
// The language model is measured on the tablet.
tasks.register<JavaExec>("eval") {
    group = "verification"
    description = "Runs the assistant evaluation against a sample home (command model only)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("dev.privateassistant.assistant.eval.EvalMain")
    // -Pnlu=/path/dir scores other weights, as for evalBlind.
    systemProperty("nlu.model", project.findProperty("nlu") as String? ?: nluModel)
    args(
        "--cases", "builtin", "--cases", rootProject.file("nlu/data/handwritten-test.json").path,
        "--cases", rootProject.file("nlu/data/ask-nothing-test.json").path,
    )
    if (project.hasProperty("failures")) args("--failures")
}

// The same on another set and home: ./gradlew :assistant:evalBlind -Pcases=/path/cases.json -Phome=/path/home.json
// -Pnlu=/path/dir scores other weights (model.bin, intents.json, vocab.txt), e.g. an earlier version from git.
tasks.register<JavaExec>("evalBlind") {
    group = "verification"
    description = "Runs the command-model evaluation on a given case file and home file."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("dev.privateassistant.assistant.eval.EvalMain")
    systemProperty("nlu.model", project.findProperty("nlu") as String? ?: nluModel)
    doFirst {
        val cases = project.findProperty("cases") as String? ?: throw GradleException("pass -Pcases=<cases.json>")
        val home = project.findProperty("home") as String? ?: throw GradleException("pass -Phome=<home.json>")
        args("--cases", cases, "--home", home)
        if (project.hasProperty("failures")) args("--failures")
    }
}
