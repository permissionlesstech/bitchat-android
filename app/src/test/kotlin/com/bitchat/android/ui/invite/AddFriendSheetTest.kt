package com.bitchat.android.ui.invite

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.bitchat.android.invite.FriendInvite
import com.bitchat.android.invite.FriendInviteAcceptResult
import com.bitchat.android.invite.FriendInviteError
import com.bitchat.android.invite.GroupInviteTest
import com.bitchat.android.language.EnglishApplication
import com.bitchat.android.language.EnglishResources
import com.bitchat.android.ui.theme.BitchatTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = EnglishApplication::class)
class AddFriendSheetTest {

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

    private val goldenInviteUrl =
        "https://bitchat.free/invite#v=1&n=alice%20%26%20bob&k=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA&s=5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA&p=npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv&b=brS-4XuVdXA0yxhqXyZg__15Sj6NQPfrj8TOU2vfOHR8tBTF6StqyyOXgk-FqddZmfYMuWBf3eXYv77nmQ2IhA&e=qqUxc1hcLEciYiIjRXkFn4_qLPs8TIL2Oa2en6kp4LM5DlVbcSWO4cmECtRvg9AlV1lTZ8M4q81PfVSgz2BRCQ"

    @Test
    fun `My invite tab displays QR actions with 48dp touch targets and copies invite link`() {
        val myInvite = requireNotNull(FriendInvite.parse(goldenInviteUrl))

        compose.setContent {
            val resources = EnglishResources(RuntimeEnvironment.getApplication().resources)
            CompositionLocalProvider(LocalResources provides resources) {
                BitchatTheme {
                    AddFriendSheetContent(
                        nickname = "alice & bob",
                        myInvite = myInvite,
                        onAcceptInvite = { FriendInviteAcceptResult.Failed(FriendInviteError.INVALID_LINK) },
                        onDismiss = {},
                        onInviteAccepted = {}
                    )
                }
            }
        }

        compose.onNodeWithText("Scan to add me").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Copy invite link")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        compose.onNodeWithText("Copied").assertIsDisplayed()
        compose.onNodeWithText("Share invite link")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `external link confirmation omits camera prompt, surfaces errors, and accepts valid invite`() {
        val acceptedInvite = requireNotNull(FriendInvite.parse(goldenInviteUrl))
        var acceptedConversationID: String? = null

        compose.setContent {
            val resources = EnglishResources(RuntimeEnvironment.getApplication().resources)
            CompositionLocalProvider(LocalResources provides resources) {
                BitchatTheme {
                    AddFriendSheetContent(
                        nickname = "bob",
                        myInvite = null,
                        initialInput = "https://bitchat.free/invite#broken",
                        startsOnAddTab = true,
                        onAcceptInvite = { raw ->
                            val parsed = FriendInvite.parse(raw)
                            if (parsed != null) {
                                FriendInviteAcceptResult.Accepted(parsed, parsed.contactConversationID)
                            } else {
                                FriendInviteAcceptResult.Failed(FriendInviteError.INVALID_LINK)
                            }
                        },
                        onDismiss = {},
                        onInviteAccepted = { acceptedConversationID = it }
                    )
                }
            }
        }

        // Camera scanner / permission prompt must not exist when opened to confirm a URL.
        compose.onNodeWithText("Enable camera").assertDoesNotExist()

        // Submitting the broken link surfaces the localized error inline.
        compose.onNodeWithText("Add").performScrollTo().performClick()
        compose.onNodeWithText("That doesn't look like a valid bitchat invite link.")
            .performScrollTo()
            .assertIsDisplayed()

        // Replacing with a valid link clears the error and accepts on tap.
        compose.onNode(hasSetTextAction())
            .performTextReplacement(goldenInviteUrl)
        compose.onNodeWithText("Add").performScrollTo().performClick()
        assertEquals(acceptedInvite.contactConversationID, acceptedConversationID)
    }

    @Test
    fun `a link to a group says who invites to what and joins nothing before Accept`() {
        val link = "bitchat://crew?${GroupInviteTest.TRIP}"
        val accepted = mutableListOf<String>()
        var isDismissed = false
        compose.setContent {
            val resources = EnglishResources(RuntimeEnvironment.getApplication().resources)
            CompositionLocalProvider(LocalResources provides resources) {
                BitchatTheme {
                    AddFriendSheetContent(
                        nickname = "bob",
                        myInvite = null,
                        initialInput = link,
                        startsOnAddTab = true,
                        onAcceptInvite = {
                            accepted += it
                            FriendInviteAcceptResult.Failed(FriendInviteError.ALREADY_IN_GROUP)
                        },
                        onDismiss = { isDismissed = true },
                        onInviteAccepted = {}
                    )
                }
            }
        }

        compose.onNodeWithText("Weekend Trip").assertIsDisplayed()
        compose.onNodeWithText("alice", substring = true).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(emptyList<String>(), accepted)

        compose.onNodeWithText("Accept").performScrollTo().performClick()
        assertEquals(listOf(link), accepted)
        compose.onNodeWithText("You are already in this group.").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        assertEquals(true, isDismissed)
    }

    @Test
    fun `two quick taps on Accept add the person once`() {
        val invite = requireNotNull(FriendInvite.parse(goldenInviteUrl))
        var accepted = 0
        compose.setContent {
            val resources = EnglishResources(RuntimeEnvironment.getApplication().resources)
            CompositionLocalProvider(LocalResources provides resources) {
                BitchatTheme {
                    AddFriendSheetContent(
                        nickname = "bob",
                        myInvite = null,
                        initialInput = "bitchat://crew?${GroupInviteTest.TRIP}",
                        startsOnAddTab = true,
                        onAcceptInvite = {
                            accepted++
                            FriendInviteAcceptResult.Accepted(invite, invite.contactConversationID)
                        },
                        onDismiss = {},
                        onInviteAccepted = {}
                    )
                }
            }
        }

        val accept = compose.onNodeWithText("Accept").performScrollTo()
        accept.performClick()
        accept.performClick()
        assertEquals(1, accepted)
    }
}
