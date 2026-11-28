plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// The default language pack's command model, nlu/assets/<nlu> with <nlu> from lang/en/pack.properties (docs/I18N-PLAN.md,
// phase 0.7): what the JVM tests and the evaluation load, the same files the app reads from its assets.
val defaultNluModel: String by extra(
    java.util.Properties().apply { file("core/src/main/resources/lang/en/pack.properties").reader(Charsets.UTF_8).use { load(it) } }
        .getProperty("nlu").let { file("nlu/assets/$it").path },
)
