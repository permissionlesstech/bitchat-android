package com.bitchat.android.miniapps

import com.bitchat.android.groups.GroupEnvironment
import com.bitchat.android.miniapps.MiniAppCoordinator.Companion.directConversation
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page's side of the conversation, as raw JSON. */
class MiniAppBridgeTest {
    private val me = "a1".repeat(32)
    private val peer = "b2".repeat(32)
    private val conversation = directConversation(peer)
    private val invite = requireNotNull(MiniAppPackage.ofHtml("<!doctype html><title>Test</title>".toByteArray())).invite(ByteArray(16))
    private var isBackHeld = false
    private var nowMs = 1_700_000_000_000L
    private val sent = mutableListOf<MiniAppFrame>()
    private val answers = mutableListOf<JsonObject>()
    private val haptics = mutableListOf<String>()

    private val environment = object : MiniAppEnvironment {
        override val nowMs: Long get() = this@MiniAppBridgeTest.nowMs
        override fun myFingerprint() = me
        override fun people(conversationID: String) = listOf(MiniAppPerson(me, "maya"), MiniAppPerson(peer, "noah"))
        override fun send(conversationID: String, frame: ByteArray, onlyTo: String?, live: Boolean, everyWay: Boolean): Boolean {
            sent += requireNotNull(MiniAppFrame.decode(frame))
            return true
        }

        override fun isNearby(fingerprint: String) = true
        override fun schedule(delayMs: Long, action: () -> Unit) = GroupEnvironment.Cancellable { }
        override fun app(hashHex: String): ByteArray? = null
    }
    private val coordinator = MiniAppCoordinator(environment, MemoryFiles()) { _, _ -> }
    private val hostID = MiniAppPlayers.id(invite.sessionID, me)
    private val bridge = MiniAppBridge(
        coordinator, conversation, hostID, isGroup = false,
        surroundings = MiniAppSurroundings("en", isDark = false, colors = mapOf("page" to "#fff")),
        nowMs = { nowMs }, onPlayers = {}, onHoldBack = { isBackHeld = it }, haptic = haptics::add
    ) { answers += JsonParser.parseString(it).asJsonObject }.also { assertTrue(it.open(invite)) }

    private fun call(name: String, json: String? = null, id: Int = 1): JsonObject? {
        answers.clear()
        bridge.onPageMessage(JsonObject().apply {
            addProperty("id", id)
            addProperty("call", name)
            json?.let { addProperty("json", it) }
        }.toString())
        return answers.firstOrNull { it.has("reply") }
    }

    private fun error(answer: JsonObject?) = answer?.get("error")?.asString

    @Test
    fun `an app learns who is there when it starts`() {
        val value = requireNotNull(call("start")).getAsJsonObject("value")
        assertEquals(hostID, value.get("me").asString)
        assertEquals(hostID, value.get("host").asString)
        assertEquals("direct", value.get("kind").asString)
        assertEquals(listOf("maya", "noah"), value.getAsJsonArray("players").map { it.asJsonObject.get("name").asString }.sorted())
        assertEquals("", value.get("saved").asString)
    }

    @Test
    fun `an app cannot see a fingerprint`() {
        val text = call("start").toString()
        assertTrue(me !in text && peer !in text && me.take(16) !in text && peer.take(16) !in text)
    }

    @Test
    fun `nothing is sent before the start`() {
        assertEquals("call start() first", error(call("send", "1")))
        assertTrue(sent.none { it.body is MiniAppFrame.Body.Data })
    }

    @Test
    fun `what an app sends goes out and comes back to it`() {
        call("start")
        val answer = call("send", """{"t":"move"}""")
        assertNull(error(answer))
        val message = answers.first { it.has("event") }.getAsJsonArray("messages").single().asJsonObject
        assertEquals("""{"t":"move"}""", message.get("json").asString)
        assertEquals(hostID, message.get("from").asString)
        assertTrue(sent.any { it.body is MiniAppFrame.Body.Data })
    }

    @Test
    fun `an app that sends too much is slowed down`() {
        call("start")
        assertEquals(30, (1..100).count { error(call("send", "1")) == null })
        assertEquals("too fast", error(call("send", "1")))
        nowMs += 1_000
        assertEquals(8, (1..100).count { error(call("send", "1")) == null })
    }

