plugins {
    id("bitchat.android.library")
}

android {
    namespace = "com.bitchat.android.core.mesh"
}

// The mesh itself: the engine every transport shares, Bluetooth, peers, routing and gossip sync.
dependencies {
    api(project(":core:domain"))
    api(project(":core:protocol"))
    api(project(":core:identity"))
    api(project(":core:conversations"))
    api(project(":core:voice"))
    api(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.bouncycastle.bcprov)
    implementation(libs.google.tink.android)
    implementation(libs.gson)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(testFixtures(project(":core:conversations")))
    testImplementation(libs.bundles.testing)
}
