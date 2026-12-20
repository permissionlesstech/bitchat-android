plugins {
    id("bitchat.android.library")
    id("bitchat.android.hilt")
}

android {
    namespace = "com.bitchat.android.core.nostr"

    defaultConfig {
        // Keep rules for this module's Gson-parsed classes, handed to whichever app minifies it.
        consumerProguardFiles("consumer-rules.pro")
    }
}

// Nostr relays, gift-wrapped private messages, geohash channels and location. It knows nothing
// of the chat screens: private messages land in a PrivateMessageInbox the chat session
// implements, and HTTP clients come from a NostrHttpClients the app binds, so relay traffic
// follows the app's Tor policy.
dependencies {
    api(project(":core:mesh"))
    // NostrHttpClients hands out OkHttp clients.
    api(libs.okhttp)
    implementation(libs.androidx.core.ktx)
    implementation(libs.bundles.cryptography)
    implementation(libs.gson)
    implementation(libs.gms.location)

    testImplementation(testFixtures(project(":core:mesh")))
    testImplementation(libs.bundles.testing)
}
