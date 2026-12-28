package com.bitchat.android.miniapps

import com.bitchat.android.groups.GroupEnvironment
import com.bitchat.android.miniapps.MiniAppCoordinator.Companion.directConversation
import com.bitchat.android.miniapps.MiniAppCoordinator.Companion.sessionKey
import com.bitchat.android.model.MiniAppInvite
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole conversations between simulated phones, on links that lose things. */
class MiniAppCoordinatorTest {
    private val air = Air()
    private val alice = air.phone("a1")
    private val bob = air.phone("b2")
    private val carol = air.phone("c3")
    private val app = MiniAppPackage.ofHtml(
        ("<!doctype html><title>Test</title>" + (0 until 9000).joinToString { "$it" }).toByteArray()
    )!!
    private val invite = app.invite(ByteArray(16) { 7 })

    private fun share(from: Phone, conversation: String) {
        from.apps[app.hashHex] = app.content
        from.coordinator.share(conversation, invite)
    }

    // Private chats

    @Test
    fun `messages of a private chat reach the other app once and in order`() {
        share(alice, alice.chatWith(bob))
        alice.open(bob)
        bob.open(alice)
        air.settle()
        listOf("1", "2", "3").forEach(alice::say)
        air.settle()
        bob.say("4")
        air.settle()
        assertEquals(listOf("1", "2", "3", "4"), bob.seen)
        assertEquals(listOf("1", "2", "3", "4"), alice.seen)
    }

    @Test
    fun `a lost message is sent again until it arrives`() {
        alice.open(bob)
        bob.open(alice)
        air.settle()
        air.loses = { true }
        alice.say("move")
        air.advance(1_000)
        air.loses = { false }
        assertEquals(emptyList<String>(), bob.seen)
        air.settle()
        assertEquals(listOf("move"), bob.seen)
        val sent = air.sent
        air.advance(10 * 60_000)
        assertTrue("goes quiet once confirmed, apart from the heartbeat", air.sent - sent < 2 * 10 * 60 / 15 + 5)
    }

    @Test
    fun `a move made while the other app is closed is there when it opens`() {
        alice.open(bob)
        alice.say("e4")
        air.settle()
        assertTrue(bob.states.getValue(sessionKey(bob.chatWith(alice), invite.sessionHex)).hasNews)
        bob.open(alice)
        assertEquals(listOf("e4"), bob.history())
        assertFalse(bob.states.getValue(sessionKey(bob.chatWith(alice), invite.sessionHex)).hasNews)
    }

    @Test
    fun `sessions survive a restart on both sides`() {
        alice.open(bob)
        alice.say("e4")
        air.settle()
        alice.restart()
        bob.restart()
        bob.open(alice)
        bob.say("e5")
        air.settle()
        alice.open(bob)
        assertEquals(listOf("e4", "e5"), alice.history())
        alice.say("Nf3")
        air.settle()
        assertEquals(listOf("e4", "e5", "Nf3"), bob.history())
    }

    @Test
    fun `what was said out of range arrives when they meet again`() {
        alice.open(bob)
        bob.open(alice)
        air.settle()
        air.isLinked = false
        alice.say("anyone there?")
        air.advance(60 * 60_000)
        air.isLinked = true
        air.meet(alice, bob)
        air.settle()
        assertEquals(listOf("anyone there?"), bob.seen)
    }

    @Test
    fun `players see who has the app open`() {
        alice.open(bob)
        bob.open(alice)
        air.settle()
        assertEquals(2, alice.hereCount())
        assertEquals(2, bob.hereCount())
        bob.coordinator.close()
        air.settle()
        assertEquals(1, alice.hereCount())
        bob.open(alice)
        air.settle()
        assertEquals(2, alice.hereCount())
        air.isLinked = false
        air.advance(2 * 60_000)
        assertEquals("left without a word", 1, alice.hereCount())
    }

    @Test
    fun `live messages are never repeated or kept`() {
        alice.open(bob)
        bob.open(alice)
        air.settle()
        alice.coordinator.sayLive("[1]".toByteArray())
        air.loses = { true }
        alice.coordinator.sayLive("[2]".toByteArray())
        air.loses = { false }
        air.settle()
        assertEquals(listOf("[1]"), bob.live)
        assertEquals(emptyList<String>(), bob.history())
    }

