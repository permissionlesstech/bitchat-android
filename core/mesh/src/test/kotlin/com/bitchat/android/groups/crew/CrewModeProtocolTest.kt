package com.bitchat.android.groups.crew

import com.bitchat.android.groups.GroupCrypto
import com.bitchat.android.groups.GroupMessageEnvelope
import com.bitchat.android.groups.GroupTlv
import com.bitchat.android.groups.TestPerson
import com.bitchat.android.groups.iosVector
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Crew Mode inside encrypted group messages: fields `0x0A` to `0x0C` and envelope field `0x05`.
 *
 * `ios-message-beacon.hex` and `ios-message-checkin.hex` were sealed by the iOS implementation
 * with the synthetic people of [TestPerson]. Every coordinate here is synthetic, near 0°/0°.
 */
class CrewModeProtocolTest {
    private val groupID = ByteArray(16) { it.toByte() }
    private val key = ByteArray(32) { 0x61 }
    private val author = TestPerson(2)
    private val stranger = TestPerson(9)

    // Wire codecs

    @Test
    fun `a pin encodes to the 15 bytes iOS uses`() {
        val pin = CrewLocationBeacon.of(
            latitude = 0.001234,
            longitude = -0.005678,
            accuracyMeters = 12,
            headingDegrees = 145,
            batteryPercent = 83,
            ttlSeconds = 1800
        )!!
        assertEquals("000004d2ffffe9d2000c0091530708", pin.encode().hexEncodedString())
        assertEquals(pin, CrewLocationBeacon.decode(pin.encode()))
        assertEquals(0.001234, pin.latitude, 0.0)
        assertEquals(-0.005678, pin.longitude, 0.0)

        val unknowns = CrewLocationBeacon.of(0.0, 0.0)!!
        assertEquals("0000000000000000000fffffff0708", unknowns.encode().hexEncodedString())
    }

    @Test
    fun `a pin keeps its values in range like iOS`() {
        val pin = CrewLocationBeacon.of(
            latitude = 95.0,
            longitude = -200.0,
            accuracyMeters = 70_000,
            headingDegrees = 725,
            batteryPercent = 150,
            ttlSeconds = 10
        )!!
        assertEquals(90_000_000, pin.latitudeMicrodegrees)
        assertEquals(-180_000_000, pin.longitudeMicrodegrees)
        assertEquals(0xFFFF, pin.accuracyMeters)
        assertEquals(5, pin.headingDegrees)
        assertEquals(100, pin.batteryPercent)
        assertEquals(CrewLocationBeacon.MIN_TTL_SECONDS, pin.ttlSeconds)
        assertNull(CrewLocationBeacon.of(Double.NaN, 0.0))
        assertNull(CrewLocationBeacon.of(0.0, Double.POSITIVE_INFINITY))
        // Half a microdegree rounds away from zero in both directions, as Swift's rounded() does.
        assertEquals(3, CrewLocationBeacon.of(0.0000025, 0.0)!!.latitudeMicrodegrees)
        assertEquals(-3, CrewLocationBeacon.of(-0.0000025, 0.0)!!.latitudeMicrodegrees)
    }

    @Test
    fun `pins of the wrong size or off the globe are refused`() {
        val valid = "000004d2ffffe9d2000c0091530708".dataFromHexString()!!
        assertNull(CrewLocationBeacon.decode(valid.copyOf(14)))
        assertNull(CrewLocationBeacon.decode(valid + 0))
        assertNull(CrewLocationBeacon.decode(ByteArray(0)))
        // 90.000001° north, 180.000001° west, and Int.MIN_VALUE (0x80000000) in either field.
        assertNull(CrewLocationBeacon.decode("055d4a81000000000000ffffff0708".dataFromHexString()!!))
        assertNull(CrewLocationBeacon.decode("00000000f5456aff0000ffffff0708".dataFromHexString()!!))
        assertNull(CrewLocationBeacon.decode("80000000000000000000ffffff0708".dataFromHexString()!!))
        assertNull(CrewLocationBeacon.decode("00000000800000000000ffffff0708".dataFromHexString()!!))
        // Heading 400°, battery 200 % and lifetime 0 s are brought into range, not refused.
        val odd = CrewLocationBeacon.decode("000000000000000000000190c80000".dataFromHexString()!!)!!
        assertEquals(40, odd.headingDegrees)
        assertEquals(100, odd.batteryPercent)
        assertEquals(CrewLocationBeacon.MIN_TTL_SECONDS, odd.ttlSeconds)
    }

