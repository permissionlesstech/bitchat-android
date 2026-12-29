plugins {
    id("bitchat.android.library")
    alias(libs.plugins.kotlin.parcelize)
}

android {
    namespace = "com.bitchat.android.core.mesh"

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }

    testFixtures {
        enable = true
    }
}

// Shared mesh protocol, Noise/crypto, identity, gossip sync, conversation storage, and voice
// stack used by both :app and :wear. Replaces wear's syncSharedAppSources copy task.
dependencies {
    api(project(":core:domain"))
    api(libs.kotlinx.coroutines.android)
    api(libs.javax.inject)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.bundles.cryptography)
    implementation(libs.gson)
    implementation(libs.androidx.security.crypto)

    testImplementation(libs.bundles.testing)
}
