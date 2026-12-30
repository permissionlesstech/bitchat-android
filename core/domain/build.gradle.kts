plugins {
    id("bitchat.android.library")
    alias(libs.plugins.kotlin.parcelize)
}

android {
    namespace = "com.bitchat.android.core.domain"

    // Plain-JVM stand-ins for android.util.Log and Base64, for the unit tests of every module.
    testFixtures {
        enable = true
    }
}

dependencies {
    implementation(libs.gson)

    testImplementation(libs.bundles.testing)
}
