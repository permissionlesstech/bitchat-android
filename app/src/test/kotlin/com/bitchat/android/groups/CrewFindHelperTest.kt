package com.bitchat.android.groups

import com.bitchat.android.mesh.HeardCrewBeacon
import com.bitchat.android.mesh.MeshCrewBeacons
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A stranger's phone near a beacon. Coordinates are near 0°/0°, and nothing reaches a relay. */
class CrewFindHelperTest {
    private var nowMs = 1_700_000_000_000L
    private val vault = MemoryVault()
    private val device = Device()
    private val helper = CrewFindHelper(vault, device) { nowMs }

    private class MemoryVault : GroupVault {
        var bytes: ByteArray? = null
        override fun load() = bytes?.let { GroupVault.Contents.Data(it) } ?: GroupVault.Contents.Empty
        override fun save(bytes: ByteArray): Boolean {
            this.bytes = bytes
            return true
        }
        override fun wipe(): Boolean {
            bytes = null
            return true
        }
    }

    private class Device : CrewFindHelper.Dependencies {
        override var isHelping = true
        override var isConnected = true
        var here: CrewFindPosition? = CrewFindPosition(1_000, -2_000, 12)
        var onPosition: () -> Unit = {}
        val published = mutableListOf<NostrEvent>()
        val results = ArrayDeque<(Boolean) -> Unit>()

        override suspend fun position(): CrewFindPosition? {
            onPosition()
            return here
        }

        override fun publish(event: NostrEvent, onResult: (Boolean) -> Unit) {
            published += event
            results += onResult
        }
    }

    private fun slot(crew: Int = 1) = ByteArray(16) { crew.toByte() }.let { groupID ->
        CrewFindSlot(
            "group", groupID, 1, CrewFindKeys(ByteArray(32) { crew.toByte() }, groupID, 1, CrewFindKeys.hourOf(nowMs))
        )
    }

    /** What is sealed inside does not matter here: the phone that helps cannot read it. */
    private fun beacon(sender: Int = 1, slot: CrewFindSlot = slot()): HeardCrewBeacon {
        val payload = byteArrayOf(MeshCrewBeacons.VERSION) + slot.keys.publicKey + ByteArray(124) { 7 }
        return HeardCrewBeacon(payload, "%016x".format(sender), hops = 1, heardAtMs = nowMs)
    }

    @Test
    fun `the crew can open the report, and it names nobody`() = runTest {
        val slot = slot()
        val beacon = beacon(slot = slot)
        helper.onBeacon(beacon)
        helper.onBeacon(beacon(sender = 2, slot = slot))

        val event = device.published.first()
        assertTrue(event.isValidSignature())
        assertEquals(NostrKind.GIFT_WRAP, event.kind)
        assertEquals(slot.keys.publicKeyHex, CrewFindEvents.recipientHex(event))
        val expiresAt = event.tags.single { it[0] == "expiration" }[1].toLong()
        assertEquals(0L, expiresAt % 3_600)
        assertEquals(listOf("p", "expiration"), event.tags.map { it[0] })
        assertNotEquals("a new author each time", event.pubkey, device.published[1].pubkey)

        val report = CrewFindReport.decode(CrewFindEvents.open(event, slot)!!)!!
        assertEquals(device.here, report.position)
        assertEquals(1, report.hops)
        assertEquals(nowMs, report.heardAtMs)
        assertArrayEquals(beacon.payload, report.beacon)
        assertNull(CrewFindEvents.open(event, slot(crew = 2)))
    }

    @Test
    fun `nothing is reported unless the user agreed, also if they change their mind`() = runTest {
        device.isHelping = false
        helper.onBeacon(beacon())
        assertTrue(device.published.isEmpty())

        device.isHelping = true
        device.onPosition = { device.isHelping = false }
        helper.onBeacon(beacon())
        assertTrue(device.published.isEmpty())
        assertEquals(0, helper.waitingCount)
    }

    @Test
    fun `a phone that does not know where it is still says it heard them`() = runTest {
        device.here = null
        helper.onBeacon(beacon())
        val report = CrewFindReport.decode(CrewFindEvents.open(device.published.single(), slot())!!)!!
        assertNull(report.position)
    }

