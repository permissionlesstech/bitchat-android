plugins {
    id("bitchat.android.library")
}

android {
    namespace = "com.bitchat.android.core.mesh"
}

// The mesh itself: the engine every transport shares, Bluetooth, peers, routing and gossip sync.
dependencies {
    api(project(":core:voice"))
    api(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.process)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(testFixtures(project(":core:conversations")))
    testImplementation(libs.bundles.testing)
    testImplementation(libs.bouncycastle.bcprov)
}