    @Test
    fun `nobody outside the conversation gets in`() {
        alice.open(bob)
        air.settle()
        val intruder = MiniAppFrame(
            invite.sessionID,
            MiniAppFrame.Body.Data(listOf(MiniAppEntry(1, 1, "\"hi\"".toByteArray())))
        ).encode()
        alice.coordinator.onFrame(alice.chatWith(bob), carol.fingerprint, intruder)
        assertEquals(emptyList<String>(), alice.seen)
        // In their own chat with us it is another session.
        alice.coordinator.onFrame(alice.chatWith(carol), carol.fingerprint, intruder)
        assertEquals(emptyList<String>(), alice.seen)
    }

    @Test
    fun `an author cannot change what they said or go back in time`() {
        alice.open(bob)
        air.settle()
        fun hear(vararg entries: MiniAppEntry) = alice.coordinator.onFrame(
            alice.chatWith(bob), bob.fingerprint,
            MiniAppFrame(invite.sessionID, MiniAppFrame.Body.Data(entries.toList())).encode()
        )
        hear(MiniAppEntry(1, 5, "1".toByteArray()))
        hear(MiniAppEntry(1, 6, "2".toByteArray()))
        hear(MiniAppEntry(2, 5, "3".toByteArray()))
        hear(MiniAppEntry(2, 9, "4".toByteArray()))
        assertEquals("the log of a cheat ends", listOf("1"), alice.seen)
        alice.say("5")
        assertEquals(listOf("1", "5"), alice.history())
    }

    @Test
    fun `an absurd clock does not silence the others`() {
        alice.open(bob)
        alice.coordinator.onFrame(
            alice.chatWith(bob), bob.fingerprint,
            MiniAppFrame(
                invite.sessionID, MiniAppFrame.Body.Data(listOf(MiniAppEntry(1, Int.MAX_VALUE, "1".toByteArray())))
            ).encode()
        )
        assertNotNull(alice.say("2"))
        assertNotNull(alice.say("3"))
    }

    @Test
    fun `whoever lost their messages does not reuse the numbers`() {
        alice.open(bob)
        bob.open(alice)
        alice.say("before")
        air.settle()
        alice.sessionFiles.files.clear()
        alice.restart()
        alice.open(bob)
        air.settle()
        assertNull(alice.say("after"))
        assertEquals(listOf("before"), bob.history())
    }

    @Test
    fun `nobody can silence someone by claiming to have more from them`() {
        alice.open(bob)
        alice.say("one")
        val claim = MiniAppFrame.Body.Sync(mapOf(MiniAppPlayers.id(invite.sessionID, alice.fingerprint) to 100))
        alice.coordinator.onFrame(alice.chatWith(bob), bob.fingerprint, MiniAppFrame(invite.sessionID, claim).encode())
        assertNotNull(alice.say("two"))
    }

    @Test
    fun `what an app keeps for itself survives a restart and is never sent`() {
        alice.open(bob)
        bob.open(alice)
        air.settle()
        val sent = air.sent
        assertTrue(alice.coordinator.keepNote("hidden".toByteArray()))
        assertFalse(alice.coordinator.keepNote(ByteArray(MiniAppSession.MAX_NOTE_BYTES + 1)))
        assertEquals(sent, air.sent)
        alice.restart()
        alice.open(bob)
        assertEquals("hidden", alice.coordinator.note().decodeToString())
    }

    @Test
    fun `what cannot be stored is not sent, and its number is free again`() {
        alice.open(bob)
        bob.open(alice)
        air.settle()
        alice.sessionFiles.isFull = true
        assertNull(alice.say("lost"))
        assertFalse(alice.coordinator.keepNote("hidden".toByteArray()))
        assertEquals(0, alice.coordinator.note().size)
        air.settle()
        assertEquals(emptyList<String>(), bob.seen)
        alice.sessionFiles.isFull = false
        assertEquals(1, alice.say("kept")!!.sequence)
        air.settle()
        assertEquals(listOf("kept"), bob.seen)
    }

    // Groups

    @Test
    fun `a long history arrives in full although its author has closed the app`() {
        alice.openGroup()
        air.loses = { true }
        repeat(650) { alice.say("$it") }
        alice.coordinator.close()
        air.advance(10_000)
        air.loses = { false }
        bob.openGroup()
        // Nothing but the first request is heard, as over the relays.
        air.advance(1_000)
        air.loses = { it === alice }
        air.advance(20_000)
        assertEquals(650, bob.history().size)
    }

    @Test
    fun `a group agrees on everything although each link loses half`() {
        val phones = listOf(alice, bob, carol)
        phones.forEach { it.openGroup() }
        air.settle()
        val random = java.util.Random(42)
        air.loses = { random.nextBoolean() }
        repeat(20) { round -> phones.forEach { it.say("$round") }; air.advance(700) }
        air.advance(60_000)
        air.loses = { false }
        air.advance(60_000)
        phones.forEach { assertEquals(60, it.history().size) }
        assertEquals(alice.order(), bob.order())
        assertEquals(alice.order(), carol.order())
    }