    @Test
    fun `check-ins encode to the 2 bytes iOS uses`() {
        assertEquals("0053", CrewCheckInPayload(CrewCheckInStatus.SAFE, 83).encode().hexEncodedString())
        assertEquals("04ff", CrewCheckInPayload(CrewCheckInStatus.SOS).encode().hexEncodedString())
        CrewCheckInStatus.entries.forEachIndexed { index, status ->
            assertEquals(index, status.wireValue)
            val payload = CrewCheckInPayload(status, 50)
            assertEquals(payload, CrewCheckInPayload.decode(payload.encode()))
        }
        assertNull(CrewCheckInPayload.decode(byteArrayOf(5, 0)))
        assertNull(CrewCheckInPayload.decode(byteArrayOf(0)))
        assertNull(CrewCheckInPayload.decode(ByteArray(256)))
        assertEquals(100, CrewCheckInPayload.decode(byteArrayOf(1, 120))!!.batteryPercent)
    }

    @Test
    fun `check-in text matches what iOS shows to clients without Crew Mode`() {
        assertEquals("✅ Safe · 83%", CrewCheckInStatus.SAFE.fallbackText(83))
        assertEquals("🚶 On the move", CrewCheckInStatus.MOVING.fallbackText(null))
        assertEquals("📍 At meetup", CrewCheckInStatus.AT_MEETUP.fallbackText(null))
        assertEquals("⚠️ Need help", CrewCheckInStatus.NEED_HELP.fallbackText(null))
        assertEquals("🆘 SOS — Need immediate assistance", CrewCheckInStatus.SOS.fallbackText(null))
        for (status in CrewCheckInStatus.entries) {
            assertEquals(status, CrewCheckInStatus.ofFallbackText(status.fallbackText(null)))
            assertEquals(status, CrewCheckInStatus.ofFallbackText(status.fallbackText(100)))
        }
        assertNull(CrewCheckInStatus.ofFallbackText("✅ Safe here"))
        assertNull(CrewCheckInStatus.ofFallbackText("Safe"))
        assertTrue(CrewCheckInStatus.SOS.isUrgent && CrewCheckInStatus.NEED_HELP.isUrgent)
        assertFalse(CrewCheckInStatus.SAFE.isUrgent)
    }

    // Cross-client vectors

    @Test
    fun `pins and check-ins sealed on iOS open with their telemetry`() {
        val pinEnvelope = GroupMessageEnvelope.decode(iosVector("message-beacon"))!!
        assertTrue(pinEnvelope.isSilentTelemetry)
        val pin = GroupCrypto.openMessage(pinEnvelope, key)
        assertEquals("", pin.content)
        assertEquals(CrewLocationBeacon(0, 0, 15, null, null, 1800), pin.crew?.location)
        assertNull(pin.crew?.checkIn)

        val checkInEnvelope = GroupMessageEnvelope.decode(iosVector("message-checkin"))!!
        assertFalse(checkInEnvelope.isSilentTelemetry)
        val checkIn = GroupCrypto.openMessage(checkInEnvelope, key)
        assertEquals("✅ Safe", checkIn.content)
        assertEquals(CrewCheckInPayload(CrewCheckInStatus.SAFE, 80), checkIn.crew?.checkIn)
        assertNull(checkIn.crew?.location)
    }

    @Test
    fun `telemetry is signed over the same bytes as on iOS`() {
        listOf("message-beacon", "message-checkin").forEach { name ->
            val envelope = GroupMessageEnvelope.decode(iosVector(name))!!
            val fields = innerFields(envelope)
            val opened = GroupCrypto.openMessage(envelope, key)
            assertArrayEquals(author.signingKey, opened.senderSigningKey)
            // iOS signatures are randomized, so the check is that iOS's verifies over our bytes.
            val content = GroupCrypto.crewTelemetrySigningContent(
                groupID, envelope.epoch, opened.messageID, opened.timestampMs,
                fields[0x0a], fields[0x0b]
            )
            val signature = fields.getValue(0x0c)
            assertTrue(name, GroupCrypto.verify(signature, content, author.signingKey))
            assertFalse(
                name,
                GroupCrypto.verify(signature, content + 0, author.signingKey)
            )
            opened.crew?.location?.let { assertArrayEquals(fields[0x0a], it.encode()) }
            opened.crew?.checkIn?.let { assertArrayEquals(fields[0x0b], it.encode()) }
        }
    }

