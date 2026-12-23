plugins {
    id("bitchat.android.library")
}

android {
    namespace = "com.bitchat.android.core.tor"
}

// Arti (Tor in Rust), its JNI bridge, OkHttpProvider, and PublicInternet SSRF guards.
// Leaf module: zero project dependencies. Native libarti_android.so files under src/main/jniLibs
// are verified by tools/arti-build/SHA256SUMS.
dependencies {
    api(libs.okhttp)
    api(libs.kotlinx.coroutines.android)
    api(libs.javax.inject)

    testImplementation(libs.bundles.testing)
}
