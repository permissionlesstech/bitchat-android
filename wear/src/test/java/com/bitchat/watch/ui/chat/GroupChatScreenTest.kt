package com.bitchat.watch.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.geometry.center
import androidx.wear.compose.material3.AppScaffold
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.watch.ui.WearMotionRule
import com.bitchat.watch.ui.crew.CrewTestData
import com.bitchat.watch.ui.theme.BitchatWearTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "w192dp-h192dp-round-watch-xhdpi",
    // A sandbox of its own: the first test that uses Compose ties it to its main thread.
    instrumentedPackages = ["com.bitchat.watch.ui.group.sandbox"]
)
class GroupChatScreenTest {
    @get:Rule
    val ui = WearMotionRule()

    private val group = CrewTestData.group
    private val areLoaded = MutableStateFlow(false)
    private val groups = MutableStateFlow<List<BitchatGroup>>(emptyList())

    @Test
    fun `the call for help and the group's name each keep their own touch area`() {
        val opened = mutableListOf<String>()
        ui.show {
            BitchatWearTheme {
                AppScaffold {
                    Column {
                        GroupHeader("night hike", 5, expanded = true) { opened += "group" }
                        CrewAlertPill(listOf(CrewTestData.pin("satoshi", status = CrewCheckInStatus.SOS))) {
                            opened += "radar"
                        }
                    }
                }
            }
        }
        val header = ui.boundsOf("night hike")!!
        val pill = ui.boundsOf("satoshi sent SOS")!!
        // The header's row is 48dp high around its title, the pill 32dp around its text.
        val headerEnd = header.center.y + 24 * DENSITY
        val pillStart = pill.center.y - 16 * DENSITY
        assertTrue("$headerEnd over $pillStart", pillStart >= headerEnd - 1)

        ui.pressAt(pill.center.copy(y = pillStart + 2))
        // Below the pill, but within reach of a finger.
        ui.pressAt(pill.center.copy(y = pillStart + 46 * DENSITY))
        assertEquals(listOf("radar", "radar"), opened)
    }

    @Test
    fun `a group that was removed while the app was away is left once the groups are loaded`() = runTest {
        var isGone = false
        backgroundScope.launch {
            awaitGroupGone(group.peerID, areLoaded, groups)
            isGone = true
        }
        runCurrent()
        assertFalse(isGone)
        areLoaded.value = true
        runCurrent()
        assertTrue(isGone)
    }

    @Test
    fun `a group that turns up while loading stays until we are out of it`() = runTest {
        var isGone = false
        backgroundScope.launch {
            awaitGroupGone(group.peerID, areLoaded, groups)
            isGone = true
        }
        runCurrent()
        groups.value = listOf(group)
        areLoaded.value = true
        runCurrent()
        assertFalse(isGone)
        groups.value = emptyList()
        runCurrent()
        assertTrue(isGone)
    }

    private companion object {
        const val DENSITY = 2f
    }
}
