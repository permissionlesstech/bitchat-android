plugins {
    id("bitchat.android.library")
    alias(libs.plugins.kotlin.parcelize)
}

android {
    namespace = "com.bitchat.android.core.protocol"
}

// The wire format both apps speak: packets, their payloads, and the filters used to compare histories.
dependencies {
    implementation(project(":core:domain"))

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.bundles.testing)
}
