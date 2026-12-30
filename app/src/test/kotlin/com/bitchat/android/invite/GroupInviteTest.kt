package com.bitchat.android.invite

import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.nostr.protocol.NostrIdentity
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The links in [CAMP] and [TRIP] were made by the code of iOS, from made-up keys. */
class GroupInviteTest {

    @Test
    fun `reads a link made by iOS`() {
        val invite = requireNotNull(GroupInvite.parse(LINK + "#" + CAMP))

        assertEquals((0xA0..0xAF).map(Int::toByte), invite.groupID.toList())
        assertEquals("Camp A+B & #1 🏕️", invite.groupName)
        assertTrue(invite.isCrewModeEnabled)
        assertEquals("alice + co", invite.nickname)
        assertEquals((1..32).map(Int::toByte), invite.noisePublicKey.toList())
        assertEquals("npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv", invite.nostrNpub)
        assertTrue(invite.hasVerifiedEd25519Binding)

        val withoutCrewMode = requireNotNull(GroupInvite.parse(LINK + "#" + TRIP))
        assertEquals("Weekend Trip", withoutCrewMode.groupName)
        assertFalse(withoutCrewMode.isCrewModeEnabled)
    }

    @Test
    fun `reads every form of the link, also inside a message`() {
        for (text in listOf(
            "$LINK#$CAMP", "$LINK?$CAMP", "https://www.bitchat.free/crew/#$CAMP", "bitchat://crew?$CAMP",
            "bitchat://crew/?$CAMP", "Join us:\n$LINK#$CAMP\n\nsee you", "($LINK#$TRIP)."
        )) {
            assertNotNull(text, GroupInvite.parse(text))
            assertTrue(text, InviteLink.parse(text) is GroupInvite)
            assertNull(text, FriendInvite.parse(text))
        }
    }

    @Test
    fun `refuses other addresses`() {
        for (text in listOf(
            "http://bitchat.free/crew#$CAMP", "https://bitchat.example/crew#$CAMP",
            "https://bitchat.free/invite#$CAMP", "https://bitchat.free/crews#$CAMP", "bitchat://invite?$CAMP",
            LINK, "$LINK#", ""
        )) assertNull(text, GroupInvite.parse(text))
    }

    @Test
    fun `refuses a link in which anything that is signed has changed`() {
        fun assertRefused(parameter: String, value: String) {
            val changed = CAMP.replace(Regex("(^|&)$parameter=[^&]*"), "$1$parameter=$value")
            assertFalse(changed == CAMP)
            assertNull(parameter, GroupInvite.parse("$LINK#$changed"))
        }
        val otherKey = Base64UrlCoding.encode(ByteArray(32) { 7 })
        assertRefused("v", "2")
        assertRefused("g", Base64UrlCoding.encode(ByteArray(16)))
        assertRefused("gn", "Other")
        assertRefused("gn", "")
        assertRefused("c", "0")
        assertRefused("k", otherKey)
        assertRefused("s", otherKey)
        assertRefused("p", requireNotNull(ContactIdentityResolver.npubFromHex("11".repeat(32))))
        assertRefused("t", Base64UrlCoding.encode(ByteArray(8)))
        assertRefused("t", Base64UrlCoding.encode(ByteArray(7)))
        assertRefused("b", Base64UrlCoding.encode(ByteArray(64)))
        assertRefused("e", Base64UrlCoding.encode(ByteArray(64)))
        assertRefused("e", "")
        for (required in listOf("v", "g", "gn", "n", "k", "s", "p", "t", "b")) {
            val without = CAMP.split('&').filterNot { it.startsWith("$required=") }.joinToString("&")
            assertNull("without $required", GroupInvite.parse("$LINK#$without"))
        }
    }

    @Test
    fun `a link without the second signature says so`() {
        val invite = requireNotNull(GroupInvite.parse("$LINK#" + CAMP.substringBefore("&e=")))
        assertFalse(invite.hasVerifiedEd25519Binding)
    }

