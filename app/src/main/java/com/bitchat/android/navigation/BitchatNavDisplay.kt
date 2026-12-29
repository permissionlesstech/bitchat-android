package com.bitchat.android.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.ui.NavDisplay

/**
 * Top-level Navigation 3 display with saveable state + per-entry ViewModelStore decorators,
 * RTL-aware slide transitions, and bottom-sheet overlay scene support.
 */
@Composable
fun BitchatNavDisplay(
    navigator: AppNavigator,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    sceneStrategies: List<SceneStrategy<NavKey>> = remember { listOf(SheetSceneStrategy()) },
    entries: EntryProviderScope<NavKey>.() -> Unit
) {
    val layoutDirection = LocalLayoutDirection.current
    NavDisplay(
        backStack = navigator.backStack,
        modifier = modifier,
        onBack = { if (!navigator.goBack()) onExit() },
        sceneStrategies = sceneStrategies,
        transitionSpec = { ScreenTransitions.push(layoutDirection) },
        popTransitionSpec = { ScreenTransitions.pop(layoutDirection) },
        predictivePopTransitionSpec = { ScreenTransitions.pop(layoutDirection) },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator()
        ),
        entryProvider = entryProvider(builder = entries)
    )
}
