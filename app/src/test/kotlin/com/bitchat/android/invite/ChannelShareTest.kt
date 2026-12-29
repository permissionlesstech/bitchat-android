package com.bitchat.android.invite

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class ChannelShareTest {

    @Test
    fun `payload includes geohash deep link and both official store URLs without BiDi corruption`() {
        val text = ChannelShare.payload(forGeohash = "U4PRU")
        assertTrue(text.contains("#u4pru"))
        assertTrue(text.contains("bitchat://geohash/u4pru"))
        assertTrue(text.contains(ChannelShare.APP_STORE_URL))
        assertTrue(text.contains(ChannelShare.PLAY_STORE_URL))
        assertFalse(text.lowercase().contains("i'm in"))

        val rtlFormat =
            "انضم إلى قناة #%1\$s على bitchat: bitchat://geohash/%1\$s — حمّله من %2\$s / %3\$s ثم اكتب #%1\$s."
        val rtlText = ChannelShare.payload(forGeohash = "u4pru", format = rtlFormat)
        assertFalse(rtlText.contains('\u2068'))
        assertFalse(rtlText.contains('\u2069'))
        assertTrue(rtlText.contains("bitchat://geohash/u4pru"))
        assertTrue(rtlText.contains(ChannelShare.APP_STORE_URL))
        assertTrue(rtlText.contains(ChannelShare.PLAY_STORE_URL))
    }

    @Test
    fun `every locale keeps channel and friend invite links intact without BiDi corruption`() {
        val resources = listOf(File("src/main/res"), File("app/src/main/res")).first(File::isDirectory)
        val stringFiles = resources.listFiles().orEmpty()
            .filter { (it.name == "values" || it.name.startsWith("values-")) && File(it, "strings.xml").isFile }
            .sortedBy { it.name }
        assertTrue(stringFiles.size >= 35)

        val goldenInviteUrl =
            "https://bitchat.free/invite#v=1&n=alice%20%26%20bob&k=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA&s=5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA&p=npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv&b=brS-4XuVdXA0yxhqXyZg__15Sj6NQPfrj8TOU2vfOHR8tBTF6StqyyOXgk-FqddZmfYMuWBf3eXYv77nmQ2IhA&e=qqUxc1hcLEciYiIjRXkFn4_qLPs8TIL2Oa2en6kp4LM5DlVbcSWO4cmECtRvg9AlV1lTZ8M4q81PfVSgz2BRCQ"
        val goldenInvite = requireNotNull(FriendInvite.parse(goldenInviteUrl))
        val goldenGroupInvite = requireNotNull(GroupInvite.parse("https://bitchat.free/crew#${GroupInviteTest.TRIP}"))
        val bidiIsolates = charArrayOf('\u2066', '\u2067', '\u2068', '\u2069')

        for (dir in stringFiles) {
            val map = parseStringsXml(File(dir, "strings.xml"))
            val channelFormat = requireNotNull(map["channel_share_payload"]) { "${dir.name} missing channel_share_payload" }
                .replace("\\n", "\n")
                .replace("\\'", "'")
                .replace("\\\"", "\"")
            val channelText = ChannelShare.payload("u4pru", channelFormat)
            assertTrue("${dir.name}: deep link missing in $channelText", channelText.contains("bitchat://geohash/u4pru"))
            assertTrue("${dir.name}: App Store link missing", channelText.contains(ChannelShare.APP_STORE_URL))
            assertTrue("${dir.name}: Play Store link missing", channelText.contains(ChannelShare.PLAY_STORE_URL))
            assertTrue("${dir.name}: #u4pru not standalone in $channelText", allHashtagsStandalone("#u4pru", channelText))
            assertFalse("${dir.name}: unexpected BiDi isolate in channel share", channelText.any { it in bidiIsolates })

            val inviteFormat = requireNotNull(map["friend_invite_share_payload"]) { "${dir.name} missing friend_invite_share_payload" }
                .replace("\\n", "\n")
                .replace("\\'", "'")
                .replace("\\\"", "\"")
            val inviteText = FriendInvite.sharePayloadText(
                nickname = goldenInvite.nickname,
                link = goldenInviteUrl,
                format = inviteFormat
            )
            assertTrue("${dir.name}: invite URL missing", inviteText.contains(goldenInviteUrl))
            assertTrue("${dir.name}: App Store link missing", inviteText.contains(ChannelShare.APP_STORE_URL))
            assertTrue("${dir.name}: Play Store link missing", inviteText.contains(ChannelShare.PLAY_STORE_URL))
            assertFalse("${dir.name}: unexpected BiDi isolate in friend invite", inviteText.any { it in bidiIsolates })
            assertEquals("${dir.name}: invite failed to round-trip", goldenInvite, FriendInvite.parse(inviteText))

            val groupFormat = requireNotNull(map["group_invite_share_payload"]) { "${dir.name} missing group_invite_share_payload" }
                .replace("\\n", "\n")
                .replace("\\'", "'")
            val groupText = goldenGroupInvite.sharePayloadText(groupFormat)
            assertTrue("${dir.name}: group link missing", groupText.contains(goldenGroupInvite.universalUrl()))
            assertTrue("${dir.name}: Play Store link missing", groupText.contains(ChannelShare.PLAY_STORE_URL))
            assertEquals("${dir.name}: group link lost", "Weekend Trip", GroupInvite.parse(groupText)?.groupName)
        }
    }

    private fun parseStringsXml(file: File): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        val nodes = root.childNodes
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
            .filter { it.tagName == "string" }
            .associate { it.getAttribute("name") to it.textContent }
    }

    private fun allHashtagsStandalone(hashtag: String, content: String): Boolean {
        var idx = content.indexOf(hashtag)
        if (idx < 0) return false
        while (idx >= 0) {
            if (idx > 0 && !content[idx - 1].isWhitespace()) return false
            idx = content.indexOf(hashtag, idx + hashtag.length)
        }
        return true
    }

    @Test
    fun `precision warning starts at neighborhood length six`() {
        assertFalse(ChannelShare.shouldWarn("u4pru"))
        assertTrue(ChannelShare.shouldWarn("u4pruy"))
        assertTrue(ChannelShare.shouldWarn("u4pruyzd"))
    }

    @Test
    fun `parses valid geohash deep links and rejects malformed ones`() {
        assertEquals("u4pru", ChannelShare.parseGeohashDeepLink("bitchat://geohash/u4pru"))
        assertEquals("u4pru", ChannelShare.parseGeohashDeepLink("BITCHAT://GEOHASH/U4PRU/"))
        assertNull(ChannelShare.parseGeohashDeepLink("https://bitchat.free/geohash/u4pru"))
        assertNull(ChannelShare.parseGeohashDeepLink("bitchat://invite?v=1"))
        assertNull(ChannelShare.parseGeohashDeepLink("bitchat://geohash/"))
        assertNull(ChannelShare.parseGeohashDeepLink("bitchat://geohash/u4pru/extra"))
        // 'a', 'i', 'l', 'o' are excluded from the standard base32 geohash alphabet.
        assertNull(ChannelShare.parseGeohashDeepLink("bitchat://geohash/invalid"))
    }
}