    @Test
    fun `makes links that survive the round trip`() {
        val group = group("Bike & Coffee + Cake #7 🚲")
        val invite = requireNotNull(invite(group))

        for (link in listOf(
            invite.universalUrl(), invite.universalUrl(useFragment = false), invite.customSchemeUrl,
            invite.sharePayloadText("Join “%1\$s”:\n%2\$s\n\nGet bitchat: %3\$s / %4\$s")
        )) {
            val parsed = requireNotNull(GroupInvite.parse(link))
            assertEquals(group.name, parsed.groupName)
            assertEquals(group.peerID, parsed.groupConversationID)
            assertEquals("alice + co", parsed.nickname)
            assertTrue(parsed.hasVerifiedEd25519Binding)
        }
        assertTrue(invite.universalUrl().startsWith("https://bitchat.free/crew#v=1&g="))
        assertTrue(invite.customSchemeUrl.startsWith("bitchat://crew?v=1&g="))
    }

    @Test
    fun `two invites to a group differ`() {
        val group = group("Trip")
        assertFalse(invite(group)?.universalUrl() == invite(group)?.universalUrl())
    }

    @Test
    fun `makes no link that is signed with another key`() {
        assertNull(invite(group("Trip"), signer = Ed25519PrivateKeyParameters(ByteArray(32) { 9 }, 0)))
    }

    private val signingKey = Ed25519PrivateKeyParameters(ByteArray(32) { (it + 0x21).toByte() }, 0)

    private fun invite(group: BitchatGroup, signer: Ed25519PrivateKeyParameters = signingKey) =
        GroupInvite.makeSigned(
            group = group,
            nickname = "alice + co",
            noisePublicKey = ByteArray(32) { (it + 1).toByte() },
            signingPublicKey = signingKey.generatePublicKey().encoded,
            nostrIdentity = NostrIdentity.generate(),
            signWithEd25519 = { digest ->
                Ed25519Signer().run {
                    init(true, signer)
                    update(digest, 0, digest.size)
                    generateSignature()
                }
            }
        )

    private fun group(name: String) = BitchatGroup(
        groupID = ByteArray(16) { (it + 0xA0).toByte() },
        name = name,
        epoch = 1,
        members = emptyList(),
        creatorFingerprint = "aa".repeat(32)
    )

    companion object {
        private const val LINK = "https://bitchat.free/crew"
        private const val CAMP =
            "v=1&g=oKGio6SlpqeoqaqrrK2urw&gn=Camp%20A+B%20%26%20%231%20%F0%9F%8F%95%EF%B8%8F&c=1&n=alice%20+%20co" +
                "&k=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA&s=5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA&p=npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv&t=8PHy8_T19vc" +
                "&b=6ipZpjKg8VEylIY3igS4ZRvFQT6eIIBgkoiQqj3UBXYQwFRVMpS32a1EqmwjeYDU5U-H0K-5gNH84eXeQMknaw" +
                "&e=cY6hpsfBP9VX4kP_IsnaIL8AmO9_Q1i7jAfzpQUSJusXJT5ZNjVvr7VkAfk4usRUFdhcaI-fXeEKAN6894d2Aw"
        const val TRIP =
            "v=1&g=oKGio6SlpqeoqaqrrK2urw&gn=Weekend%20Trip&c=0&n=alice" +
                "&k=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA&s=5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA&p=npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv&t=8PHy8_T19vc" +
                "&b=Rcvv4yKFBDFrVbMjDE4n_Tq1SAQ-fx2HgZ25wDTzB5eFls2CadeULDm9TscH7qVuYfJwpCzH-Z0WC1ygYyRW4g" +
                "&e=6lkFyU7zJ5F-1eLOdL8vBg_GYpvXfwq9tdYJtLGsgO1coFNxogtCAd2WX6q_fJFF2qJZPBzjdIZWaJ-KxVZtBA"
    }
}
