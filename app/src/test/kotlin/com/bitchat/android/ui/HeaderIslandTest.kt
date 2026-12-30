package com.bitchat.android.ui

import com.bitchat.android.chat.GeoPerson
import com.bitchat.android.chat.notice
import com.bitchat.android.ui.chat.ChannelButton
import com.bitchat.android.ui.chat.GroupHeaderIsland
import com.bitchat.android.ui.chat.HeaderIsland
import com.bitchat.android.ui.chat.HeaderPeople
import com.bitchat.android.ui.chat.MessagesMark
import com.bitchat.android.ui.people.GeohashPeople
import com.bitchat.android.ui.people.GeohashPeopleSections
import com.bitchat.android.ui.people.NetworkEntries
import com.bitchat.android.ui.people.NetworkPerson
import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.bridge.BridgedParticipant
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperIsland
import com.bitchat.android.core.ui.component.paper.PaperIslandAction
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The place in the header, the people and messages at its end, and where the people lead. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HeaderIslandTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            }
        })
        .around(compose)

    /** Local JVM tests do not package app resources. */
    private fun labelResources(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = when (id) {
                R.string.messages_title -> "Messages"
                R.string.cd_messages_unread -> "Messages, unread"
                R.string.cd_messages_alert -> "Messages, someone needs help"
                R.string.cd_open_walkie -> "Open walkie-talkie"
                R.string.cd_crew_radar -> "Open crew radar"
                else -> "label"
            }

            override fun getString(id: Int): String = getText(id).toString()

            override fun getString(id: Int, vararg formatArgs: Any?): String = "${formatArgs.first()} bridged"

            override fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any?): String =
                "${formatArgs.first()} people"
        }
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalResources provides labelResources(), content = content)
    }

    private fun island(people: HeaderPeople, mark: MessagesMark = MessagesMark.NONE, taps: MutableList<String> = mutableListOf()) =
        show {
            HeaderIsland(
                people = people,
                mark = mark,
                onPeopleClick = { taps += "people" },
                onMessagesClick = { taps += "messages" }
            )
        }

    @Test
    fun `people and messages are two targets that lead to two places`() {
        val taps = mutableListOf<String>()
        island(HeaderPeople(here = 4), MessagesMark.UNREAD, taps)

        for (label in listOf("4 people", "Messages, unread")) {
            compose.onNodeWithContentDescription(label)
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .assertHasClickAction()
                .performClick()
        }
        assertEquals(listOf("people", "messages"), taps)
    }

    @Test
    fun `a group has its walkie-talkie and its crew radar one tap away`() {
        val taps = mutableListOf<String>()
        show {
            GroupHeaderIsland(
                isAlerting = true,
                onWalkieTalkieClick = { taps += "walkie" },
                onCrewRadarClick = { taps += "radar" }
            )
        }

        for (label in listOf("Open walkie-talkie", "Open crew radar")) {
            compose.onNodeWithContentDescription(label)
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .assertHasClickAction()
                .performClick()
        }
        assertEquals(listOf("walkie", "radar"), taps)
    }

    @Test
    fun `everyone is counted in words, and those across the bridge once more on their own`() {
        island(HeaderPeople(here = 4, acrossTheBridge = 3))

        compose.onNodeWithContentDescription("7 people, 3 bridged").assertExists()
    }

    @Test
    fun `a call for help is said in words too`() {
        island(HeaderPeople(here = 0), MessagesMark.ALERT)

        compose.onNodeWithContentDescription("0 people").assertExists()
        compose.onNodeWithContentDescription("Messages, someone needs help").assertExists()
    }

    @Test
    fun `a location channel has the name of its place below, once that is known`() {
        var place by mutableStateOf(PlaceFeedTarget("u4pr", locationName = null, isTeleported = true))
        show { ChannelButton(place = place, onClick = {}) }

        compose.onNodeWithText("#u4pr", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Old harbour", useUnmergedTree = true).assertDoesNotExist()

        place = place.copy(locationName = "Old harbour")
        compose.onNodeWithText("Old harbour", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `an island with one action is as big as any other header button`() {
        show {
            Box(Modifier.width(300.dp)) {
                PaperIsland(Modifier.testTag("island")) {
                    PaperIslandAction(PaperIcons.Settings, "Settings", onClick = {})
                }
            }
        }
        compose.onNodeWithTag("island").assertWidthIsEqualTo(48.dp)
        val bounds = compose.onNodeWithTag("island").getUnclippedBoundsInRoot()
        assertEquals(48f, (bounds.bottom - bounds.top).value, 0.5f)
    }

    @Test
    fun `the crowd begins below everything that comes before it`() {
        val others = listOf(NetworkPerson("peer-1", "solace", isConnected = true))

        assertEquals(2, entries(others = others).peopleIndex())
        assertEquals(1, entries(hasNearbyCard = false, geohashPeople = place()).peopleIndex())
        // Two favorites, and the channels with their heading.
        val favorites = listOf("peer-2", "peer-3").map { NetworkPerson(it, it, isConnected = true) }
        assertEquals(
            7,
            entries(favorites = favorites, channels = listOf("#hiking", "#maps"), others = others).peopleIndex()
        )
        val bridged = listOf(BridgedParticipant("ab".repeat(32), "juniper", lastSeenMs = 1L))
        assertEquals(2, entries(bridged = bridged).peopleIndex())
    }

    @Test
    fun `there is no crowd to go to when everyone around has a conversation`() {
        assertNull(entries(channels = listOf("#hiking")).peopleIndex())
    }

    @Test
    fun `the crowd is not looked for while those above it may still arrive`() {
        val bridged = listOf(BridgedParticipant("ab".repeat(32), "juniper", lastSeenMs = 1L))

        assertNull(entries(isLoaded = false, bridged = bridged).peopleIndex())
    }

    private fun place() = GeohashPeople(
        sections = GeohashPeopleSections(
            onLocation = emptyList(),
            teleportedIn = listOf(GeoPerson("cd".repeat(32), "moss", Date(0)))
        ),
        myPubkey = null,
        duplicateNames = emptySet()
    )

    private fun entries(
        isLoaded: Boolean = true,
        hasNearbyCard: Boolean = true,
        favorites: List<NetworkPerson> = emptyList(),
        channels: List<String> = emptyList(),
        geohashPeople: GeohashPeople? = null,
        others: List<NetworkPerson> = emptyList(),
        bridged: List<BridgedParticipant> = emptyList()
    ) = NetworkEntries(
        isLoaded = isLoaded,
        hasNearbyCard = hasNearbyCard,
        notice = null,
        conversations = emptyList(),
        favorites = favorites,
        channels = channels,
        geohashPeople = geohashPeople,
        others = others,
        bridged = bridged
    )
}
