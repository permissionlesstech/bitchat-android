package com.bitchat.android.groups

import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Walkie PTT v1 inside encrypted group messages: fields `0x0E` and `0x0F`, inbox auto-play hook,
 * and `sendPrepared` metadata propagation.
 */
class WalkiePttProtocolTest {
    private val groupID = ByteArray(16) { it.toByte() }
    private val key = ByteArray(32) { 0x61 }
    private val author = TestPerson(2)
    private val stranger = TestPerson(9)

    // Wire codec

    @Test
    fun `WalkiePttPayload encodes to 16 big-endian bytes and round-trips`() {
        val burstID = BURST_ID_HEX.dataFromHexString()!!
        val payload = WalkiePttPayload(
            burstID = burstID,
            flags = WalkiePttPayload.FLAG_AUTOPLAY_PTT or WalkiePttPayload.FLAG_IS_FINAL,
            sequence = 0x0102,
            durationMs = 5_000L
        )
        val encoded = payload.encode()
        assertEquals(WalkiePttPayload.WIRE_SIZE, encoded.size)
        assertEquals("01030102030405060708010200001388", encoded.hexEncodedString())
        assertEquals(BURST_ID_HEX, payload.burstIDHex)
        assertTrue(payload.isAutoplayPtt)
        assertTrue(payload.isFinal)

        val decoded = WalkiePttPayload.decode(encoded)
        assertEquals(payload, decoded)
        assertEquals(payload.hashCode(), decoded.hashCode())
        assertNotEquals(
            payload,
            payload.copy(burstID = OTHER_BURST_ID_HEX.dataFromHexString()!!)
        )

        val maxBounds = WalkiePttPayload(
            burstID = burstID.copyOf(),
            flags = WalkiePttPayload.FLAG_AUTOPLAY_PTT,
            sequence = 0xFFFF,
            durationMs = 0xFFFF_FFFFL
        )
        assertEquals("01010102030405060708ffffffffffff", maxBounds.encode().hexEncodedString())
        val decodedMax = WalkiePttPayload.decode(maxBounds.encode())!!
        assertEquals(maxBounds, decodedMax)
        assertTrue(decodedMax.isAutoplayPtt)
        assertFalse(decodedMax.isFinal)
        assertEquals(0xFFFF, decodedMax.sequence)
        assertEquals(0xFFFF_FFFFL, decodedMax.durationMs)
    }

    @Test
    fun `WalkiePttPayload decode fails closed on bad length, version or reserved flags`() {
        val valid = "01030102030405060708000000000fa0".dataFromHexString()!!
        assertNotNull(WalkiePttPayload.decode(valid))
        assertNull(WalkiePttPayload.decode(ByteArray(0)))
        assertNull(WalkiePttPayload.decode(valid.copyOf(15)))
        assertNull(WalkiePttPayload.decode(valid + 0))

        // Unknown versions 0 and 2.
        assertNull(WalkiePttPayload.decode(valid.copyOf().also { it[0] = 0x00 }))
        assertNull(WalkiePttPayload.decode(valid.copyOf().also { it[0] = 0x02 }))
        assertNull(WalkiePttPayload.decode(valid.copyOf().also { it[0] = 0xFF.toByte() }))

        // Reserved flag bits outside 0x03.
        listOf(0x04, 0x08, 0x10, 0x80, 0x83, 0xFF).forEach { badFlags ->
            assertNull(
                "flags 0x${badFlags.toString(16)}",
                WalkiePttPayload.decode(valid.copyOf().also { it[1] = badFlags.toByte() })
            )
        }
        // Flags 0x00 is valid (neither autoplay nor final).
        val zeroFlags = WalkiePttPayload.decode(valid.copyOf().also { it[1] = 0x00 })!!
        assertFalse(zeroFlags.isAutoplayPtt)
        assertFalse(zeroFlags.isFinal)
    }