    @Test
    fun `Android seals pins and check-ins with the fields and values iOS uses`() {
        listOf("message-beacon", "message-checkin").forEach { name ->
            val envelope = GroupMessageEnvelope.decode(iosVector(name))!!
            val opened = GroupCrypto.openMessage(envelope, key)
            val android = GroupMessageEnvelope.decode(
                GroupCrypto.sealMessage(
                    content = opened.content,
                    messageID = opened.messageID,
                    senderNickname = opened.senderNickname,
                    senderSigningKey = author.signingKey,
                    senderNostrBinding = null,
                    timestampMs = opened.timestampMs,
                    groupID = groupID,
                    epoch = envelope.epoch,
                    key = key,
                    crew = opened.crew,
                    nonce = envelope.nonce,
                    sign = author::sign
                )
            )!!
            assertEquals(name, envelope.isSilentTelemetry, android.isSilentTelemetry)
            val ios = innerFields(envelope)
            val ours = innerFields(android)
            assertEquals(name, ios.keys.toList(), ours.keys.toList())
            // Everything but the signatures, which iOS randomizes, is byte for byte the same.
            (ios.keys - setOf(0x06, 0x0c, 0x0d)).forEach { type ->
                assertArrayEquals("$name field $type", ios[type], ours[type])
            }
        }
    }