    @Test
    fun `whoever joins a group late gets all that was said`() {
        alice.openGroup()
        bob.openGroup()
        air.loses = { it === carol }
        repeat(30) { alice.say("a$it"); bob.say("b$it"); air.advance(300) }
        air.loses = { false }
        carol.openGroup()
        air.advance(30_000)
        assertEquals(alice.order(), carol.order())
        assertEquals(60, carol.order().size)
    }

    @Test
    fun `a group message without any way out goes when there is one`() {
        alice.openGroup()
        air.isLinked = false
        alice.say("hello?")
        alice.coordinator.close()
        air.advance(60_000)
        air.isLinked = true
        air.meet(alice, bob)
        air.settle()
        bob.openGroup()
        assertEquals(listOf("hello?"), bob.history())
    }

    // The app itself

    @Test
    fun `the app is fetched from whoever sent the invite`() {
        share(alice, alice.chatWith(bob))
        val progress = mutableListOf<Float>()
        var content: ByteArray? = null
        bob.coordinator.fetch(bob.chatWith(alice), invite, alice.fingerprint, progress::add) { content = it }
        air.settle()
        assertArrayEquals(app.content, content)
        assertEquals(1f, progress.last())
        assertEquals(progress.sorted(), progress)
    }

    @Test
    fun `slices that get lost are asked for again`() {
        share(alice, alice.chatWith(bob))
        val random = java.util.Random(3)
        air.loses = { random.nextInt(3) == 0 }
        var content: ByteArray? = null
        bob.coordinator.fetch(bob.chatWith(alice), invite, alice.fingerprint, {}) { content = it }
        air.advance(3 * 60_000)
        assertArrayEquals(app.content, content)
    }

    @Test
    fun `another member supplies the app when its author is gone or sends rubbish`() {
        share(alice, GROUP)
        share(bob, GROUP)
        var content: ByteArray? = null
        alice.apps[app.hashHex] = app.content.copyOf().also { it[100] = 0 }
        carol.coordinator.fetch(GROUP, invite, alice.fingerprint, {}) { content = it }
        air.settle()
        assertArrayEquals(app.content, content)

        content = null
        air.loses = { it === alice }
        carol.coordinator.fetch(GROUP, invite, alice.fingerprint, {}) { content = it }
        air.advance(60_000)
        assertArrayEquals(app.content, content)
    }

    @Test
    fun `fetching gives up when nobody answers`() {
        var isDone = false
        bob.coordinator.fetch(bob.chatWith(alice), invite, alice.fingerprint, {}) {
            assertNull(it)
            isDone = true
        }
        air.advance(5 * 60_000)
        assertTrue(isDone)
    }

    @Test
    fun `an app is only handed out in the session it was shared in`() {
        share(alice, alice.chatWith(bob))
        var isDone = false
        carol.coordinator.fetch(carol.chatWith(alice), invite, alice.fingerprint, {}) {
            assertNull(it)
            isDone = true
        }
        air.advance(5 * 60_000)
        assertTrue(isDone)
    }

    // Housekeeping

    @Test
    fun `strangers cannot push out a session we have opened or fill the storage`() {
        alice.open(bob)
        alice.say("mine")
        repeat(200) { number ->
            val frame = MiniAppFrame(
                ByteArray(16) { if (it == 0) 99 else number.toByte() },
                MiniAppFrame.Body.Data(listOf(MiniAppEntry(1, 1, ByteArray(4000) { 'x'.code.toByte() })))
            ).encode()
            alice.coordinator.onFrame(alice.chatWith(bob), bob.fingerprint, frame)
        }
        alice.coordinator.flush()
        assertEquals(MiniAppCoordinator.MAX_PER_CONVERSATION, alice.states.size)
        assertEquals(listOf("mine"), alice.history())
    }

    @Test
    fun `a deleted conversation and a wipe leave nothing behind`() {
        alice.open(bob)
        alice.say("one")
        alice.coordinator.forgetConversation(alice.chatWith(bob))
        assertTrue(alice.sessionFiles.files.isEmpty())
        assertTrue(alice.states.isEmpty())
        alice.openGroup()
        alice.say("two")
        alice.coordinator.wipe()
        air.settle()
        assertTrue(alice.sessionFiles.files.isEmpty())
        assertTrue(alice.states.isEmpty())
    }

