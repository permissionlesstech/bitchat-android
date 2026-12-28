package com.bitchat.android.navigation

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.navigation3.runtime.NavKey
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/**
 * Single source of truth for the phone app's Navigation 3 back stack.
 *
 * Scoped to [ActivityRetainedScoped] so the stack survives configuration changes and is shared
 * cleanly across all destinations without prop-drilling.
 */
@ActivityRetainedScoped
class AppNavigator @Inject constructor() : Navigator {

    val backStack: SnapshotStateList<NavKey> = mutableStateListOf()

    /**
     * Called when the user goes somewhere else, before the stack changes. A screen that removes
     * itself does not count, so a chat opened from it still appears.
     */
    var onUserNavigation: (() -> Unit)? = null

    private var suspendedChatStack: List<NavKey>? = null

    val root: NavKey?
        get() = backStack.firstOrNull()

    val top: NavKey?
        get() = backStack.lastOrNull()

    /**
     * Whether the chat of [left] stays open now that this page is out of sight: another
     * conversation page took its place, and some page of the chat is still on the stack to come
     * back to. Sheets over a page do not count as pages.
     */
    fun staysInConversation(left: ConversationRoute): Boolean {
        val page = backStack.lastOrNull { it !is SheetRoute }
        return page is ConversationRoute && page != left &&
            backStack.any { it is ConversationRoute && it.conversationID == left.conversationID }
    }

    /**
     * Whether the chat itself is on the stack, not only a page about it. The profile of a group
     * member, for one, can be open without the chat with them.
     */
    fun isChatOpen(conversationID: String): Boolean = PrivateChatRoute(conversationID) in backStack

    /**
     * Ensures the stack has [initialRoot] when empty. Safe to call repeatedly across recomposition
     * or Activity recreation.
     */
    fun initializeIfEmpty(initialRoot: NavKey) {
        if (backStack.isEmpty()) {
            backStack.add(initialRoot)
        }
    }

    /**
     * Pushes [route] onto the stack.
     *
     * Invariants:
     * - A [SheetRoute] on top is always removed before pushing so a sheet can never stack on a
     *   sheet or sit beneath a full-screen destination.
     * - Pushing a route equal to the current top is a no-op (prevents double-tap duplicate screens).
     */
    override fun goTo(route: NavKey) {
        onUserNavigation?.invoke()
        if (backStack.lastOrNull() == route) return
        if (backStack.lastOrNull() is SheetRoute && backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
            if (backStack.lastOrNull() == route) return
        }
        // Keep non-root entries unique so Nav3 contentKeys never collide on A -> B -> A jumps.
        val existingIndex = backStack.indexOfLast { it == route }
        if (existingIndex > 0) {
            backStack.removeAt(existingIndex)
        }
        backStack.add(route)
    }

    override fun goBack(): Boolean {
        onUserNavigation?.invoke()
        if (backStack.size <= 1) return false
        backStack.removeAt(backStack.lastIndex)
        return true
    }

    /**
     * Removes the last non-root occurrence of [route] from the back stack.
     *
     * Unlike [goBack], this is idempotent and safe when a destination dismisses itself after
     * pushing another route (for example, `MeshPeerListRoute` opening `PrivateChatRoute` and
     * then invoking `onDismiss`) or when dismissal fires more than once.
     */
    override fun remove(route: NavKey): Boolean {
        val index = backStack.indexOfLast { it == route }
        if (index <= 0) return false
        backStack.removeAt(index)
        return true
    }

    /**
     * Removes every non-root entry matching [predicate] from the back stack.
     */
    fun removeMatching(predicate: (NavKey) -> Boolean): Boolean {
        var removed = false
        for (index in backStack.lastIndex downTo 1) {
            if (predicate(backStack[index])) {
                backStack.removeAt(index)
                removed = true
            }
        }
        suspendedChatStack?.let { saved ->
            if (saved.size > 1) {
                val filtered = buildList {
                    add(saved.first())
                    for (index in 1 until saved.size) {
                        if (!predicate(saved[index])) {
                            add(saved[index])
                        } else {
                            removed = true
                        }
                    }
                }
                suspendedChatStack = filtered.takeIf { it.size > 1 }
            }
        }
        return removed
    }

    /**
     * Pops everything above the last occurrence of [route]. Returns `true` if [route] was present
     * on the stack, or `false` (leaving the stack untouched) if [route] is absent.
     */
    override fun popTo(route: NavKey): Boolean {
        val index = backStack.indexOfLast { it == route }
        if (index < 0) return false
        onUserNavigation?.invoke()
        while (backStack.lastIndex > index) {
            backStack.removeAt(backStack.lastIndex)
        }
        return true
    }

    override fun reset(root: NavKey) {
        suspendedChatStack = null
        if (backStack.size == 1 && backStack[0] == root) return
        backStack.clear()
        backStack.add(root)
    }

    /**
     * Transitions the root destination to [desiredRoot], preserving an active [ChatRoute] stack
     * across temporary non-chat detours (such as showing
     * [StartupErrorRoute]) so returning to [ChatRoute] restores the user's open screen.
     *
     * Transient [SheetRoute] overlays are stripped from the snapshot.
     */
    fun switchRoot(desiredRoot: NavKey) {
        if (root == desiredRoot) return
        onUserNavigation?.invoke()
        if (root == ChatRoute && desiredRoot != ChatRoute) {
            val preserved = backStack.filterNot { it is SheetRoute }
            suspendedChatStack = preserved.takeIf { it.size > 1 && it.firstOrNull() == ChatRoute }
            backStack.clear()
            backStack.add(desiredRoot)
            return
        }
        if (desiredRoot == ChatRoute) {
            val restored = suspendedChatStack
            suspendedChatStack = null
            if (!restored.isNullOrEmpty() && restored.firstOrNull() == ChatRoute) {
                backStack.clear()
                backStack.addAll(restored)
                return
            }
        }
        reset(desiredRoot)
    }

    override fun replaceIfTop(old: NavKey, new: NavKey) {
        if (backStack.lastOrNull() == old) replaceTop(new)
    }

    override fun replaceTop(route: NavKey) {
        if (backStack.isEmpty()) {
            backStack.add(route)
        } else if (backStack.last() != route) {
            backStack[backStack.lastIndex] = route
        }
    }

    /**
     * Pops every entry matching [predicate] from the top down, never emptying the root.
     */
    fun popTopWhile(predicate: (NavKey) -> Boolean) {
        while (backStack.size > 1 && predicate(backStack.last())) {
            backStack.removeAt(backStack.lastIndex)
        }
    }

    fun snapshot(): ArrayList<String> =
        ArrayList(backStack.mapNotNull(AppRouteCodec::encode))

    fun restore(saved: List<String>?): Boolean {
        if (saved.isNullOrEmpty()) return false
        val decoded = saved.mapNotNull(AppRouteCodec::decode)
        if (decoded.size != saved.size || decoded.isEmpty()) return false
        backStack.clear()
        backStack.addAll(decoded)
        return true
    }
}
