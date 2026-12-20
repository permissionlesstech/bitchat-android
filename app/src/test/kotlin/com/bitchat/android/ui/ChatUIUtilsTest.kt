package com.bitchat.android.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.DarkBitchatColorScheme
import com.bitchat.android.ui.theme.DarkPaperPalette
import com.bitchat.android.ui.theme.LightBitchatColorScheme
import com.bitchat.android.ui.theme.LightPaperPalette
import com.bitchat.android.ui.theme.MessageBodyTextStyle
import com.bitchat.android.ui.theme.MessageSenderTextStyle
import com.bitchat.android.ui.theme.PeerColorStyle
import com.bitchat.android.ui.theme.PaperSansFamily
import com.bitchat.android.ui.theme.colorForPeer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Runs under Robolectric because URL detection in message bodies goes through
 * `android.util.Patterns.WEB_URL`, which is null on a bare JVM.
 */
@RunWith(RobolectricTestRunner::class)
class ChatUIUtilsTest {
    private val timeFormatter = SimpleDateFormat(CHAT_TIMESTAMP_PATTERN, Locale.ROOT).apply {
        timeZone = java.util.TimeZone.getTimeZone("UTC")
    }

    private val palette = DarkPaperPalette
    private val colorScheme = DarkBitchatColorScheme

    private fun message(
        content: String,
        sender: String = "alice",
        powDifficulty: Int? = null,
    ) = BitchatMessage(
        sender = sender,
        content = content,
        timestamp = Date(0),
        powDifficulty = powDifficulty,
    )

    // MARK: - Timestamp metadata

    @Test
    fun `text message metadata separates PoW badge with one space`() {
        assertEquals(
            "00:00 ⛨12b",
            formatTextMessageMetadata(message("hello", powDifficulty = 12), timeFormatter).text,
        )
    }

    @Test
    fun `text message metadata omits non-positive PoW difficulty`() {
        assertEquals(
            "00:00",
            formatTextMessageMetadata(message("hello", powDifficulty = 0), timeFormatter).text,
        )
    }

    // MARK: - Body with inline trailing timestamp