    @Test
    fun `old sessions are dropped`() {
        alice.open(bob)
        alice.say("one")
        alice.coordinator.close()
        air.nowMs += 31 * 24 * 60 * 60 * 1000L
        alice.restart()
        assertTrue(alice.states.isEmpty())
    }

    /** Carries frames between phones after a moment, unless it [loses] them on the way to one. */
    private inner class Air {
        var nowMs = 1_700_000_000_000L
        var isLinked = true
        var loses: (to: Phone) -> Boolean = { false }
        var sent = 0
        private val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val phones = mutableListOf<Phone>()

        fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable {
            val timer = nowMs + delayMs to action
            timers += timer
            return GroupEnvironment.Cancellable { timers.removeAll { it === timer } }
        }

        fun advance(durationMs: Long) {
            val endMs = nowMs + durationMs
            while (true) {
                val next = timers.filter { it.first <= endMs }.minByOrNull { it.first } ?: break
                timers.remove(next)
                nowMs = next.first
                next.second()
            }
            nowMs = endMs
        }

        fun settle() = advance(40_000)

        fun meet(a: Phone, b: Phone) {
            a.coordinator.onPeerConnected(b.fingerprint)
            b.coordinator.onPeerConnected(a.fingerprint)
        }

        fun phone(prefix: String) = Phone(this, prefix.repeat(32)).also { phones += it }
    }

    private inner class Phone(private val air: Air, val fingerprint: String) : MiniAppEnvironment, MiniAppListener {
        val sessionFiles = MemoryFiles()
        val apps = mutableMapOf<String, ByteArray>()
        val states = mutableMapOf<String, MiniAppSessionState>()
        val seen = mutableListOf<String>()
        val live = mutableListOf<String>()
        private var isGone = Any()
        var coordinator = make()
            private set

        private fun make() = MiniAppCoordinator(this, sessionFiles) { key, state ->
            if (state == null) states -= key else states[key] = state
        }

        fun restart() {
            coordinator.flush()
            isGone = Any()
            states.clear()
            seen.clear()
            coordinator = make().also { it.load() }
        }

        fun chatWith(other: Phone) = directConversation(other.fingerprint)
        fun open(other: Phone) = assertNotNull(coordinator.open(chatWith(other), invite, this))
        fun openGroup() = assertNotNull(coordinator.open(GROUP, invite, this))
        fun say(text: String) = coordinator.say(text.toByteArray())
        fun history() = coordinator.history().map { it.entry.payload.decodeToString() }
        fun order() = coordinator.history().map { Triple(it.from, it.entry.sequence, it.entry.payload.decodeToString()) }
        fun hereCount() = coordinator.players().values.count { it.second }

        override val nowMs: Long get() = air.nowMs
        override fun myFingerprint() = fingerprint
        override fun people(conversationID: String): List<MiniAppPerson> {
            val peer = MiniAppCoordinator.directPeer(conversationID)
            return if (peer != null) listOf(fingerprint, peer).map { MiniAppPerson(it, it.take(4)) }
            else air.phones.map { MiniAppPerson(it.fingerprint, it.fingerprint.take(4)) }
        }

        override fun send(conversationID: String, frame: ByteArray, onlyTo: String?, live: Boolean): Boolean {
            if (!air.isLinked) return false
            air.sent += 1
            val peer = MiniAppCoordinator.directPeer(conversationID)
            air.phones.filter { it !== this && (peer == null || it.fingerprint == peer) }.forEach { to ->
                if (air.loses(to)) return@forEach
                air.schedule(50) {
                    to.coordinator.onFrame(if (peer == null) GROUP else to.chatWith(this), fingerprint, frame)
                }
            }
            return true
        }

        override fun isNearby(fingerprint: String) = air.isLinked
        override fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable {
            val life = isGone
            return air.schedule(delayMs) { if (life === isGone) action() }
        }

        override fun app(hashHex: String) = apps[hashHex]
        override fun onMessages(messages: List<MiniAppMessage>) {
            seen += messages.map { it.entry.payload.decodeToString() }
        }

        override fun onLive(from: PlayerID, payload: ByteArray) {
            live += payload.decodeToString()
        }

        override fun onPlayersChanged() = Unit
    }

    private class MemoryFiles : MiniAppFiles {
        val files = mutableMapOf<String, ByteArray>()
        var isFull = false
        override fun names() = files.keys.toList()
        override fun load(name: String) = files[name]
        override fun save(name: String, bytes: ByteArray): Boolean {
            if (isFull) return false
            files[name] = bytes
            return true
        }

        override fun delete(name: String) {
            files -= name
        }
    }

    private companion object {
        const val GROUP = "group_00112233445566778899aabbccddeeff"
    }
}
