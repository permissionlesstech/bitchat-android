package com.bitchat.android.miniapps

import com.bitchat.android.miniapps.MiniAppFrame.Body
import com.bitchat.android.model.MiniAppInvite
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bytes of `docs/MINI_APPS_V1.md`. Another client must produce the same ones. */
class MiniAppProtocolTest {
    private val session = ByteArray(16) { it.toByte() }
    private val html = "<!doctype html><title>Dice</title><meta name=\"bitchat-icon\" content=\"\uD83C\uDFB2\">".toByteArray()
    private val app = MiniAppPackage.ofHtml(html)!!
    private val alice = "0102030405060708"
    private val bob = "1112131415161718"

    @Test
    fun `an invite has the documented bytes and fits a private message`() {
        val text = app.invite(session).encode()
        assertEquals(INVITE, text)
        val invite = MiniAppInvite.parse(text)!!
        assertEquals("Dice", invite.name)
        assertEquals("\uD83C\uDFB2", invite.icon)
        assertEquals(html.size, invite.sizeBytes)
        assertEquals(app.hashHex, invite.appHex)
        assertTrue(invite.isSupported)

        val longest = MiniAppInvite(session, app.hash, 1, 1000, 0, "x".repeat(64), "y".repeat(32)).encode()
        assertTrue(longest.toByteArray().size <= 255)
    }

    @Test
    fun `a frame in a private chat has a payload type of its own`() {
        val payload = NoisePayload(NoisePayloadType.MINI_APP, byteArrayOf(1, 2)).encode()
        assertArrayEquals(byteArrayOf(0x40, 1, 2), payload)
        assertEquals(NoisePayloadType.MINI_APP, NoisePayload.decode(payload)!!.type)
        // Cashu payments use these.
        (0x30..0x34).forEach { assertNotEquals(NoisePayloadType.MINI_APP, NoisePayloadType.fromValue(it.toUByte())) }
    }

    @Test
    fun `an invite skips fields it does not know and is refused if anything is wrong`() {
        val text = app.invite(session).encode()
        fun withBytes(change: (ByteArray) -> ByteArray): String {
            val data = java.util.Base64.getUrlDecoder().decode(text.removePrefix("[bitchat-app:v1:").removeSuffix("]"))
            return "[bitchat-app:v1:" +
                java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(change(data)) + "]"
        }
        assertEquals("Dice", MiniAppInvite.parse(withBytes { it + byteArrayOf(0x7f, 1, 9) })!!.name)
        assertNull("truncated field", MiniAppInvite.parse(withBytes { it + byteArrayOf(0x7f, 2, 9) }))
        assertNull("too short", MiniAppInvite.parse(withBytes { it.copyOf(53) }))
        assertNull("no name", MiniAppInvite.parse(withBytes { it.copyOf(54) }))
        assertNull("too large", MiniAppInvite.parse(withBytes { data -> data.also { it[49] = 1 } }))
        assertNull("text around it", MiniAppInvite.parse("look: $text"))
        assertNull("next version", MiniAppInvite.parse(text.replace(":v1:", ":v2:")))
    }

    @Test
    fun `a name cannot hide or turn around the text next to it`() {
        val sneaky = MiniAppInvite(session, app.hash, 1, 10, 0, "Dice\u202Egnp\n\u200Bx", "").encode()
        assertEquals("Dicegnp x", MiniAppInvite.parse(sneaky)!!.name)
    }

    @Test
    fun `every frame has the documented bytes`() {
        val hash = ByteArray(32) { 0xaa.toByte() }
        val frames = mapOf(
            "0101000102030405060708090a0b0c0d0e0f01" to Body.Here(wantsAnswer = true),
            "0102000102030405060708090a0b0c0d0e0f" to Body.Gone,
            "0103000102030405060708090a0b0c0d0e0f" + "0000000100000005" + "00077b2261223a317d" to
                Body.Data(listOf(MiniAppEntry(1, 5, "{\"a\":1}".toByteArray()))),
            "0104000102030405060708090a0b0c0d0e0f" + "5b312c325d" to Body.Live("[1,2]".toByteArray()),
            "0105000102030405060708090a0b0c0d0e0f" + "0102030405060708" + "00000003" + "1112131415161718" + "00000001" to
                Body.Sync(linkedMapOf(alice to 3, bob to 1)),
            "0106000102030405060708090a0b0c0d0e0f" + "0102030405060708" + "aa".repeat(32) + "00000002" to
                Body.Get(alice, hash, listOf(0, 2)),
            "0107000102030405060708090a0b0c0d0e0f" + "aa".repeat(32) + "0002" + "00686921" to
                Body.Chunk(hash, 2, byteArrayOf(0) + "hi!".toByteArray())
        )
        frames.forEach { (hex, body) ->
            assertEquals(hex, MiniAppFrame(session, body).encode().hexEncodedString())
            val decoded = MiniAppFrame.decode(hex.dataFromHexString()!!)!!
            assertEquals(body::class, decoded.body::class)
            assertEquals(hex, decoded.encode().hexEncodedString())
        }
    }

