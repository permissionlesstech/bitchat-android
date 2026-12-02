package com.bitchat.android.identity.scope

/**
 * What an identity built after the first needs before anything uses it: restoring its stored state
 * and starting its background work, on the main thread. Only `:app` binds one; `:wear` binds none.
 *
 * The app never calls it: a process has one identity, which gets the same two halves from
 * `Application.onCreate`, and a panic ends the process. A device test calls it when it stands in
 * for the launch after a panic.
 */
fun interface IdentityStartup {
    fun onIdentityStarted()
}
