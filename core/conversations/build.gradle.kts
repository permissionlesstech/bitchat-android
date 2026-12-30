plugins {
    id("bitchat.android.library")
}

android {
    namespace = "com.bitchat.android.core.conversations"

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }

    testFixtures {
        enable = true
    }
}

// What was said and by whom: message state, its encrypted store, favorites, received files, and the spam filter.
dependencies {
    api(project(":core:domain"))
    api(project(":core:protocol"))
    api(project(":core:identity"))
    implementation(libs.androidx.core.ktx)
    constraints {
        implementation("androidx.lifecycle:lifecycle-runtime:${libs.versions.lifecycle.runtime.get()}")
    }
    api(libs.kotlinx.coroutines.android)
    implementation(libs.gson)

    testImplementation(testFixtures(project(":core:domain")))
    testImplementation(libs.bundles.testing)
}