    @Test
    fun `body appends timestamp inline after the message text`() {
        val body = formatTextMessageBody(
            message = message("hello there"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
        )

        assertEquals("hello there  00:00", body.text)
        val timestamp = body.spanStyles.first {
            body.text.substring(it.start, it.end) == "  00:00"
        }.item
        assertEquals(10.sp, timestamp.fontSize)
        assertEquals(FontWeight.Normal, timestamp.fontWeight)
        assertEquals(palette.inkFaint, timestamp.color)
    }

    @Test
    fun `body appends PoW badge after the inline timestamp`() {
        val body = formatTextMessageBody(
            message = message("mined", powDifficulty = 8),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
        )

        assertEquals("mined  00:00 ⛨8b", body.text)
        val timestampAndPow = body.spanStyles.first {
            body.text.substring(it.start, it.end) == "  00:00 ⛨8b"
        }.item
        assertEquals(10.sp, timestampAndPow.fontSize)
        assertEquals(palette.inkFaint, timestampAndPow.color)
    }

    @Test
    fun `body can omit the timestamp for callers that render it separately`() {
        val body = formatTextMessageBody(
            message = message("hello there"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )

        assertEquals("hello there", body.text)
    }

    @Test
    fun `body renders plain text in the neutral palette color, not terminal green`() {
        val body = formatTextMessageBody(
            message = message("plain words"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )

        val textStyle = body.spanStyles.first { it.start == 0 }
        assertEquals(colorScheme.onSurface, textStyle.item.color)
    }

    @Test
    fun `chat text styles match the exported type scale`() {
        // Soft Paper reads in the platform sans; the Matrix transcript keeps the mono metrics.
        assertEquals(15.sp, MessageBodyTextStyle.fontSize)
        assertEquals(21.sp, MessageBodyTextStyle.lineHeight)
        assertEquals(FontWeight.Normal, MessageBodyTextStyle.fontWeight)
        assertEquals(PaperSansFamily, MessageBodyTextStyle.fontFamily)
        assertEquals(14.sp, ChatVisualTokens.MatrixBodyStyle.fontSize)
        assertEquals(20.sp, ChatVisualTokens.MatrixBodyStyle.lineHeight)
        assertEquals(BitchatFontFamily, ChatVisualTokens.MatrixBodyStyle.fontFamily)
        assertEquals(13.sp, MessageSenderTextStyle.fontSize)
        assertEquals(16.sp, MessageSenderTextStyle.lineHeight)
        assertEquals(FontWeight.SemiBold, MessageSenderTextStyle.fontWeight)
    }

    @Test
    fun `body does not bold plain text for the sender's own messages`() {
        // Regression guard: the old renderer bolded the entire body when the message was yours,
        // and again when you were mentioned, which is what made busy channels unreadable.
        val body = formatTextMessageBody(
            message = message("my own words", sender = "bob"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )

        assertTrue(
            "no span should force a bold weight",
            body.spanStyles.none { it.item.fontWeight?.weight?.let { w -> w >= 700 } == true }
        )
    }

    // MARK: - Mention chips

    private fun mentionChipSpans(body: androidx.compose.ui.text.AnnotatedString) =
        body.spanStyles.filter { it.item.background.isSpecified() }

    private fun androidx.compose.ui.graphics.Color.isSpecified() =
        this != androidx.compose.ui.graphics.Color.Unspecified && alpha > 0f

    @Test
    fun `mention renders as a single contiguous background chip`() {
        val body = formatTextMessageBody(
            message = message("hey @carol#04af what's up"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )

        val chips = mentionChipSpans(body)
        assertEquals("expected exactly one chip", 1, chips.size)

        // The chip must cover "@carol#04af" as one run so it paints without seams.
        val chip = chips.single()
        assertEquals("@carol#04af", body.text.substring(chip.start, chip.end))
    }

    @Test
    fun `mention targeting the current user uses the orange accent`() {
        val body = formatTextMessageBody(
            message = message("ping @bob now"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )

        val chip = mentionChipSpans(body).single()
        assertEquals(palette.accentOrange.copy(alpha = MENTION_CHIP_ALPHA_SELF), chip.item.background)
        assertEquals(0.2f, chip.item.background.alpha)

        val nameStyle: SpanStyle = body.spanStyles
            .first { it.start == chip.start && it.item.color == palette.accentOrange }
            .item
        assertEquals(palette.accentOrange, nameStyle.color)
    }

    @Test
    fun `mention of another user is tinted by that user's own peer color`() {
        val pubkey = "0123456789abcdef".repeat(4)
        val identity = PeerIdentity.nostr(pubkey)
        val mentionPeerIdentities = buildMentionPeerIdentityMap(
            messages = listOf(
                BitchatMessage(
                    sender = "carol#04af",
                    content = "hello",
                    timestamp = Date(0),
                    senderPeerID = "nostr:${pubkey.take(8)}",
                    senderNostrPubkey = pubkey,
                )
            )
        )
        val body = formatTextMessageBody(
            message = message("cc @carol#04af"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            mentionPeerIdentities = mentionPeerIdentities,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )

        val expected = colorForPeer(identity, palette)
        val chip = mentionChipSpans(body).single()
        assertEquals(expected.copy(alpha = MENTION_CHIP_ALPHA), chip.item.background)
        assertTrue(body.spanStyles.any { it.item.color == expected })
    }

    @Test
    fun `composer colors nickname and hash suffix from the mentioned peer identity`() {
        val pubkey = "0123456789abcdef".repeat(4)
        val identity = PeerIdentity.nostr(pubkey)
        val token = "@carol#04af"
        val input = "ping $token now"
        val transformed = MentionVisualTransformation(
            mentionPeerIdentities = mapOf("carol#04af" to identity),
            palette = palette,
        ).filter(AnnotatedString(input)).text

        val expectedColor = colorForPeer(identity, palette)
        val tokenStart = input.indexOf(token)
        val suffixStart = input.indexOf("#04af")
        val tokenEnd = tokenStart + token.length

        assertEquals(input, transformed.text)
        assertTrue(transformed.spanStyles.any {
            it.start == tokenStart &&
                it.end == tokenEnd &&
                it.item.background == expectedColor.copy(alpha = MENTION_CHIP_ALPHA)
        })
        assertTrue(transformed.spanStyles.any {
            it.start == tokenStart &&
                it.end == suffixStart &&
                it.item.color == expectedColor
        })
        assertTrue(transformed.spanStyles.any {
            it.start == suffixStart &&
                it.end == tokenEnd &&
                it.item.color == expectedColor.copy(alpha = SUFFIX_ALPHA)
        })
    }

    @Test
    fun `separate history and participant candidates preserve ambiguous mentions`() {
        val first = PeerIdentity.mesh("1111111111111111")
        val second = PeerIdentity.mesh("2222222222222222")
        val history = buildMentionCandidates(
            emptyList(), listOf("alice#1111" to first, "alice#2222" to second)
        )
        val participants = buildMentionCandidates(emptyList(), listOf("alice#1111" to first))

        val resolved = resolveMentionCandidates(history, participants)

        assertFalse(resolved.containsKey("alice"))
        assertEquals(first, resolved["alice#1111"])
        assertEquals(second, resolved["alice#2222"])
        assertEquals(
            buildMentionPeerIdentityMap(
                emptyList(), listOf("alice#1111" to first, "alice#2222" to second)
            ),
            resolved
        )
    }

    @Test
    fun `ambiguous base nickname is not assigned to the wrong peer`() {
        val firstIdentity = PeerIdentity.nostr("11111111".repeat(8))
        val secondIdentity = PeerIdentity.nostr("22222222".repeat(8))
        val identities = buildMentionPeerIdentityMap(
            messages = emptyList(),
            knownPeers = listOf(
                "alice#1111" to firstIdentity,
                "alice#2222" to secondIdentity,
            )
        )

        assertEquals(firstIdentity, identities["alice#1111"])
        assertEquals(secondIdentity, identities["alice#2222"])
        assertFalse(identities.containsKey("alice"))
        assertEquals(
            firstIdentity,
            resolveMentionPeerIdentity("@alice#1111", identities)
        )
        assertEquals(null, resolveMentionPeerIdentity("@alice", identities))
    }

    @Test
    fun `unsuffixed nickname is unique when only one peer uses it`() {
        val resolved = resolvePeerIDForNickname(
            "Alice",
            mapOf("aabbccdd" to "alice")
        )
        assertEquals(NicknameResolution.Unique("aabbccdd"), resolved)
    }

    @Test
    fun `unsuffixed nickname is refused when two peers share it`() {
        val resolved = resolvePeerIDForNickname(
            "alice",
            mapOf(
                "1111aaaa" to "alice",
                "2222bbbb" to "alice",
            )
        )
        assertEquals(NicknameResolution.Ambiguous, resolved)
        assertEquals(null, uniquePeerIDForNickname("alice", mapOf(
            "1111aaaa" to "alice",
            "2222bbbb" to "alice",
        )))
    }

    @Test
    fun `hash suffix selects the colliding peer`() {
        val nicknames = mapOf(
            "1111aaaa" to "alice",
            "2222bbbb" to "alice",
        )
        assertEquals(
            NicknameResolution.Unique("1111aaaa"),
            resolvePeerIDForNickname("alice#1111", nicknames)
        )
        assertEquals(
            NicknameResolution.Unique("2222bbbb"),
            resolvePeerIDForNickname("ALICE#2222", nicknames)
        )
    }

    @Test
    fun `mesh people-list suffix is the first four hex characters of the peer id`() {
        val nicknames = mapOf(
            "1111aaaa" to "alice",
            "2222bbbb" to "alice",
            "ccccdddd" to "bob",
        )
        val duplicates = duplicateMeshBaseNames(nicknames)
        assertEquals(setOf("alice"), duplicates)
        assertEquals("alice#1111", disambiguatedMeshDisplayName("1111aaaa", "alice", duplicates))
        assertEquals("alice#2222", disambiguatedMeshDisplayName("2222bbbb", "alice", duplicates))
        assertEquals("bob", disambiguatedMeshDisplayName("ccccdddd", "bob", duplicates))
        assertEquals(
            "#1111",
            meshIdentitySuffix("1111aaaa", "alice", showHashSuffix = true)
        )
        assertEquals("", meshIdentitySuffix("1111aaaa", "alice", showHashSuffix = false))
        assertEquals("#1111", meshIdentitySuffix("1111aaaa", "You", showHashSuffix = true))
    }

    @Test
    fun `claimed suffix cannot impersonate another mesh peer`() {
        val nicknames = mapOf("1111aaaa" to "alice", "2222bbbb" to "alice#1111")
        val duplicates = duplicateMeshBaseNames(nicknames)
        assertEquals("alice#2222", disambiguatedMeshDisplayName("2222bbbb", "alice#1111", duplicates))
        assertEquals(NicknameResolution.Ambiguous, resolvePeerIDForNickname("alice", nicknames))
        assertEquals(NicknameResolution.Unique("1111aaaa"), resolvePeerIDForNickname("alice#1111", nicknames))
        assertEquals(NicknameResolution.Unique("2222bbbb"), resolvePeerIDForNickname("alice#2222", nicknames))
    }

    @Test
    fun `cached geohash decorations are resolved using the actual pubkey suffix`() {
        val nicknames = mapOf("1111aaaa" to "alice#bbbb", "2222bbbb" to "alice#bbbb")
        val lastFour: (String) -> String = { "#${it.takeLast(4)}" }
        assertEquals(NicknameResolution.Ambiguous, resolvePeerIDForNickname("alice", nicknames, lastFour))
        assertEquals(NicknameResolution.Unique("1111aaaa"), resolvePeerIDForNickname("alice#aaaa", nicknames, lastFour))
        assertEquals(NicknameResolution.Unique("2222bbbb"), resolvePeerIDForNickname("alice#bbbb", nicknames, lastFour))
    }

    @Test
    fun `whitespace cannot hide a collision from the people list`() {
        val nicknames = mapOf("1111aaaa" to "alice", "2222bbbb" to " alice ")
        assertEquals(setOf("alice"), duplicateMeshBaseNames(nicknames))
        assertEquals("alice#2222", disambiguatedMeshDisplayName("2222bbbb", " alice ", duplicateMeshBaseNames(nicknames)))
        assertEquals(NicknameResolution.Ambiguous, resolvePeerIDForNickname("alice", nicknames))
    }

    @Test
    fun `canonically equivalent Unicode names share the same collision policy`() {
        val nicknames = mapOf("1111aaaa" to "café", "2222bbbb" to "cafe\u0301")
        assertEquals(setOf("café"), duplicateMeshBaseNames(nicknames))
        assertEquals(NicknameResolution.Ambiguous, resolvePeerIDForNickname("café", nicknames))
        assertEquals(NicknameResolution.Unique("2222bbbb"), resolvePeerIDForNickname("café#2222", nicknames))
    }

    @Test
    fun `colliding identity abbreviations remain ambiguous`() {
        assertEquals(NicknameResolution.Ambiguous, resolvePeerIDForNickname(
            "alice#1111", mapOf("1111aaaa" to "alice", "1111bbbb" to "alice")
        ))
    }

    @Test
    fun `unknown nickname resolves to none`() {
        assertEquals(
            NicknameResolution.None,
            resolvePeerIDForNickname("bob", mapOf("1111aaaa" to "alice"))
        )
    }

    @Test
    fun `geohash last-four suffix selects the colliding pubkey`() {
        val nicknames = mapOf(
            "1111aaaa" to "alice",
            "2222bbbb" to "alice",
        )
        val lastFour: (String) -> String = { "#${it.takeLast(4)}" }
        assertEquals(
            NicknameResolution.Unique("1111aaaa"),
            resolvePeerIDForNickname("alice#aaaa", nicknames, lastFour)
        )
        assertEquals(
            NicknameResolution.Ambiguous,
            resolvePeerIDForNickname("alice", nicknames, lastFour)
        )
    }

    @Test
    fun `message without mentions has no background chips`() {
        val body = formatTextMessageBody(
            message = message("no mentions in here"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )

        assertTrue(mentionChipSpans(body).isEmpty())
    }

    // MARK: - System / action messages

    @Test
    fun `system message uses a double-slash prefix and no brackets`() {
        val text = formatSystemMessage(
            message = message("Tor started. Routing all chats via Tor", sender = "system"),
            contentColor = colorScheme.onSurface,
            timeFormatter = timeFormatter,
        ).text

        assertEquals("// Tor started. Routing all chats via Tor  00:00", text)
    }

    @Test
    fun `system message is not italic`() {
        // The old treatment was `* italic asterisks *`, which competed visually with real
        // messages despite being lower-priority narration.
        val annotated = formatSystemMessage(
            message = message("tor restarting", sender = "system"),
            contentColor = colorScheme.onSurface,
            timeFormatter = timeFormatter,
        )

        assertTrue(annotated.spanStyles.all { it.item.fontStyle == null })
    }

    @Test
    fun `system action and timestamp use their exported weights sizes and opacity`() {
        val annotated = formatSystemMessage(
            message = message("tor restarting", sender = "system"),
            contentColor = colorScheme.onSurface,
            timeFormatter = timeFormatter,
        )

        val action = annotated.spanStyles.first {
            annotated.text.substring(it.start, it.end) == "// tor restarting"
        }.item
        val time = annotated.spanStyles.first {
            annotated.text.substring(it.start, it.end) == "  00:00"
        }.item

        assertEquals(12.sp, action.fontSize)
        assertEquals(FontWeight.Medium, action.fontWeight)
        assertEquals(colorScheme.onSurface.copy(alpha = 0.5f), action.color)
        assertEquals(10.sp, time.fontSize)
        assertEquals(FontWeight.Normal, time.fontWeight)
        assertEquals(colorScheme.onSurface.copy(alpha = 0.5f), time.color)
    }

    // MARK: - Sender label

    @Test
    fun `sender label drops angle brackets and dims the hash suffix`() {
        val sender = formatTextMessageSender(
            message = message("hi", sender = "carol#04af"),
            currentUserNickname = "bob",
            myPeerID = "peer-me",
            palette = palette,
        )

        assertEquals("@carol #04af", sender.text)

        val suffixSpan = sender.spanStyles.first { sender.text.substring(it.start, it.end) == "#04af" }
        val nameSpan = sender.spanStyles.first { sender.text.substring(it.start, it.end) == "@carol" }
        assertNotNull(suffixSpan.item.color)
        assertEquals(14.sp, nameSpan.item.fontSize)
        assertEquals(FontWeight.SemiBold, nameSpan.item.fontWeight)
        assertEquals(14.sp, suffixSpan.item.fontSize)
        assertEquals(FontWeight.Normal, suffixSpan.item.fontWeight)
        assertEquals(ChatVisualTokens.SenderSuffixAlpha, suffixSpan.item.color.alpha)
        assertTrue(
            "suffix must be dimmer than the name",
            suffixSpan.item.color.alpha < nameSpan.item.color.alpha
        )
    }

    @Test
    fun `sender label annotates the nickname for others but not for yourself`() {
        val other = formatTextMessageSender(
            message = message("hi", sender = "carol#04af"),
            currentUserNickname = "bob",
            myPeerID = "peer-me",
            palette = palette,
        )
        assertEquals(1, other.getStringAnnotations("nickname_click", 0, other.length).size)

        val mine = formatTextMessageSender(
            message = message("hi", sender = "bob"),
            currentUserNickname = "bob",
            myPeerID = "peer-me",
            palette = palette,
        )
        assertTrue(mine.getStringAnnotations("nickname_click", 0, mine.length).isEmpty())
    }

    // MARK: - Peer colors

    @Test
    fun `peer identity factories normalize stable IDs without resolving UI colors`() {
        assertEquals(
            PeerIdentity.mesh("abcdef"),
            PeerIdentity.mesh("ABCDEF")
        )
        assertEquals(
            PeerIdentity.nostr("abcdef"),
            PeerIdentity.nostr("ABCDEF")
        )
        assertEquals(
            PeerIdentity.nostr("abcdef"),
            PeerIdentity.nostr("nostr:nostr_ABCDEF")
        )
        assertEquals(
            "nostr:nostr:abcdef01",
            PeerIdentity.nostr("ABCDEF0123456789").stableKey
        )
        assertEquals("alice#1234", PeerIdentity.nickname("ALICE#1234").stableKey)
    }

    @Test
    fun `peer color hue is stable across light and dark, only chroma differs`() {
        // Hue derivation must stay byte-identical to iOS; only saturation/value are tuned per
        // theme so dark mode stays muted-but-bright and light mode stays deep-but-readable.
        val identity = PeerIdentity.mesh("abc")
        val dark = colorForPeer(identity, DarkPaperPalette)
        val light = colorForPeer(identity, LightPaperPalette)

        val darkHsv = FloatArray(3)
        val lightHsv = FloatArray(3)
        rgbToHsv(dark.red, dark.green, dark.blue, darkHsv)
        rgbToHsv(light.red, light.green, light.blue, lightHsv)

        assertEquals(darkHsv[0].toDouble(), lightHsv[0].toDouble(), 1.0)
        assertEquals(DarkPaperPalette.peerColors.saturation.toDouble(), darkHsv[1].toDouble(), 0.01)
        assertEquals(DarkPaperPalette.peerColors.value.toDouble(), darkHsv[2].toDouble(), 0.01)
        assertEquals(LightPaperPalette.peerColors.saturation.toDouble(), lightHsv[1].toDouble(), 0.01)
        assertEquals(LightPaperPalette.peerColors.value.toDouble(), lightHsv[2].toDouble(), 0.01)
        // Dark theme: muted chroma, never dark (readable on near-black).
        assertTrue(darkHsv[1] < 0.75f)
        assertTrue(darkHsv[2] >= 0.75f)
        // Light theme: avoid neon / near-white peer labels.
        assertTrue(lightHsv[1] < 0.85f)
        assertTrue(lightHsv[2] <= 0.55f)
    }

    @Test
    fun `peer color avoids the orange hue reserved for self`() {
        // Sweep a range of seeds; none may land within the reserved orange band.
        repeat(500) { i ->
            val color = colorForPeer(
                PeerIdentity.mesh("seed$i"),
                DarkPaperPalette
            )
            val hsv = FloatArray(3)
            rgbToHsv(color.red, color.green, color.blue, hsv)
            val distanceFromOrange = kotlin.math.abs(hsv[0] - 30f)
            assertTrue(
                "seed$i resolved to ${hsv[0]}°, inside the reserved orange band",
                distanceFromOrange >= 17f || hsv[1] < 0.01f
            )
        }
    }

    @Test
    fun `material owns standard text while Bitchat palette owns peer chroma`() {
        // Soft Paper: standard text is the palette's ink in each theme.
        assertEquals(DarkPaperPalette.ink, DarkBitchatColorScheme.onSurface)
        assertEquals(LightPaperPalette.ink, LightBitchatColorScheme.onSurface)
        assertTrue(LightBitchatColorScheme.onSurface != DarkBitchatColorScheme.onSurface)
        assertTrue(
            LightPaperPalette.peerColors != DarkPaperPalette.peerColors
        )
    }

    @Test
    fun `geohash chat and people sheet resolve the same full Nostr identity`() {
        val pubkey = "ABCDEF0123456789".repeat(4)
        val peopleIdentity = PeerIdentity.nostr(pubkey)
        val chatIdentity = peerIdentityForMessage(
            BitchatMessage(
                sender = "alice#1234",
                content = "hello",
                timestamp = Date(0),
                senderPeerID = "nostr:${pubkey.take(8)}",
                senderNostrPubkey = pubkey,
            )
        )

        assertEquals(peopleIdentity, chatIdentity)
        assertEquals(
            colorForPeer(peopleIdentity, palette),
            colorForPeer(chatIdentity, palette)
        )
    }

    @Test
    fun `mesh chat and people sheet resolve the same peer identity`() {
        val peerID = "ABCDEF0123456789"
        val peopleIdentity = PeerIdentity.mesh(peerID)
        val chatIdentity = peerIdentityForMessage(
            BitchatMessage(
                sender = "alice#1234",
                content = "hello",
                timestamp = Date(0),
                senderPeerID = peerID,
            )
        )

        assertEquals(peopleIdentity, chatIdentity)
    }

    @Test
    fun `full Nostr identity wins over a truncated routing alias`() {
        val pubkey = "0123456789ABCDEF".repeat(4)
        val identity = peerIdentityForMessage(
            BitchatMessage(
                sender = "alice",
                content = "hello",
                timestamp = Date(0),
                senderPeerID = "nostr_${pubkey.take(16)}",
                senderNostrPubkey = pubkey,
            )
        )

        assertEquals(PeerIdentity.nostr(pubkey), identity)
    }

    @Test
    fun `rendered body isolates mention suffix and leaves url punctuation outside`() {
        val body = formatTextMessageBody(
            message = message("hi @alice#abcd (https://example.invalid)."),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )

        assertTrue(body.text.contains("\u2066@alice#abcd\u2069"))
        assertTrue(body.text.contains("(\u2066https://example.invalid\u2069)."))
        assertFalse(body.text.contains("\u2066https://example.invalid)\u2069"))
        val url = body.getStringAnnotations("url_click", 0, body.length).single()
        assertEquals("https://example.invalid", url.item)
        assertEquals("https://example.invalid", body.text.substring(url.start, url.end))

        val underlinedSpans = body.spanStyles.filter { it.item.textDecoration == TextDecoration.Underline }
        assertEquals(1, underlinedSpans.size)
        val underlinedText = body.text.substring(underlinedSpans.single().start, underlinedSpans.single().end)
        assertFalse("closing paren must not be styled as link", underlinedText.contains(")"))
        assertFalse("trailing period must not be styled as link", underlinedText.endsWith("."))

        val closingParenIndex = body.text.indexOf(')')
        val closingParenStyles = body.spanStyles.filter {
            it.start <= closingParenIndex && closingParenIndex < it.end
        }
        assertTrue(closingParenStyles.all { it.item.color == colorScheme.onSurface && it.item.textDecoration == null })
    }

    @Test
    fun `rendered body preserves balanced parentheses in urls while trimming outer wrappers`() {
        val wikiUrl = "https://en.wikipedia.org/wiki/Kotlin_(programming_language)"
        val bareBody = formatTextMessageBody(
            message = message("see $wikiUrl"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )
        assertTrue(bareBody.text.contains("\u2066$wikiUrl\u2069"))
        val bareClick = bareBody.getStringAnnotations("url_click", 0, bareBody.length).single()
        assertEquals(wikiUrl, bareClick.item)

        val wrappedBody = formatTextMessageBody(
            message = message("see ($wikiUrl)."),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )
        assertTrue(wrappedBody.text.contains("(\u2066$wikiUrl\u2069)."))
        val wrappedClick = wrappedBody.getStringAnnotations("url_click", 0, wrappedBody.length).single()
        assertEquals(wikiUrl, wrappedClick.item)
        assertEquals(wikiUrl, wrappedBody.text.substring(wrappedClick.start, wrappedClick.end))

        val outerParenIndex = wrappedBody.text.lastIndexOf(')')
        assertTrue(
            wrappedBody.spanStyles
                .filter { it.start <= outerParenIndex && outerParenIndex < it.end }
                .all { it.item.textDecoration == null && it.item.color == colorScheme.onSurface }
        )
    }

    @Test
    fun `rendered body ignores email domains but highlights mentions after period or hyphen`() {
        val emailBody = formatTextMessageBody(
            message = message("reach user@example.invalid or first.last@example.invalid"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )
        assertTrue(mentionChipSpans(emailBody).isEmpty())

        val punctuationBody = formatTextMessageBody(
            message = message("hello.@alice and hey-@carol"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )
        val chips = mentionChipSpans(punctuationBody).map {
            punctuationBody.text.substring(it.start, it.end)
        }
        assertEquals(listOf("@alice", "@carol"), chips)
        assertTrue(punctuationBody.text.contains("hello.\u2066@alice\u2069"))
        assertTrue(punctuationBody.text.contains("hey-\u2066@carol\u2069"))
    }

    @Test
    fun `rendered body isolates ltr mentions geohashes and urls inside rtl arabic text`() {
        val body = formatTextMessageBody(
            message = message("مرحبا @alice#abcd في #9q8yy https://bitchat.free"),
            currentUserNickname = "bob",
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
        )

        assertTrue(body.text.contains("\u2066@alice#abcd\u2069"))
        assertTrue(body.text.contains("\u2066#9q8yy\u2069"))
        assertTrue(body.text.contains("\u2066https://bitchat.free\u2069"))
        assertEquals("9q8yy", body.getStringAnnotations("geohash_click", 0, body.length).single().item)
        assertEquals("https://bitchat.free", body.getStringAnnotations("url_click", 0, body.length).single().item)
    }

    private fun rgbToHsv(r: Float, g: Float, b: Float, out: FloatArray) {
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val delta = max - min
        out[0] = when {
            delta == 0f -> 0f
            max == r -> (60f * (((g - b) / delta) % 6f) + 360f) % 360f
            max == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        out[1] = if (max == 0f) 0f else delta / max
        out[2] = max
    }
}
