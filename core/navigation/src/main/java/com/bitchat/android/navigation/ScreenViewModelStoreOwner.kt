package com.bitchat.android.navigation

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import dagger.hilt.android.ActivityRetainedLifecycle
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/**
 * Holds the navigation entries' ViewModels. Retained like the back stack, so a configuration change
 * keeps them, and cleared with the retained lifecycle, when the person leaves the app.
 *
 * Confined to the main thread.
 */
@Stable
@ActivityRetainedScoped
class ScreenViewModelStoreOwner @Inject constructor(
    lifecycle: ActivityRetainedLifecycle,
) : ViewModelStoreOwner {

    override val viewModelStore = ViewModelStore()

    init {
        lifecycle.addOnClearedListener { viewModelStore.clear() }
    }
}
