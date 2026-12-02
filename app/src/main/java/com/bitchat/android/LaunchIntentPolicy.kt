package com.bitchat.android

/**
 * Whether the intent an Activity is created with has already been acted on, so opening the chat
 * or the verification it names must not happen (again).
 *
 * An intent is acted on once, when it arrives. The system hands the same intent back whenever it
 * creates the Activity again, and then it is no longer an arrival:
 * - with saved state, the earlier Activity said whether it had handled it ([savedHandled]);
 * - with saved state that is being discarded because a panic ended the identity it was saved
 *   under ([savedScreensStale]), the intent is as old as that state. It may name a conversation
 *   of the ended identity, so it is never acted on;
 * - relaunched from Recents with no saved state ([launchedFromHistory]), it is the intent a
 *   finished Activity was started with.
 *
 * Only an Activity created with no saved state and not from Recents has an intent that just
 * arrived: a notification tap, a link, the launcher. That holds after a panic too: the mark that
 * discards saved state stays until the next Activity is created, and that one may be a tap on
 * a notification of the new identity.
 */
internal fun launchIntentAlreadyHandled(
    hasSavedState: Boolean,
    savedScreensStale: Boolean,
    savedHandled: Boolean,
    launchedFromHistory: Boolean,
): Boolean = when {
    hasSavedState && savedScreensStale -> true
    hasSavedState -> savedHandled
    else -> launchedFromHistory
}
