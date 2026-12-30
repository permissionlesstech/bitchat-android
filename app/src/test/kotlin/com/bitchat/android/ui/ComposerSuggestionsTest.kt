package com.bitchat.android.ui

import com.bitchat.android.ui.composer.CommandContext
import com.bitchat.android.ui.composer.MaxVisibleMentionSuggestions
import com.bitchat.android.ui.composer.MentionQuery
import com.bitchat.android.ui.composer.appendMention
import com.bitchat.android.ui.composer.bridgedMentionCandidates
import com.bitchat.android.ui.composer.completeMention
import com.bitchat.android.ui.composer.filterMentionCandidates
import com.bitchat.android.ui.composer.geohashMentionCandidates
import com.bitchat.android.ui.composer.groupMentionCandidates
import com.bitchat.android.ui.composer.mentionQueryAt
import com.bitchat.android.ui.composer.meshMentionCandidates
import com.bitchat.android.ui.composer.suggestCommands
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.bitchat.android.R
import com.bitchat.android.bridge.BridgeUiState
import com.bitchat.android.bridge.BridgedParticipant
import com.bitchat.android.chat.GeoPerson
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupMember
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerSuggestionsTest {

    // MARK: - The mention being typed

    @Test
    fun `an at sign starts a mention at the start of a message or after a space`() {
        assertEquals(MentionQuery(0, 1, ""), mentionQueryAt(typed("@|")))
        assertEquals(MentionQuery(3, 6, "al"), mentionQueryAt(typed("hi @al|")))
        assertEquals(MentionQuery(1, 4, "al"), mentionQueryAt(typed("(@al|")))
    }

    @Test
    fun `the mention can be anywhere in the message`() {
        assertEquals(MentionQuery(3, 8, "al"), mentionQueryAt(typed("hi @al|ic how are you")))
    }

    @Test
    fun `other text starts no mention`() {
        assertNull(mentionQueryAt(typed("alice|")))
        assertNull(mentionQueryAt(typed("@alice |")))
        assertNull(mentionQueryAt(typed("someone@example|")))
        assertNull(mentionQueryAt(typed("|@alice")))
    }

    @Test
    fun `selected text starts no mention`() {
        assertNull(mentionQueryAt(TextFieldValue("@alice", TextRange(1, 4))))
    }

    @Test
    fun `completing a mention replaces only what was typed of it`() {
        assertEquals(typed("hi @alice |"), complete("hi @al|", "alice"))
        assertEquals(typed("hi @alice |how are you"), complete("hi @al| how are you", "alice"))
        assertEquals(typed("hi @alice |, all well?"), complete("hi @al|, all well?", "alice"))
    }

    @Test
    fun `a tapped name is added after what is written`() {
        assertEquals(typed("@alice |"), appendMention(typed("|"), "alice"))
        assertEquals(typed("hello @alice |"), appendMention(typed("hello|"), "alice"))
        assertEquals(typed("hello @alice |"), appendMention(typed("hello |"), "alice"))
    }

    // MARK: - Who is offered

    @Test
    fun `only users without an announced nickname are excluded from mentions`() {
        val suggestions = filterMentionCandidates(
            candidates = listOf(
                "alice#1234",
                "anon",
                "anon#04af",
                "anon7674#df5b",
                "anonracer#04af",
                "anonymous"
            ),
            query = ""
        )

        assertEquals(
            listOf("alice#1234", "anon7674#df5b", "anonracer#04af", "anonymous"),
            suggestions
        )
        assertTrue(suggestions.none(::isUnannouncedNickname))
    }

    @Test
    fun `mention filtering is case insensitive and removes duplicates`() {
        val suggestions = filterMentionCandidates(
            candidates = listOf("Bob#1234", "bob#1234", "bobby#5678", "alice#9999"),
            query = "BO"
        )

        assertEquals(listOf("Bob#1234", "bobby#5678"), suggestions)
    }

    @Test
    fun `names that start with what is typed come first, otherwise the order is kept`() {
        assertEquals(
            listOf("zara", "zed", "eliza"),
            filterMentionCandidates(listOf("zara", "eliza", "bob", "zed"), "z")
        )
    }

    @Test
    fun `announced names beginning with anon stay mentionable`() {
        assertTrue(isUnannouncedNickname("anon"))
        assertTrue(isUnannouncedNickname("anon#04af"))
        assertFalse(isUnannouncedNickname("anon1234#04af"))
        assertFalse(isUnannouncedNickname("anonymous#04af"))
        assertFalse(isUnannouncedNickname("anonracer"))
    }

    @Test
    fun `mention popup viewport is capped at five rows`() {
        assertEquals(5, MaxVisibleMentionSuggestions)
    }

    @Test
    fun `mesh mention candidates exclude self and blocked peers`() {
        val candidates = meshMentionCandidates(
            peerNicknames = mapOf("aaaa" to "me", "bbbb" to "alice", "cccc" to "eve"),
            myPeerID = "aaaa",
            isPeerBlocked = { it == "cccc" }
        )
        assertEquals(listOf("alice"), candidates)
    }

    @Test
    fun `geohash mention candidates exclude self and blocked pubkeys`() {
        val candidates = geohashMentionCandidates(
            people = listOf(person("a", "carol"), person("b", "blocked"), person("c", "me")),
            myNickname = "me",
            isPubkeyBlocked = { it == "b".repeat(64) }
        )
        assertEquals(listOf("carol"), candidates.map { splitSuffix(it).first })
    }

    @Test
    fun `people across the bridge can be mentioned only while messages reach them`() {
        val bridge = BridgeUiState(
            enabled = true,
            participants = listOf(
                BridgedParticipant("a".repeat(64), "dora", lastSeenMs = 1),
                BridgedParticipant("b".repeat(64), "blocked", lastSeenMs = 1),
                BridgedParticipant("c".repeat(64), null, lastSeenMs = 1)
            )
        )
        val isBlocked = { pubkey: String -> pubkey == "b".repeat(64) }

        assertEquals(listOf("dora"), bridgedMentionCandidates(bridge, isBlocked))
        assertEquals(emptyList<String>(), bridgedMentionCandidates(bridge.copy(nearbyOnly = true), isBlocked))
        assertEquals(emptyList<String>(), bridgedMentionCandidates(bridge.copy(enabled = false), isBlocked))
    }

    @Test
    fun `a group offers its members in range or not, but not us`() {
        val group = BitchatGroup(
            groupID = ByteArray(16),
            name = "synthetic",
            epoch = 1,
            members = listOf(member("a", "me"), member("b", "bob"), member("c", "alice")),
            creatorFingerprint = "a".repeat(64)
        )
        assertEquals(listOf("alice", "bob"), groupMentionCandidates(group, "A".repeat(64)))
    }

    // MARK: - Commands

    @Test
    fun `suggestions leave out commands that have a button`() {
        assertEquals(
            listOf("/clear", "/hug", "/j", "/pay", "/slap", "/unblock"),
            suggestCommands("/", CommandContext()).map { it.command }
        )
        assertTrue(suggestCommands("/bl", CommandContext()).isEmpty())
    }

    @Test
    fun `a chosen command shows its next step until something follows it`() {
        val chosen = suggestCommands("/hug ", CommandContext()).single()
        assertTrue(chosen.isChosen)
        assertEquals(R.string.command_name_next, chosen.nextStep)
        assertTrue(suggestCommands("/hug a", CommandContext()).isEmpty())
    }

    @Test
    fun `commands with a button still explain their next step when typed`() {
        assertEquals("/block", suggestCommands("/ban ", CommandContext()).single().command)
    }

    @Test
    fun `commands depend on the chat they are typed in`() {
        fun offered(context: CommandContext) = suggestCommands("/", context).map { it.command }

        assertTrue("/pass" in offered(CommandContext(isChannel = true)))
        assertFalse("/pass" in offered(CommandContext(isPrivate = true)))
        assertFalse("/pay" in offered(CommandContext(isLocation = true)))
        assertTrue("/pay" in offered(CommandContext(isPrivate = true, isLocation = true)))
    }

    /** `|` marks the cursor. */
    private fun typed(text: String) =
        TextFieldValue(text.replace("|", ""), TextRange(text.indexOf('|')))

    private fun complete(text: String, name: String): TextFieldValue {
        val value = typed(text)
        return completeMention(value, checkNotNull(mentionQueryAt(value)), name)
    }

    private fun person(digit: String, name: String) =
        GeoPerson(id = digit.repeat(64), displayName = "$name#${digit.repeat(4)}", lastSeen = Date(0))

    private fun member(digit: String, name: String) =
        GroupMember(fingerprint = digit.repeat(64), signingKey = ByteArray(32), nickname = name)
}
