package com.bitchat.android.groups.crew

import com.bitchat.android.groups.TestPerson
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The formats of `docs/CREW_FIND_MY.md`. The vectors were made by a separate implementation, so that
 * other clients can check themselves against them as well. Coordinates are near 0°/0°.
 */
class CrewFindProtocolTest {
    private val vectors = JsonParser.parseString(
        requireNotNull(javaClass.getResource("/groups/crew-find-v1.json")).readText()
    ).asJsonObject
    private val member = TestPerson(2)
    private val slot = slot()

    private fun JsonObject.hex(name: String): ByteArray = requireNotNull(this[name].asString.dataFromHexString())

    private fun slot(
        groupKey: ByteArray = vectors.hex("groupKey"),
        epoch: Long = vectors["epoch"].asLong,
        hour: Long = vectors["hour"].asLong
    ): CrewFindSlot {
        val groupID = vectors.hex("groupID")
        return CrewFindSlot("group", groupID, epoch, CrewFindKeys(groupKey, groupID, epoch, hour))
    }

    private val withPosition = CrewFindBeacon(
        memberID = member.fingerprint.take(16),
        sentAtMs = vectors["sentAtMs"].asLong,
        batteryPercent = 64,
        keepMinutes = 1440,
        position = CrewFindPosition(12_345, -23_456, 8),
        positionAgeSeconds = 30
    )
    private val withoutPosition = withPosition.copy(
        batteryPercent = null, keepMinutes = 15, position = null, positionAgeSeconds = 0
    )

    private fun open(payload: ByteArray, slot: CrewFindSlot = this.slot, signingKey: ByteArray? = member.signingKey) =
        CrewFindBeacon.open(payload, slot) { id -> signingKey.takeIf { member.fingerprint.startsWith(id) } }

    @Test
    fun `hourly keys match the vectors`() {
        assertEquals(vectors["memberFingerprint"].asString, member.fingerprint)
        assertEquals(vectors["memberSigningPublicKey"].asString, member.signingKey.hexEncodedString())
        assertEquals(vectors["hour"].asLong, CrewFindKeys.hourOf(vectors["sentAtMs"].asLong))
        assertEquals(vectors["sealKey"].asString, slot.keys.sealKey.hexEncodedString())
        assertEquals(vectors["reportPrivateKey"].asString, slot.keys.privateKey.hexEncodedString())
        assertEquals(vectors["reportPublicKey"].asString, slot.keys.publicKeyHex)
    }

    @Test
    fun `beacons match the vectors both ways`() {
        mapOf("beaconWithPosition" to withPosition, "beaconWithoutPosition" to withoutPosition).forEach { (name, beacon) ->
            val vector = vectors.getAsJsonObject(name)
            val sealed = beacon.seal(slot, vector.hex("nonce"), member::sign)!!
            assertEquals(vector["payload"].asString, sealed.hexEncodedString())
            assertEquals(beacon, open(vector.hex("payload")))
        }
    }

    @Test
    fun `reports match the vectors both ways`() {
        val with = vectors.getAsJsonObject("reportWithPosition")
        val position = CrewFindPosition(-1_000, 2_000, 12)
        val beacon = vectors.getAsJsonObject("beaconWithoutPosition").hex("payload")
        val heardAtMs = with["heardAtMs"].asLong
        assertEquals(with["payload"].asString, CrewFindReport(heardAtMs, position, 1, beacon).encode().hexEncodedString())

        val read = CrewFindReport.decode(with.hex("payload"))!!
        assertEquals(position, read.position)
        assertEquals(heardAtMs, read.heardAtMs)
        assertEquals(1, read.hops)
        assertArrayEquals(beacon, read.beacon)

        val without = CrewFindReport.decode(vectors.getAsJsonObject("reportWithoutPosition").hex("payload"))!!
        assertNull(without.position)
    }

    @Test
    fun `nothing in a beacon can be changed`() {
        val payload = withPosition.seal(slot, sign = member::sign)!!
        payload.indices.forEach { index ->
            assertNull("$index", open(payload.clone().also { it[index] = (it[index] + 1).toByte() }))
        }
        assertNull(open(payload.copyOf(156)))
    }

    @Test
    fun `a beacon opens only for its crew, epoch and hour, and only from a member`() {
        val payload = withPosition.seal(slot, sign = member::sign)!!
        assertEquals(withPosition, open(payload))
        assertNull(open(payload, slot(groupKey = ByteArray(32))))
        assertNull(open(payload, slot(epoch = 8)))
        assertNull(open(payload, slot(hour = slot.keys.hour + 1)))
        assertNull(open(payload, signingKey = null))
        // Someone else in the crew cannot speak for them.
        assertNull(open(withPosition.seal(slot, sign = TestPerson(3)::sign)!!))
    }

    @Test
    fun `beacons look alike with and without a position, and are never the same twice`() {
        val first = withoutPosition.seal(slot, sign = member::sign)!!
        assertEquals(withPosition.seal(slot, sign = member::sign)!!.size, first.size)
        assertNotEquals(first.hexEncodedString(), withoutPosition.seal(slot, sign = member::sign)!!.hexEncodedString())
    }

    @Test
    fun `the public key says nothing about another hour, epoch or crew`() {
        val keys = listOf(slot, slot(hour = slot.keys.hour + 1), slot(epoch = 8), slot(groupKey = ByteArray(32)))
        assertEquals(keys.size, keys.map { it.keys.publicKeyHex }.toSet().size)
    }

    @Test
    fun `malformed reports are refused`() {
        val payload = vectors.getAsJsonObject("reportWithPosition").hex("payload")
        assertNull(CrewFindReport.decode(payload.copyOf(payload.size - 1)))
        assertNull(CrewFindReport.decode(payload + 0))
        assertNull(CrewFindReport.decode(payload.clone().also { it[0] = 2 }))
        // A latitude past the pole.
        assertNull(CrewFindReport.decode(payload.clone().also { it[10] = 0x7F }))
    }

    @Test
    fun `an unsigned beacon is not sent`() {
        assertNull(withPosition.seal(slot) { null })
    }
}