    @Test
    fun `each device is reported every few minutes, and each crew only so often`() = runTest {
        helper.onBeacon(beacon())
        nowMs += CrewFindHelper.REPORT_INTERVAL_MS - 1
        helper.onBeacon(beacon())
        assertEquals(1, helper.waitingCount)
        nowMs += 1
        helper.onBeacon(beacon())
        assertEquals(2, helper.waitingCount)

        (2..100).forEach { helper.onBeacon(beacon(sender = it)) }
        assertEquals(CrewFindHelper.MAX_PER_CREW_AND_HOUR, helper.waitingCount)
        helper.onBeacon(beacon(sender = 200, slot = slot(crew = 2)))
        assertEquals(CrewFindHelper.MAX_PER_CREW_AND_HOUR + 1, helper.waitingCount)
    }

    @Test
    fun `reports wait for the internet, also through a restart, for a day`() = runTest {
        device.isConnected = false
        helper.onBeacon(beacon())
        assertTrue(device.published.isEmpty())

        val restarted = CrewFindHelper(vault, device) { nowMs }
        restarted.load()
        device.isConnected = true
        restarted.flush()
        device.results.removeFirst()(false)
        assertEquals("a refused one stays", 1, restarted.waitingCount)
        restarted.flush()
        device.results.removeFirst()(true)
        assertEquals(0, restarted.waitingCount)
        assertEquals(2, device.published.size)

        device.isConnected = false
        nowMs += CrewFindHelper.REPORT_INTERVAL_MS
        helper.onBeacon(beacon())
        nowMs += 24 * CrewFindKeys.HOUR_MS + 1
        val late = CrewFindHelper(vault, device) { nowMs }
        late.load()
        assertEquals(0, late.waitingCount)
    }

    @Test
    fun `turning it off drops what waits, and a wipe deletes the file`() = runTest {
        device.isConnected = false
        helper.onBeacon(beacon())
        helper.stop()
        assertEquals(0, helper.waitingCount)
        assertFalse(String(vault.bytes!!).contains("event"))
        assertTrue(helper.wipe())
        assertNull(vault.bytes)
    }

    @Test
    fun `outbox skips disallowed and untagged reports, discards withdrawn ones across reload, and resumes when allowed`() {
        fun event(content: String) = NostrEvent(
            id = content, pubkey = "11".repeat(32), createdAt = 1_700_000_000,
            kind = NostrKind.GIFT_WRAP, tags = emptyList(), content = content, sig = "22".repeat(64)
        )
        val allowed = mutableSetOf("group-b" to 1L)
        val sent = mutableListOf<String>()
        var inFlightGuard: (() -> Boolean)? = null
        val relays = object : CrewReportOutbox.Relays {
            override val isAllowed = true
            override val isConnected = true
            override fun isEventAllowed(conversationID: String?, epoch: Long?) =
                conversationID != null && epoch != null && (conversationID to epoch) in allowed
            override fun publish(event: NostrEvent, isAllowed: () -> Boolean, onResult: (Boolean) -> Unit) {
                if (event.content == "in-flight-c") inFlightGuard = isAllowed
                else {
                    sent += event.content
                    onResult(true)
                }
            }
        }
        val outbox = CrewReportOutbox(vault, relays) { nowMs }
        outbox.add(event("legacy-untagged"))
        outbox.add(event("blocked-a"), "group-a", 2L)
        outbox.add(event("allowed-b"), "group-b", 1L)
        assertEquals(listOf("allowed-b"), sent)

        allowed += "group-c" to 1L
        outbox.add(event("in-flight-c"), "group-c", 1L)
        assertTrue(inFlightGuard!!.invoke())
        outbox.discard("group-c")
        assertFalse(inFlightGuard.invoke())
        outbox.discard("group-a")
        outbox.add(event("forget-a"), "group-a", 2L)

        val reloaded = CrewReportOutbox(vault, relays) { nowMs }.apply { load() }
        allowed += "group-a" to 2L
        reloaded.flush()
        assertEquals(listOf("allowed-b", "forget-a"), sent)
        assertEquals(1, reloaded.size)
    }
}