    @Test
    fun `a frame that is malformed or from the future is dropped`() {
        val head = "000102030405060708090a0b0c0d0e0f"
        listOf(
            "0201${head}01" to "version",
            "0109$head" to "kind",
            "0101$head" to "no flags",
            "0101${head}0100" to "more than the flags",
            "0102${head}00" to "a farewell with more to say",
            "0103$head" to "no entries",
            "0103${head}000000010000000500087b2261223a317d" to "entry cut short",
            "0103${head}000000000000000500077b2261223a317d" to "number zero",
            "0103${head}000000010000000000077b2261223a317d" to "clock zero",
            "0103${head}00000001000000050001ff" to "not UTF-8",
            "0104$head" to "empty",
            "0105${head}010203040506070800000003" + "010203040506070800000004" to "author twice",
            "0105${head}0102030405060708000000" to "author cut short",
            "0106${head}0102030405060708" + "aa".repeat(32) + "00" to "half an index"
        ).forEach { (hex, why) -> assertNull(why, MiniAppFrame.decode(hex.dataFromHexString()!!)) }
        assertNull(MiniAppFrame.decode(ByteArray(MiniAppFrame.MAX_FRAME_BYTES + 1).also { it[0] = 1; it[1] = 7 }))
    }

    @Test
    fun `a player ID is bound to the session`() {
        val fingerprint = "ab".repeat(32)
        assertEquals("55b0c13df06aa255", MiniAppPlayers.id(session, fingerprint))
        assertTrue(MiniAppPlayers.id(ByteArray(16), fingerprint) != MiniAppPlayers.id(session, fingerprint))
    }

    @Test
    fun `an app says about itself what its head says`() {
        val page = """
            <!doctype html><html><head><title> Sea &amp; Sun </title>
            <meta name="description" content="Two players.">
            <meta content='2' name='bitchat-players'></head></html>
        """.trimIndent()
        val manifest = MiniAppPackage.ofHtml(page.toByteArray())!!.manifest
        assertEquals(MiniAppManifest("Sea & Sun", "", "Two players.", 2, minPlayers = 2), manifest)
        assertNull("no HTML", MiniAppPackage.ofHtml("hello".toByteArray()))
        assertNull("no name", MiniAppPackage.ofHtml("<html></html>".toByteArray()))
        assertNotNull(MiniAppPackage.ofHtml("<html></html>".toByteArray(), "page.html"))
        assertNull("too large", MiniAppPackage.ofHtml(html + ByteArray(MiniAppInvite.MAX_SIZE_BYTES) { 32 }))
    }

    @Test
    fun `an app says how many it takes`() {
        fun players(content: String) = MiniAppPackage.ofHtml("<!doctype html><title>A</title><meta name=\"bitchat-players\" content=\"$content\">".toByteArray())!!
            .manifest.let { it.minPlayers to it.maxPlayers }
        assertEquals(2 to 2, players("2"))
        assertEquals(3 to 8, players("3-8"))
        assertEquals("any number", 1 to 0, players("many"))
        assertEquals("no more than a byte holds", 2 to 255, players("2 - 900"))
    }

    @Test
    fun `slices put the content together again and never grow beyond their size`() {
        val random = java.util.Random(7)
        val content = ByteArray(30_000) { if (it < 15_000) 'a'.code.toByte() else random.nextInt().toByte() }
        assertEquals(3, MiniAppChunks.count(content.size))
        val slices = (0..2).map { index ->
            val data = MiniAppChunks.encode(content, index)!!
            assertNull(MiniAppChunks.decode(data, MiniAppChunks.sliceSize(content.size, index) - 1))
            MiniAppChunks.decode(data, MiniAppChunks.sliceSize(content.size, index))!!
        }
        assertArrayEquals(content, slices.reduce(ByteArray::plus))
        assertTrue("text shrinks", MiniAppChunks.encode(content, 0)!!.size < 200)
        assertNull(MiniAppChunks.encode(content, 3))
        assertNull(MiniAppChunks.decode(byteArrayOf(2, 1, 1), 2))
    }

    private companion object {
        const val INVITE = 
            "[bitchat-app:v1:AAECAwQFBgcICQoLDA0OD38_DUW4l0RiO2XAWt-vmROx8ocd5D6Lx3zhGAyqHtoVAQAAAEsAAQREaWNlAgTwn46y]"
    }
}