    @Test
    fun `the signing preimage has the documented layout`() {
        val content = GroupCrypto.crewTelemetrySigningContent(
            groupID, 7, "id", 1, byteArrayOf(1, 2), null
        )
        val expected = "bitchat-crew-v1".toByteArray() + groupID +
            byteArrayOf(0, 0, 0, 7) + "id".toByteArray() +
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1) + byteArrayOf(2, 1, 2) + byteArrayOf(0)
        assertArrayEquals(expected, content)
    }

    // Seal and open

    @Test
    fun `a pin without text is marked silent, a check-in is not`() {
        val pin = CrewLocationBeacon.of(0.0001, 0.0002, batteryPercent = 70)!!
        val silent = seal("", location = pin)
        assertTrue(GroupMessageEnvelope.decode(silent)!!.isSilentTelemetry)
        assertEquals(pin, open(silent).crew?.location)

        val withCheckIn = seal(
            "✅ Safe · 70%", location = pin, checkIn = CrewCheckInPayload(CrewCheckInStatus.SAFE, 70)
        )
        assertFalse(GroupMessageEnvelope.decode(withCheckIn)!!.isSilentTelemetry)
        val opened = open(withCheckIn)
        assertEquals(pin, opened.crew?.location)
        assertEquals(CrewCheckInStatus.SAFE, opened.crew?.checkIn?.status)

        assertFalse(GroupMessageEnvelope.decode(seal("hello"))!!.isSilentTelemetry)
    }

    @Test
    fun `only exactly 0x01 marks an envelope silent`() {
        val plain = GroupTlv.parse(seal("hello"))!!.map { it.type to it.value }
        fun marked(value: ByteArray) =
            GroupMessageEnvelope.decode(GroupTlv.encode(plain + (0x05 to value)))!!.isSilentTelemetry
        assertTrue(marked(byteArrayOf(1)))
        assertFalse(marked(byteArrayOf(2)))
        assertFalse(marked(byteArrayOf(1, 1)))
    }

    @Test
    fun `stripped or forged telemetry is dropped and the text still opens`() {
        val pin = CrewLocationBeacon.of(0.0001, 0.0002)!!
        val checkIn = CrewCheckInPayload(CrewCheckInStatus.SOS)
        val original = seal("🆘 SOS — Need immediate assistance", pin, checkIn)

        val unsigned = reseal(original) { fields -> fields.filterNot { it.first == 0x0c } }
        open(unsigned).let {
            assertEquals("🆘 SOS — Need immediate assistance", it.content)
            assertNull(it.crew?.location)
            assertNull(it.crew?.checkIn)
        }

        // Another member who holds the group key moves the author's pin.
        val moved = CrewLocationBeacon.of(0.0009, 0.0002)!!.encode()
        val tampered = reseal(original) { fields ->
            fields.map { (type, value) -> type to if (type == 0x0a) moved else value }
        }
        open(tampered).let {
            assertNull(it.crew?.location)
            assertNull(it.crew?.checkIn)
        }

        // A signature by anyone but the author does not count.
        val strangerSigned = reseal(original) { fields ->
            val telemetry = GroupCrypto.crewTelemetrySigningContent(
                groupID, 7, MESSAGE_ID, TIMESTAMP_MS, pin.encode(), checkIn.encode()
            )
            fields.map { (type, value) ->
                type to if (type == 0x0c) stranger.sign(telemetry) else value
            }
        }
        assertNull(open(strangerSigned).crew?.checkIn)

        // Telemetry cannot be moved to another message of the same author.
        val otherMessage = seal("hello", messageID = "other-message")
        val transplanted = reseal(otherMessage) { fields ->
            fields + innerFields(GroupMessageEnvelope.decode(original)!!).filterKeys { it in 0x0a..0x0c }.toList()
        }
        open(transplanted).let {
            assertEquals("hello", it.content)
            assertNull(it.crew?.location)
            assertNull(it.crew?.checkIn)
        }
    }

    @Test
    fun `telemetry of the wrong size is ignored without failing the message`() {
        val original = seal("✅ Safe", checkIn = CrewCheckInPayload(CrewCheckInStatus.SAFE))
        val oversized = reseal(original) { fields ->
            fields.map { (type, value) -> type to if (type == 0x0b) ByteArray(256) else value }
        }
        open(oversized).let {
            assertEquals("✅ Safe", it.content)
            assertNull(it.crew?.checkIn)
        }
        // A pin of the wrong size counts as absent, so the signed check-in beside it still holds.
        val shortPin = reseal(original) { fields -> fields + (0x0a to ByteArray(14)) }
        open(shortPin).let {
            assertNull(it.crew?.location)
            assertEquals(CrewCheckInPayload(CrewCheckInStatus.SAFE), it.crew?.checkIn)
        }
        // As on iOS, the last field of the right size counts, so a malformed copy after it
        // does not hide the signed check-in.
        val malformedCopy = reseal(original) { fields -> fields + (0x0b to ByteArray(3)) }
        assertEquals(
            CrewCheckInPayload(CrewCheckInStatus.SAFE),
            open(malformedCopy).crew?.checkIn
        )
    }

    // Helpers

    private fun seal(
        content: String,
        location: CrewLocationBeacon? = null,
        checkIn: CrewCheckInPayload? = null,
        messageID: String = MESSAGE_ID
    ) = GroupCrypto.sealMessage(
        content = content,
        messageID = messageID,
        senderNickname = author.nickname,
        senderSigningKey = author.signingKey,
        senderNostrBinding = null,
        timestampMs = TIMESTAMP_MS,
        groupID = groupID,
        epoch = 7,
        key = key,
        crew = CrewTelemetry.of(location, checkIn),
        nonce = ByteArray(12) { it.toByte() },
        sign = author::sign
    )

    private fun open(payload: ByteArray) =
        GroupCrypto.openMessage(GroupMessageEnvelope.decode(payload)!!, key)

    private fun innerFields(envelope: GroupMessageEnvelope): Map<Int, ByteArray> =
        GroupTlv.parse(crypt(false, envelope.nonce, aad(envelope.epoch), envelope.ciphertext))!!
            .associate { it.type to it.value }

    /** What another holder of the group key could make out of [payload]. */
    private fun reseal(
        payload: ByteArray,
        change: (List<Pair<Int, ByteArray>>) -> List<Pair<Int, ByteArray>>
    ): ByteArray {
        val envelope = GroupMessageEnvelope.decode(payload)!!
        val fields = innerFields(envelope).toList()
        val ciphertext = crypt(
            true, envelope.nonce, aad(envelope.epoch), GroupTlv.encode(change(fields))
        )
        return GroupMessageEnvelope(groupID, envelope.epoch, envelope.nonce, ciphertext).encode()
    }

    private fun aad(epoch: Long) = groupID + GroupTlv.epochData(epoch)

    private fun crypt(encrypt: Boolean, nonce: ByteArray, aad: ByteArray, input: ByteArray) =
        javax.crypto.Cipher.getInstance("ChaCha20-Poly1305").run {
            init(
                if (encrypt) javax.crypto.Cipher.ENCRYPT_MODE else javax.crypto.Cipher.DECRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(key, "ChaCha20"),
                javax.crypto.spec.IvParameterSpec(nonce)
            )
            updateAAD(aad)
            doFinal(input)
        }

    private companion object {
        const val MESSAGE_ID = "crew-test-message"
        const val TIMESTAMP_MS = 1_700_000_000_123L
    }
}