    @Test
    fun `fromBurstIdHex validates hex, sequence and flags and clamps durationMs`() {
        val upper = WalkiePttPayload.fromBurstIdHex(
            burstIdHex = "010203040506070A",
            durationMs = 3_450L,
            flags = WalkiePttPayload.FLAG_AUTOPLAY_PTT,
            sequence = 7
        )!!
        assertEquals("010203040506070a", upper.burstIDHex)
        assertEquals(3_450L, upper.durationMs)
        assertEquals(7, upper.sequence)
        assertTrue(upper.isAutoplayPtt)
        assertFalse(upper.isFinal)

        // Duration clamping.
        assertEquals(0L, WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = -50L)!!.durationMs)
        assertEquals(
            0xFFFF_FFFFL,
            WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = 0x1_0000_0000L)!!.durationMs
        )

        // Invalid inputs fail closed.
        assertNull(WalkiePttPayload.fromBurstIdHex("01020304050607"))
        assertNull(WalkiePttPayload.fromBurstIdHex("010203040506070809"))
        assertNull(WalkiePttPayload.fromBurstIdHex("01020304050607zz"))
        assertNull(WalkiePttPayload.fromBurstIdHex("0x01020304050607"))
        assertNull(WalkiePttPayload.fromBurstIdHex(" 10203040506070 "))
        assertNull(WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, sequence = -1))
        assertNull(WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, sequence = 0x10000))
        assertNull(WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, flags = 0x04))
    }

    // Signing preimage & golden GROUP_MESSAGE vector

    @Test
    fun `walkiePttSigningContent has the documented layout`() {
        val pttBytes = WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = 5_000L)!!.encode()
        val preimage = GroupCrypto.walkiePttSigningContent(
            groupID = groupID,
            epoch = 7L,
            messageID = "id-1",
            timestampMs = 1L,
            pttBytes = pttBytes
        )
        val expected = "bitchat-walkie-v1".toByteArray() +
            groupID +
            byteArrayOf(0, 0, 0, 7) +
            byteArrayOf(0, 0, 0, 4) +
            "id-1".toByteArray() +
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1) +
            byteArrayOf(16) +
            pttBytes
        assertArrayEquals(expected, preimage)
    }

    @Test
    fun `signed GROUP_MESSAGE with walkiePtt round-trips and keeps golden bytes`() {
        val ptt = WalkiePttPayload.fromBurstIdHex(
            BURST_ID_HEX,
            durationMs = 4_200L,
            flags = WalkiePttPayload.FLAG_AUTOPLAY_PTT or WalkiePttPayload.FLAG_IS_FINAL,
            sequence = 1
        )!!
        val content = audioRef("voice_${BURST_ID_HEX}.m4a")
        val sealed = seal(content = content, walkiePtt = ptt)

        val envelope = GroupMessageEnvelope.decode(sealed)!!
        assertFalse(envelope.isSilentTelemetry)
        val fields = innerFields(envelope)
        assertArrayEquals(ptt.encode(), fields[0x0e])
        assertEquals(64, fields[0x0f]?.size)
        assertTrue(
            GroupCrypto.verify(
                fields.getValue(0x0f),
                GroupCrypto.walkiePttSigningContent(groupID, 7L, MESSAGE_ID, TIMESTAMP_MS, ptt.encode()),
                author.signingKey
            )
        )

        val opened = open(sealed)
        assertEquals(content, opened.content)
        assertEquals(ptt, opened.walkiePtt)
        assertEquals(MESSAGE_ID, opened.messageID)
        assertEquals(TIMESTAMP_MS, opened.timestampMs)

        // Pin deterministic sealed payload digest for fields 0x0E and 0x0F.
        assertEquals(
            "25818691a0122880d54523683c7714b6f038ee338605b72596173fd701c4c42e",
            sha256(sealed).hexEncodedString()
        )
        assertTrue(com.bitchat.android.mesh.GroupMessagePacketPolicy.hasEnvelopeShape(sealed))
    }

    @Test
    fun `walkiePtt signing failure throws SigningFailed`() {
        val ptt = WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = 1_000L)!!
        assertThrows(GroupCryptoException.SigningFailed::class.java) {
            GroupCrypto.sealMessage(
                content = audioRef("voice_${BURST_ID_HEX}.m4a"),
                messageID = MESSAGE_ID,
                senderNickname = author.nickname,
                senderSigningKey = author.signingKey,
                senderNostrBinding = null,
                timestampMs = TIMESTAMP_MS,
                groupID = groupID,
                epoch = 7L,
                key = key,
                walkiePtt = ptt,
                nonce = ByteArray(12) { it.toByte() },
                sign = { null }
            )
        }
    }

    // Fail-closed openMessage checks

    @Test
    fun `missing, tampered, wrong-signer or transplanted walkiePtt is dropped while message still opens`() {
        val ptt = WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = 2_500L)!!
        val content = audioRef("voice_${BURST_ID_HEX}.m4a")
        val original = seal(content = content, walkiePtt = ptt)

        // Missing 0x0F signature.
        val missingSig = reseal(original) { fields -> fields.filterNot { it.first == 0x0f } }
        open(missingSig).let {
            assertEquals(content, it.content)
            assertNull(it.walkiePtt)
        }

        // Tampered 0x0E bytes.
        val tamperedBytes = ptt.encode().also { it[15] = (it[15].toInt() xor 1).toByte() }
        val tampered = reseal(original) { fields ->
            fields.map { (type, value) -> type to if (type == 0x0e) tamperedBytes else value }
        }
        open(tampered).let {
            assertEquals(content, it.content)
            assertNull(it.walkiePtt)
        }

        // Signed by a stranger instead of the message author.
        val strangerSig = stranger.sign(
            GroupCrypto.walkiePttSigningContent(groupID, 7L, MESSAGE_ID, TIMESTAMP_MS, ptt.encode())
        )
        val strangerSigned = reseal(original) { fields ->
            fields.map { (type, value) -> type to if (type == 0x0f) strangerSig else value }
        }
        open(strangerSigned).let {
            assertEquals(content, it.content)
            assertNull(it.walkiePtt)
        }

        // Transplanted 0x0E/0x0F to another messageID of the same author.
        val origPttFields = innerFields(GroupMessageEnvelope.decode(original)!!)
            .filterKeys { it == 0x0e || it == 0x0f }.toList()
        val otherId = seal(content = content, messageID = "other-message-id")
        val transplantedId = reseal(otherId) { fields -> fields + origPttFields }
        open(transplantedId).let {
            assertEquals(content, it.content)
            assertNull(it.walkiePtt)
        }

        // Transplanted 0x0E/0x0F to another timestampMs.
        val otherTime = seal(content = content, timestampMs = TIMESTAMP_MS + 1_000L)
        val transplantedTime = reseal(otherTime) { fields -> fields + origPttFields }
        open(transplantedTime).let {
            assertEquals(content, it.content)
            assertNull(it.walkiePtt)
        }

        // Transplanted 0x0E/0x0F to another epoch.
        val otherEpoch = seal(content = content, epoch = 8L)
        val transplantedEpoch = reseal(otherEpoch) { fields -> fields + origPttFields }
        open(transplantedEpoch).let {
            assertEquals(content, it.content)
            assertNull(it.walkiePtt)
        }
    }

    @Test
    fun `unknown version, reserved flags, wrong sizes or mismatched burstID drop walkiePtt fail-closed`() {
        val ptt = WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = 2_500L)!!
        val content = audioRef("voice_${BURST_ID_HEX}.m4a")
        val base = seal(content = content)

        fun withSignedRawPtt(rawPtt: ByteArray): GroupMessagePlaintext {
            val sig = author.sign(
                GroupCrypto.walkiePttSigningContent(groupID, 7L, MESSAGE_ID, TIMESTAMP_MS, rawPtt)
            )
            return open(reseal(base) { fields -> fields + (0x0e to rawPtt) + (0x0f to sig) })
        }

        // Unknown version signed by the author.
        val badVersion = ptt.encode().also { it[0] = 2 }
        withSignedRawPtt(badVersion).let {
            assertEquals(content, it.content)
            assertNull(it.walkiePtt)
        }

        // Non-zero reserved flag bit signed by the author.
        val badFlags = ptt.encode().also { it[1] = 0x04 }
        withSignedRawPtt(badFlags).let {
            assertEquals(content, it.content)
            assertNull(it.walkiePtt)
        }

        // Wrong-sized 0x0E field.
        val shortPtt = ptt.encode().copyOf(15)
        withSignedRawPtt(shortPtt).let {
            assertEquals(content, it.content)
            assertNull(it.walkiePtt)
        }

        // Trailing wrong-size 0x0E does not mask the valid signed 16-byte field.
        val valid = seal(content = content, walkiePtt = ptt)
        val withTrailingBadSize = reseal(valid) { fields -> fields + (0x0e to ByteArray(3)) }
        assertEquals(ptt, open(withTrailingBadSize).walkiePtt)

        // Mismatched burstID between 0x0E and RemoteMediaReference.fileName.
        val mismatchedRef = audioRef("voice_${OTHER_BURST_ID_HEX}.m4a")
        val mismatched = seal(content = mismatchedRef, walkiePtt = ptt)
        open(mismatched).let {
            assertEquals(mismatchedRef, it.content)
            assertNull(it.walkiePtt)
        }

        // A directory cannot hide which burst the stored file will name.
        val hiddenRef = audioRef("voice_${BURST_ID_HEX}/voice_${OTHER_BURST_ID_HEX}.m4a")
        assertNull(open(seal(content = hiddenRef, walkiePtt = ptt)).walkiePtt)

        // Non-burst audio filename with valid signed 0x0E is allowed.
        val plainNameRef = audioRef("voice_note_manual.m4a")
        val plainName = seal(content = plainNameRef, walkiePtt = ptt)
        assertEquals(ptt, open(plainName).walkiePtt)
    }

    // GroupInbox & GroupMessageDelivery integration

    @Test
    fun `sendPrepared propagates walkiePtt and GroupInbox triggers onInternetWalkieVoice on fresh unabsorbed audio`() {
        val network = TestNetwork()
        val alice = network.phone(1)
        val bob = network.phone(2)
        alice.knows(bob)
        bob.knows(alice)
        listOf(alice, bob).forEach(network::connectRelays)
        alice.environment.favorites += bob.person.fingerprint
        bob.environment.favorites += alice.person.fingerprint

        val group = requireNotNull(alice.coordinator.createGroup("Crew").conversationID)
        assertTrue(alice.coordinator.invite(group, listOf(bob.person.fingerprint)).success)
        network.run()

        val ptt = WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = 3_200L)!!
        val ref = audioRef("voice_${BURST_ID_HEX}.m4a")

        assertTrue(alice.coordinator.sendPrepared("WALKIE-1", ref, group, walkiePtt = ptt))
        network.run()

        // Verify wire payload sealed by GroupMessageDelivery carries walkiePtt.
        val wirePayload = alice.environment.nostrMessages.last()
        val opened = GroupCrypto.openMessage(
            GroupMessageEnvelope.decode(wirePayload)!!,
            alice.record.key.bytes
        )
        assertEquals(ptt, opened.walkiePtt)
        assertEquals(DeliveryStatus.Sent, alice.environment.statuses["WALKIE-1"])

        // Bob has not written to the group yet, so isUnsolicitedGroup == true and viaNostr == true.
        val event = bob.environment.internetWalkieVoices.single()
        assertEquals(group, event.conversationID)
        assertEquals("Crew", event.groupName)
        assertEquals("WALKIE-1", event.message.id)
        assertEquals(BitchatMessageType.Audio, event.message.type)
        assertEquals(ptt, event.walkiePtt)
        assertTrue(event.viaNostr)
        assertTrue(event.isUnsolicitedGroup)

        // Duplicate delivery (same payload arriving again over mesh or Nostr) does NOT re-trigger.
        bob.coordinator.onMessage(wirePayload, viaNostr = false)
        bob.coordinator.onMessage(wirePayload, viaNostr = true)
        assertEquals(1, bob.environment.internetWalkieVoices.size)

        // Once Bob writes to the group, isUnsolicited becomes false.
        assertTrue(bob.coordinator.send("copy", group))
        network.run()
        val ptt2 = WalkiePttPayload.fromBurstIdHex(OTHER_BURST_ID_HEX, durationMs = 1_500L)!!
        val ref2 = audioRef("voice_${OTHER_BURST_ID_HEX}.m4a")
        assertTrue(alice.coordinator.sendPrepared("WALKIE-2", ref2, group, walkiePtt = ptt2))
        network.run()

        assertEquals(2, bob.environment.internetWalkieVoices.size)
        val second = bob.environment.internetWalkieVoices.last()
        assertEquals("WALKIE-2", second.message.id)
        assertEquals(ptt2, second.walkiePtt)
        assertTrue(second.viaNostr)
        assertFalse(second.isUnsolicitedGroup)
    }

    @Test
    fun `GroupInbox skips onInternetWalkieVoice when absorbed live, stale, non-audio or non-autoplay`() {
        val network = TestNetwork()
        val alice = network.phone(1)
        val bob = network.phone(2)
        alice.knows(bob)
        bob.knows(alice)
        network.link(alice, bob)

        val group = requireNotNull(
            alice.coordinator.createGroup("Crew", listOf(bob.person.fingerprint)).conversationID
        )
        network.run()
        val record = bob.record

        fun sealFromAlice(
            id: String,
            content: String,
            timestampMs: Long = network.nowMs,
            walkiePtt: WalkiePttPayload? = null
        ) = GroupCrypto.sealMessage(
            content = content,
            messageID = id,
            senderNickname = alice.person.nickname,
            senderSigningKey = alice.person.signingKey,
            senderNostrBinding = null,
            timestampMs = timestampMs,
            groupID = record.group.groupID,
            epoch = record.group.epoch,
            key = record.key.bytes,
            walkiePtt = walkiePtt,
            sign = alice.person::sign
        )

        val ptt = WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = 2_000L)!!
        val voiceRef = audioRef("voice_${BURST_ID_HEX}.m4a")

        // 1. Absorbed live voice: notifies, does not append, does NOT trigger onInternetWalkieVoice.
        bob.environment.heardLive += "ABSORBED-1"
        val notificationsBefore = bob.environment.notifications.size
        bob.coordinator.onMessage(
            sealFromAlice("ABSORBED-1", voiceRef, walkiePtt = ptt),
            viaNostr = false
        )
        assertTrue(bob.environment.internetWalkieVoices.isEmpty())
        assertEquals(notificationsBefore + 1, bob.environment.notifications.size)

        // 2. Stale (> 45s) audio reference: appended, but does NOT trigger onInternetWalkieVoice.
        bob.coordinator.onMessage(
            sealFromAlice(
                "STALE-1",
                voiceRef,
                timestampMs = network.nowMs - GroupInbox.WALKIE_LIVE_MAX_AGE_MS - 1L,
                walkiePtt = ptt
            ),
            viaNostr = true
        )
        assertTrue(bob.environment.internetWalkieVoices.isEmpty())
        assertTrue(bob.environment.messages[group]!!.any { it.id == "STALE-1" })

        // 3. Exact 45s boundary DOES trigger onInternetWalkieVoice (with viaNostr = false over mesh).
        bob.coordinator.onMessage(
            sealFromAlice(
                "BOUNDARY-1",
                voiceRef,
                timestampMs = network.nowMs - GroupInbox.WALKIE_LIVE_MAX_AGE_MS,
                walkiePtt = ptt
            ),
            viaNostr = false
        )
        assertEquals(1, bob.environment.internetWalkieVoices.size)
        assertEquals("BOUNDARY-1", bob.environment.internetWalkieVoices.last().message.id)
        assertFalse(bob.environment.internetWalkieVoices.last().viaNostr)

        // 4. Non-autoplay flag + non-burst filename: does NOT trigger.
        val noAutoplay = WalkiePttPayload.fromBurstIdHex(
            BURST_ID_HEX,
            durationMs = 2_000L,
            flags = WalkiePttPayload.FLAG_IS_FINAL
        )!!
        bob.coordinator.onMessage(
            sealFromAlice("NO-AUTOPLAY-1", audioRef("regular_note.m4a"), walkiePtt = noAutoplay),
            viaNostr = true
        )
        assertEquals(1, bob.environment.internetWalkieVoices.size)

        // 5. Image remote media with voice_ filename + walkiePtt: does NOT trigger.
        val imageRef = RemoteMediaReference(
            url = "https://media.example/img",
            key = "A".repeat(43),
            cipherSha256 = "a".repeat(64),
            plainSha256 = "b".repeat(64),
            mimeType = "image/jpeg",
            fileName = "voice_${BURST_ID_HEX}.jpg",
            sizeBytes = 100
        ).encode()
        bob.coordinator.onMessage(
            sealFromAlice("IMG-1", imageRef, walkiePtt = ptt),
            viaNostr = true
        )
        assertEquals(1, bob.environment.internetWalkieVoices.size)

        // 6. Legacy voice_<16hex> filename without 0x0E still triggers with walkiePtt = null.
        bob.coordinator.onMessage(
            sealFromAlice("LEGACY-1", voiceRef, walkiePtt = null),
            viaNostr = true
        )
        assertEquals(2, bob.environment.internetWalkieVoices.size)
        bob.environment.internetWalkieVoices.last().let {
            assertEquals("LEGACY-1", it.message.id)
            assertNull(it.walkiePtt)
            assertTrue(it.viaNostr)
        }
    }

    @Test
    fun `GroupInbox preserves viaNostr when a queued walkie voice waits for an invite or key`() {
        val network = TestNetwork()
        val alice = network.phone(1)
        val bob = network.phone(2)
        alice.knows(bob)
        bob.knows(alice)
        listOf(alice, bob).forEach(network::connectRelays)
        alice.environment.favorites += bob.person.fingerprint
        bob.environment.favorites += alice.person.fingerprint

        val group = requireNotNull(alice.coordinator.createGroup("Crew").conversationID)
        assertTrue(alice.coordinator.invite(group, listOf(bob.person.fingerprint)).success)
        // Grab the invite payload before Bob receives it, and let Alice's walkie message arrive first.
        val invitePayload = alice.environment.sentStates.single().payload
        val ptt = WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = 2_000L)!!
        val ref = audioRef("voice_${BURST_ID_HEX}.m4a")
        val voicePayload = GroupCrypto.sealMessage(
            content = ref,
            messageID = "QUEUED-WALKIE-1",
            senderNickname = alice.person.nickname,
            senderSigningKey = alice.person.signingKey,
            senderNostrBinding = null,
            timestampMs = network.nowMs,
            groupID = alice.record.group.groupID,
            epoch = alice.record.group.epoch,
            key = alice.record.key.bytes,
            walkiePtt = ptt,
            sign = alice.person::sign
        )

        // Message arrives over Nostr before the invite.
        bob.coordinator.onMessage(voicePayload, viaNostr = true)
        assertTrue(bob.environment.internetWalkieVoices.isEmpty())

        // Invite arrives and triggers onStateAccepted; queued message must keep viaNostr = true.
        bob.coordinator.onState(
            GroupStateSender(alice.person.fingerprint, alice.person.nostr.publicKeyHex),
            PendingState.INVITE,
            invitePayload
        )
        val delivered = bob.environment.internetWalkieVoices.single()
        assertEquals("QUEUED-WALKIE-1", delivered.message.id)
        assertEquals(ptt, delivered.walkiePtt)
        assertTrue(delivered.viaNostr)
        assertTrue(delivered.isUnsolicitedGroup)

        // Opt Bob into the group before the awaitingKey sub-case; unsolicited Nostr entries for
        // future epochs are dropped in waitForKey until the user participates.
        assertTrue(bob.coordinator.send("hi", group))
        network.run()

        // Now rotate epoch (invite Carol) and deliver epoch+1 walkie message over Nostr before key update.
        val carol = network.phone(3)
        alice.knows(carol)
        bob.knows(carol)
        carol.knows(alice, bob)
        network.connectRelays(carol)
        alice.environment.favorites += carol.person.fingerprint
        carol.environment.favorites += alice.person.fingerprint
        assertTrue(alice.coordinator.invite(group, listOf(carol.person.fingerprint)).success)
        val keyUpdateForBob = alice.environment.sentStates.last { it.to == bob.person.nostr.publicKeyHex }.payload
        val ptt2 = WalkiePttPayload.fromBurstIdHex(OTHER_BURST_ID_HEX, durationMs = 1_800L)!!
        val nextEpochVoice = GroupCrypto.sealMessage(
            content = audioRef("voice_${OTHER_BURST_ID_HEX}.m4a"),
            messageID = "QUEUED-KEY-WALKIE-2",
            senderNickname = alice.person.nickname,
            senderSigningKey = alice.person.signingKey,
            senderNostrBinding = null,
            timestampMs = network.nowMs,
            groupID = alice.record.group.groupID,
            epoch = alice.record.group.epoch,
            key = alice.record.key.bytes,
            walkiePtt = ptt2,
            sign = alice.person::sign
        )
        bob.coordinator.onMessage(nextEpochVoice, viaNostr = true)
        assertEquals(1, bob.environment.internetWalkieVoices.size)

        bob.coordinator.onState(
            GroupStateSender(alice.person.fingerprint, alice.person.nostr.publicKeyHex),
            PendingState.KEY_UPDATE,
            keyUpdateForBob
        )
        assertEquals(2, bob.environment.internetWalkieVoices.size)
        val afterKey = bob.environment.internetWalkieVoices.last()
        assertEquals("QUEUED-KEY-WALKIE-2", afterKey.message.id)
        assertEquals(ptt2, afterKey.walkiePtt)
        assertTrue(afterKey.viaNostr)
    }

    @Test
    fun `explicit autoplay off and rejected extensions fail closed without filename fallback`() {
        val network = TestNetwork()
        val alice = network.phone(1)
        val bob = network.phone(2)
        alice.knows(bob)
        bob.knows(alice)
        network.link(alice, bob)
        val group = alice.coordinator.createGroup("Crew", listOf(bob.person.fingerprint)).conversationID!!
        network.run()

        // 1. Valid signed 0x0E with FLAG_AUTOPLAY_PTT cleared must NOT autoplay even with voice_<burstID>.m4a.
        val noAutoplay = WalkiePttPayload.fromBurstIdHex(
            BURST_ID_HEX,
            durationMs = 2_000L,
            flags = WalkiePttPayload.FLAG_IS_FINAL
        )!!
        val explicitOffPayload = GroupCrypto.sealMessage(
            content = audioRef("voice_${BURST_ID_HEX}.m4a"),
            messageID = "WALKIE-NO-AUTOPLAY",
            senderNickname = alice.person.nickname,
            senderSigningKey = alice.person.signingKey,
            senderNostrBinding = null,
            timestampMs = network.nowMs,
            groupID = alice.record.group.groupID,
            epoch = alice.record.group.epoch,
            key = alice.record.key.bytes,
            walkiePtt = noAutoplay,
            sign = alice.person::sign
        )
        bob.coordinator.onMessage(explicitOffPayload, viaNostr = true)
        assertTrue(bob.environment.internetWalkieVoices.isEmpty())
        assertEquals(1, bob.texts(group).size)

        // 2. Tampered 0x0E/0x0F extension on voice_<burstID>.m4a must fail closed (no filename fallback).
        val validPtt = WalkiePttPayload.fromBurstIdHex(OTHER_BURST_ID_HEX, durationMs = 2_000L)!!
        val signedPayload = GroupCrypto.sealMessage(
            content = audioRef("voice_${OTHER_BURST_ID_HEX}.m4a"),
            messageID = "WALKIE-BAD-SIG",
            senderNickname = alice.person.nickname,
            senderSigningKey = alice.person.signingKey,
            senderNostrBinding = null,
            timestampMs = network.nowMs,
            groupID = alice.record.group.groupID,
            epoch = alice.record.group.epoch,
            key = alice.record.key.bytes,
            walkiePtt = validPtt,
            sign = alice.person::sign
        )
        val envelope = GroupMessageEnvelope.decode(signedPayload)!!
        val aad = alice.record.group.groupID + GroupTlv.epochData(alice.record.group.epoch)
        val cipher = javax.crypto.Cipher.getInstance("ChaCha20-Poly1305")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(alice.record.key.bytes, "ChaCha20"),
            javax.crypto.spec.IvParameterSpec(envelope.nonce)
        )
        cipher.updateAAD(aad)
        val innerFields = GroupTlv.parse(cipher.doFinal(envelope.ciphertext))!!.map { field ->
            if (field.type == 0x0f) {
                field.type to field.value.copyOf().also { it[0] = (it[0].toInt() xor 0xff).toByte() }
            } else {
                field.type to field.value
            }
        }
        val encryptCipher = javax.crypto.Cipher.getInstance("ChaCha20-Poly1305")
        encryptCipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(alice.record.key.bytes, "ChaCha20"),
            javax.crypto.spec.IvParameterSpec(envelope.nonce)
        )
        encryptCipher.updateAAD(aad)
        val tampered = GroupMessageEnvelope(
            envelope.groupID,
            envelope.epoch,
            envelope.nonce,
            encryptCipher.doFinal(GroupTlv.encode(innerFields))
        ).encode()

        val openedTampered = GroupCrypto.openMessage(
            GroupMessageEnvelope.decode(tampered)!!,
            alice.record.key.bytes
        )
        assertNull(openedTampered.walkiePtt)
        assertTrue(openedTampered.hasWalkiePttExtension)

        bob.coordinator.onMessage(tampered, viaNostr = true)
        assertTrue(bob.environment.internetWalkieVoices.isEmpty())
        assertEquals(2, bob.texts(group).size)
    }

    @Test
    fun `inbox triggers internet recovery when an absorbed BLE burst was incomplete`() {
        val network = TestNetwork()
        val alice = network.phone(1)
        val bob = network.phone(2)
        alice.knows(bob)
        bob.knows(alice)
        network.link(alice, bob)
        alice.coordinator.createGroup("Crew", listOf(bob.person.fingerprint)).conversationID!!
        network.run()

        val ptt = WalkiePttPayload.fromBurstIdHex(BURST_ID_HEX, durationMs = 2_400L)!!
        bob.environment.heardLiveIncomplete += "INCOMPLETE-BLE-NOTE"
        val payload = GroupCrypto.sealMessage(
            content = audioRef("voice_${BURST_ID_HEX}.m4a"),
            messageID = "INCOMPLETE-BLE-NOTE",
            senderNickname = alice.person.nickname,
            senderSigningKey = alice.person.signingKey,
            senderNostrBinding = null,
            timestampMs = network.nowMs,
            groupID = alice.record.group.groupID,
            epoch = alice.record.group.epoch,
            key = alice.record.key.bytes,
            walkiePtt = ptt,
            sign = alice.person::sign
        )

        bob.coordinator.onMessage(payload, viaNostr = true)

        val recovered = bob.environment.internetWalkieVoices.single()
        assertEquals("INCOMPLETE-BLE-NOTE", recovered.message.id)
        assertEquals(ptt, recovered.walkiePtt)
        assertTrue(recovered.viaNostr)
        assertEquals(alice.person.fingerprint, recovered.senderFingerprint)
    }

    @Test
    fun unsolicitedGroupWithholdsNonFavoriteWalkieAutoDownloadEvenWhenTuned() {
        assertFalse(
            GroupVoice.allowsDownloadWithoutFavorite(
                isUnsolicitedGroup = true,
                isWalkieTunedToGroup = true
            )
        )
        assertFalse(
            GroupVoice.allowsDownloadWithoutFavorite(
                isUnsolicitedGroup = true,
                isWalkieTunedToGroup = false
            )
        )
        assertFalse(
            GroupVoice.allowsDownloadWithoutFavorite(
                isUnsolicitedGroup = false,
                isWalkieTunedToGroup = false
            )
        )
        assertTrue(
            GroupVoice.allowsDownloadWithoutFavorite(
                isUnsolicitedGroup = false,
                isWalkieTunedToGroup = true
            )
        )
    }

    @Test
    fun oversizedDeclaredWalkieDurationSuppressesAutoplay() {
        val network = TestNetwork()
        val alice = network.phone(1)
        val bob = network.phone(2)
        alice.knows(bob)
        bob.knows(alice)
        network.link(alice, bob)
        val group = alice.coordinator.createGroup("Trail", listOf(bob.person.fingerprint)).conversationID!!
        network.run()

        val oversizedPtt = WalkiePttPayload.fromBurstIdHex(
            BURST_ID_HEX,
            durationMs = GroupInbox.WALKIE_MAX_AUTOPLAY_DURATION_MS + 1L
        )!!
        val payload = GroupCrypto.sealMessage(
            content = audioRef("voice_${BURST_ID_HEX}.m4a"),
            messageID = "OVERSIZE-WALKIE-NOTE",
            senderNickname = alice.person.nickname,
            senderSigningKey = alice.person.signingKey,
            senderNostrBinding = null,
            timestampMs = network.nowMs,
            groupID = alice.record.group.groupID,
            epoch = alice.record.group.epoch,
            key = alice.record.key.bytes,
            walkiePtt = oversizedPtt,
            sign = alice.person::sign
        )

        bob.coordinator.onMessage(payload, viaNostr = true)

        assertTrue(bob.environment.internetWalkieVoices.isEmpty())
        assertEquals(1, bob.texts(group).size)
    }

    // Helpers

    private fun audioRef(fileName: String): String = RemoteMediaReference(
        url = "https://media.example/stored",
        key = "A".repeat(43),
        cipherSha256 = "a".repeat(64),
        plainSha256 = "b".repeat(64),
        mimeType = "audio/mp4",
        fileName = fileName,
        sizeBytes = 1_234
    ).encode()

    private fun seal(
        content: String,
        walkiePtt: WalkiePttPayload? = null,
        messageID: String = MESSAGE_ID,
        timestampMs: Long = TIMESTAMP_MS,
        epoch: Long = 7L
    ) = GroupCrypto.sealMessage(
        content = content,
        messageID = messageID,
        senderNickname = author.nickname,
        senderSigningKey = author.signingKey,
        senderNostrBinding = null,
        timestampMs = timestampMs,
        groupID = groupID,
        epoch = epoch,
        key = key,
        walkiePtt = walkiePtt,
        nonce = ByteArray(12) { it.toByte() },
        sign = author::sign
    )

    private fun open(payload: ByteArray) =
        GroupCrypto.openMessage(GroupMessageEnvelope.decode(payload)!!, key)

    private fun innerFields(envelope: GroupMessageEnvelope): Map<Int, ByteArray> =
        GroupTlv.parse(crypt(false, envelope.nonce, aad(envelope.epoch), envelope.ciphertext))!!
            .associate { it.type to it.value }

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
        const val MESSAGE_ID = "walkie-test-message"
        const val TIMESTAMP_MS = 1_700_000_000_123L
        const val BURST_ID_HEX = "0102030405060708"
        const val OTHER_BURST_ID_HEX = "aabbccddeeff0011"
    }
}
