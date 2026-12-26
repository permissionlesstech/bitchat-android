plugins {
    id("bitchat.android.library")
}

android {
    namespace = "com.bitchat.android.core.voice"
}

// Live voice, voice notes and the walkie-talkie: recording, playback and the rules they share.
dependencies {
    api(project(":core:domain"))
    implementation(project(":core:conversations"))
    api(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    constraints {
        // core-ktx alone brings an older lifecycle than the apps ship. Build and test with theirs.
        implementation("androidx.lifecycle:lifecycle-runtime:${libs.versions.lifecycle.runtime.get()}")
    }

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.bundles.testing)
}
