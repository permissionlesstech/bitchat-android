package com.bitchat.android.ui.placefeed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Upper bound on the pull indicator; the manager's own EOSE fallback normally ends it first. */
private const val PULL_REFRESH_TIMEOUT_MS = 12_000L

/** Shortest time the pull indicator stays up, so an instant answer does not flicker. */
private const val PULL_REFRESH_MIN_SHOWN_MS = 500L

/**
 * Pull-to-refresh: ends when the re-requested backlog completes (EOSE, the manager's bounded
 * fallback, or an immediate no-relay result), never later than [PULL_REFRESH_TIMEOUT_MS].
 */
@Stable
internal class PlaceFeedPullRefresh(
    private val scope: CoroutineScope,
    private val manager: PlaceFeedManager
) {
    var refreshing by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun start() {
        if (refreshing) return
        refreshing = true
        job = scope.launch {
            try {
                coroutineScope {
                    // Keep the indicator up long enough to read as an answer to the pull.
                    val minimumShown = launch { delay(PULL_REFRESH_MIN_SHOWN_MS) }
                    manager.refresh(preserveTimeline = true)
                    withTimeoutOrNull(PULL_REFRESH_TIMEOUT_MS) {
                        combine(manager.initialLoadComplete, manager.target) { loaded, current ->
                            loaded || current == null
                        }.first { it }
                    }
                    minimumShown.join()
                }
            } finally {
                refreshing = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }
}

@Composable
internal fun rememberPlaceFeedPullRefresh(manager: PlaceFeedManager): PlaceFeedPullRefresh {
    val scope = rememberCoroutineScope()
    return remember { PlaceFeedPullRefresh(scope, manager) }
}