    @Test
    fun `a message has a largest size in bytes`() {
        call("start")
        assertNull(error(call("send", "\"" + "x".repeat(MiniAppFrame.MAX_PAYLOAD_BYTES - 2) + "\"")))
        assertEquals("longer than 4096 bytes", error(call("send", "\"" + "é".repeat(2_048) + "\"")))
        assertEquals("not a JSON value", error(call("send")))
    }

    @Test
    fun `what an app saves is there when it starts again, and nobody gets it`() {
        call("start")
        sent.clear()
        assertNull(error(call("save", """{"ships":[1]}""")))
        assertEquals("""{"ships":[1]}""", requireNotNull(call("start")).getAsJsonObject("value").get("saved").asString)
        assertTrue(sent.none { it.body is MiniAppFrame.Body.Data || it.body is MiniAppFrame.Body.Live })
    }

    private fun hear(number: Int, json: String) = coordinator.onFrame(
        conversation, peer,
        MiniAppFrame(invite.sessionID, MiniAppFrame.Body.Data(listOf(MiniAppEntry(number, number, json.toByteArray())))).encode()
    )

    private fun heard() = answers.filter { it.get("event")?.asString == "messages" }
        .flatMap { it.getAsJsonArray("messages") }.map { it.asJsonObject.get("json").asString }

    @Test
    fun `an app that leaves the screen is gone for the others and catches up when it returns`() {
        call("start")
        hear(1, "1")
        assertEquals(listOf("1"), heard())
        sent.clear()
        bridge.pause()
        assertTrue(sent.any { it.body == MiniAppFrame.Body.Gone })
        assertEquals("not on screen", error(call("send", "2")))
        hear(2, "2")
        assertEquals(emptyList<String>(), heard())
        sent.clear()
        assertTrue(bridge.resume())
        assertTrue(sent.any { it.body is MiniAppFrame.Body.Here })
        assertEquals("only what it has not got", listOf("2"), heard())
        assertNull(error(call("send", "3")))
    }

    @Test
    fun `an app that starts while off screen gets everything once it is back`() {
        call("start")
        call("save", "7")
        bridge.pause()
        assertNull(call("start", id = 9))
        answers.clear()
        bridge.resume()
        val value = answers.single { it.get("reply")?.asInt == 9 }.getAsJsonObject("value")
        assertEquals("7", value.get("saved").asString)
        assertEquals(2, value.getAsJsonArray("players").size())
    }

    @Test
    fun `an app hears about the sound switch and about nothing else then`() {
        val value = requireNotNull(call("start")).getAsJsonObject("value")
        assertTrue(value.get("sound").asBoolean)
        answers.clear()
        val quiet = MiniAppSurroundings("en", isDark = false, colors = mapOf("page" to "#fff"), hasSound = false)
        bridge.onSurroundingsChanged(quiet)
        bridge.onSurroundingsChanged(quiet)
        assertEquals(listOf("sound"), answers.map { it.get("event").asString })
        assertFalse(answers.single().get("sound").asBoolean)
    }

    @Test
    fun `a page that asks for it gets one Back`() {
        call("start")
        bridge.onPageMessage("""{"id":0,"call":"back","held":true}""")
        assertTrue(isBackHeld)
        answers.clear()
        bridge.goBack()
        assertEquals(listOf("back"), answers.map { it.get("event").asString })
        assertFalse(isBackHeld)
        bridge.onPageMessage("""{"id":0,"call":"back","held":[]}""")
        assertFalse(isBackHeld)
    }

    @Test
    fun `nonsense from the page is ignored`() {
        call("start")
        answers.clear()
        listOf("", "null", "[]", "{", "{}", """{"id":"x","call":"send"}""", """{"id":1}""", """{"id":1,"call":"format"}""",
            """{"id":1,"call":["send"]}""", "x".repeat(200_000)).forEach(bridge::onPageMessage)
        assertTrue(answers.isEmpty())
        repeat(50) { bridge.onPageMessage("""{"id":0,"call":"haptic","kind":"tap"}""") }
        assertEquals(5, haptics.size)
    }
}
