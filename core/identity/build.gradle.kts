plugins {
    id("bitchat.android.library")
}

android {
    namespace = "com.bitchat.android.core.identity"
}

// Who we and others are: keys, Noise sessions, favorites, and the panic wipe of all of it.
dependencies {
    api(project(":core:protocol"))
    implementation(project(":core:domain"))
    implementation(libs.androidx.core.ktx)
    constraints {
        // core-ktx alone brings an older lifecycle than the apps ship. Build and test with theirs.
        implementation("androidx.lifecycle:lifecycle-runtime:${libs.versions.lifecycle.runtime.get()}")
    }
    implementation(libs.bundles.cryptography)
    implementation(libs.gson)
    implementation(libs.androidx.security.crypto)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.bundles.testing)
}
