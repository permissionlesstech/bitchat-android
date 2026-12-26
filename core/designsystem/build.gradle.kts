plugins {
    id("bitchat.android.library.compose")
}

android {
    namespace = "com.bitchat.android.core.designsystem"
}

// Shared palette, identity-based peer colors, motion helpers, and bundled Geist Mono fonts used by
// both :app (Material 3) and :wear (Wear Compose Material 3). Deliberately free of Material3.
dependencies {
    api(project(":core:domain"))
    api(libs.androidx.compose.ui)
    // Part of the motion helpers' own signatures.
    api(libs.androidx.compose.animation)

    testImplementation(libs.junit)
}
