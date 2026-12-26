package com.bitchat.android.navigation

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.contains
import androidx.navigation3.runtime.metadata
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet

/**
 * Renders entries registered with [sheetEntry] as a modal bottom sheet overlaid on top of the
 * destination beneath them (which remains composed).
 */
class SheetSceneStrategy : SceneStrategy<NavKey> {

    override fun SceneStrategyScope<NavKey>.calculateScene(
        entries: List<NavEntry<NavKey>>
    ): Scene<NavKey>? {
        val top = entries.lastOrNull() ?: return null
        if (!top.metadata.contains(SheetKey)) return null
        val beneath = entries.dropLast(1)
        return SheetScene(
            key = top.contentKey,
            previousEntries = beneath,
            overlaidEntries = beneath,
            entry = top,
            onBack = onBack
        )
    }

    companion object {
        @PublishedApi
        internal fun sheet(): Map<String, Any> = metadata { put(SheetKey, Unit) }

        private object SheetKey : NavMetadataKey<Unit>
    }
}

/**
 * Registers a [SheetRoute] entry rendered via [SheetSceneStrategy].
 */
inline fun <reified K : SheetRoute> EntryProviderScope<NavKey>.sheetEntry(
    noinline content: @Composable (K) -> Unit
) = entry<K>(metadata = SheetSceneStrategy.sheet(), content = content)

@OptIn(ExperimentalMaterial3Api::class)
private data class SheetScene(
    override val key: Any,
    override val previousEntries: List<NavEntry<NavKey>>,
    override val overlaidEntries: List<NavEntry<NavKey>>,
    private val entry: NavEntry<NavKey>,
    private val onBack: () -> Unit
) : OverlayScene<NavKey> {

    override val entries: List<NavEntry<NavKey>> = listOf(entry)

    private var sheetState: SheetState? = null
    private var dismissed = false

    override val content: @Composable () -> Unit = {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        SideEffect { sheetState = state }
        val lifecycleOwner = rememberLifecycleOwner()
        BitchatBottomSheet(
            sheetState = state,
            onDismissRequest = {
                if (!dismissed) {
                    dismissed = true
                    onBack()
                }
            }
        ) {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                entry.Content()
            }
        }
    }

    override suspend fun onRemove() {
        dismissed = true
        runCatching { sheetState?.hide() }
    }
}
