package com.bitchat.watch.ui.crew

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.wear.compose.material3.AppScaffold
import com.bitchat.android.groups.CrewCheckInOutcome
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewShare
import com.bitchat.android.groups.CrewShareDuration
import com.bitchat.android.groups.CrewShareHealth
import com.bitchat.watch.ui.WearMotionRule
import com.bitchat.watch.ui.theme.BitchatWearTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "w192dp-h192dp-round-watch-xhdpi",
    // A sandbox of its own: the first test that uses Compose ties it to its main thread.
    instrumentedPackages = ["com.bitchat.watch.ui.crew.sandbox"]
)
class CrewRadarScreenTest {
    @get:Rule
    val ui = WearMotionRule()

    private val events = mutableListOf<String>()
    private var state by mutableStateOf(CrewTestData.state())

    private fun show(initial: CrewState) {
        state = initial
        val actions = CrewActions(
            onSharingChange = { events += "sharing $it" },
            onDurationChange = { events += "duration $it" },
            onShowsPositionChange = { events += "position $it" },
            onResolveBlocker = { events += "resolve" },
            onFollowsWatchChange = { events += "follows $it" },
            onCheckIn = { events += "check in $it" },
            onSosHeld = { events += "sos held" },
            onSosClick = { events += "sos click" },
            onFindableChange = { events += "findable $it" }
        )
        ui.show {
            BitchatWearTheme { AppScaffold { CrewRadarContent(state, actions, heading = { 0f }) } }
        }
    }

    /** Scrolls down until [text] stands clear of the display's edge. */
    private fun scrollTo(text: String) {
        repeat(40) {
            val bounds = ui.boundsOf(text)
            if (bounds != null && bounds.center.y in 90f..290f) return
            ui.drag(90f)
            ui.frames(40)
        }
        error("$text never came into reach")
    }

    private val shared = CrewTestData.state(
        CrewTestData.crew + CrewTestData.pin("ada", 0.0, fingerprint = CrewTestData.me)
    ).copy(
        share = CrewShare(CrewShareDuration.ONE_HOUR, CrewTestData.NOW + 52 * 60_000),
        shareHealth = CrewShareHealth.LIVE
    )

    @Test
    fun `everyone with a location is described with the way to them`() {
        show(shared)
        assertNotNull(
            ui.boundsOf(
                "Crew radar. alice, 118 m to the northeast; bob, 126 m to the west; " +
                    "nightowl, 75 m to the southeast"
            )
        )
        assertNotNull(ui.boundsOf("Live · 52 min"))
    }

    @Test
    fun `without anyone on it the radar offers to share`() {
        show(CrewTestData.state())
        assertNotNull(ui.boundsOf("No one is sharing yet"))
        ui.press("Share location")
        assertEquals(listOf("sharing true"), events)
    }

    @Test
    fun `others are shown before we show ourselves, which takes one tap`() {
        show(CrewTestData.state(CrewTestData.crew))
        ui.press("Show me")
        assertEquals(listOf("position true"), events)
    }

    @Test
    fun `what keeps the location away is said and leads to its fix`() {
        show(
            CrewTestData.state(CrewTestData.crew)
                .copy(showsPosition = true, blocker = CrewLocationBlocker.NEEDS_PERMISSION)
        )
        ui.press("Allow location")
        assertEquals(listOf("resolve"), events)
    }

    @Test
    fun `a call for help stands over the radar until it is over`() {
        show(shared)
        val call = "satoshi sent SOS, 142 m to the southeast"
        assertNull(ui.boundsOf(call))
        state = shared.copy(
            pins = shared.pins + CrewTestData.pin("satoshi", 90.0, -110.0, CrewCheckInStatus.SOS)
        )
        ui.frames(40)
        assertNotNull(ui.boundsOf(call))
        state = shared
        ui.frames(60)
        assertNull(ui.boundsOf(call))
    }

    @Test
    fun `a call for help and the ways onto the radar are large enough for a finger`() {
        show(shared.copy(pins = shared.pins + CrewTestData.pin("satoshi", 90.0, -110.0, CrewCheckInStatus.SOS)))
        assertTrue(ui.boundsOf("satoshi sent SOS, 142 m to the southeast")!!.height >= MIN_TOUCH)
        listOf("Share for 1 hour", "Share for 24 hours").forEach { duration ->
            scrollTo(duration)
            val bounds = ui.boundsOf(duration)!!
            assertTrue("$duration $bounds", bounds.height >= MIN_TOUCH && bounds.width >= MIN_TOUCH)
        }
    }

    @Test
    fun `a check-in takes one tap and shows how it went`() {
        show(shared)
        scrollTo("Moving")
        ui.press("Moving")
        assertEquals(listOf("check in MOVING"), events)
        state = shared.copy(
            lastCheckIn = CrewCheckInOutcome(CrewCheckInStatus.MOVING, false, CrewTestData.NOW)
        )
        ui.frames(30)
        assertNotNull(ui.boundsOf("Not sent. No one in range"))
    }

    @Test
    fun `sos goes out only when held long enough`() {
        show(shared)
        scrollTo("Hold for SOS")
        ui.press("Hold for SOS")
        ui.press("Hold for SOS", holdMs = SOS_HOLD_MS - 200L)
        assertTrue(events.isEmpty())
        ui.press("Hold for SOS", holdMs = SOS_HOLD_MS + 200L)
        assertEquals(listOf("sos held"), events)
    }

    @Test
    fun `scrolling with a finger on the sos button sends nothing`() {
        show(shared)
        scrollTo("Hold for SOS")
        ui.drag(120f, steps = 6, lift = false)
        ui.frames(SOS_HOLD_MS / 16 + 20)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `someone who was only seen a while ago is not shown as live`() {
        show(shared.copy(pins = shared.pins + CrewTestData.seen("satoshi", 90.0, -110.0, minutesAgo = 125)))
        assertNotNull(
            ui.boundsOf(
                "Crew radar. alice, 118 m to the northeast; bob, 126 m to the west; " +
                    "nightowl, 75 m to the southeast; satoshi, last seen about 142 m to the southeast"
            )
        )
        scrollTo("satoshi, about 142 m to the southeast, Seen 2 h ago, battery 21 percent")
    }

    @Test
    fun `letting the crew find us takes one tap`() {
        show(shared)
        scrollTo("Let crew find me")
        ui.press("Let crew find me")
        assertEquals(listOf("findable true"), events)
    }

    private companion object {
        /** 48dp at the density of these tests. */
        const val MIN_TOUCH = 96f
    }
}
