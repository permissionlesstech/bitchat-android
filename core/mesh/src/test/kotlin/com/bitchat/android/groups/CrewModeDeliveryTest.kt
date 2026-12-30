package com.bitchat.android.groups

import com.bitchat.android.model.DeliveryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Crew Mode pins and check-ins between simulated phones running the real group logic.
 * Every coordinate is synthetic, near 0°/0°.
 */
class CrewModeDeliveryTest {
    private val network = TestNetwork()
    private val alice = network.phone(1)
    private val bob = network.phone(2)
    private val carol = network.phone(3)
    private val dave = network.phone(4)
    private val pin = CrewLocationBeacon.of(0.0001, -0.0002, accuracyMeters = 8, batteryPercent = 70)!!

    init {
        listOf(alice, bob, carol, dave).forEach { it.knows(alice, bob, carol, dave) }
    }

    @Test
    fun `a pin reaches each member's radar without a chat message`() {
        val group = trip(bob, carol)
        val writes = alice.outboxVault.writes
        val notifications = bob.environment.notifications.size

        assertTrue(alice.coordinator.sendCrewLocation(group, pin))
        network.run()

        listOf(bob, carol).forEach { member ->
            val received = member.crewRadar.activePins(group).single()
            assertEquals(alice.fingerprint, received.fingerprint)
            assertEquals(alice.person.nickname, received.nickname)
            assertEquals(pin, received.location?.value)
            assertNull(received.checkIn?.value)
            assertTrue(member.texts(group).isEmpty())
        }
        assertEquals(notifications, bob.environment.notifications.size)
        assertTrue(bob.environment.crewCheckInNotifications.isEmpty())
        // Our own radar shows what we sent.
        assertEquals(pin, alice.crewRadar.activePins(group).single().location?.value)
        val rawBroadcast = alice.environment.broadcasts.last()
        val envelope = GroupMessageEnvelope.decode(rawBroadcast)!!
        assertTrue(envelope.isSilentTelemetry)
        // Live pins omit the 169-byte Nostr binding so the full BLE packet fits below 512 bytes.
        assertNull(GroupCrypto.openMessage(envelope, alice.record.key.bytes).senderNostrPubkeyHex)
        assertTrue(
            "Expected silent pin payload <= 460 bytes so it stays unfragmented on BLE, was ${rawBroadcast.size}",
            rawBroadcast.size <= 460
        )
        assertFalse(alice.environment.gossipRecorded.last())
        assertTrue(alice.texts(group).isEmpty())
        assertNothingStored(writes)
    }

    @Test
    fun `a pin is sent once and never offered again`() {
        val group = trip(bob)
        network.unlink(alice, bob)
        val writes = alice.outboxVault.writes

        assertTrue(alice.coordinator.sendCrewLocation(group, pin))
        network.run()
        network.link(alice, bob)
        alice.coordinator.flush()
        network.run()
        network.advance(60 * 60 * 1000L)

        assertTrue(bob.crewRadar.activePins(group).isEmpty())
        assertNothingStored(writes)
    }

    @Test
    fun `a pin goes to each relay route once, without retries`() {
        listOf(alice, bob).forEach(network::connectRelays)
        alice.environment.favorites += bob.fingerprint
        bob.environment.favorites += alice.fingerprint
        val group = requireNotNull(alice.coordinator.createGroup("Trip").conversationID)
        assertTrue(alice.coordinator.invite(group, listOf(bob.fingerprint)).success)
        network.run()
        val sent = alice.environment.nostrMessages.size
        val writes = alice.outboxVault.writes

        network.relaysAccept = false
        assertTrue(alice.coordinator.sendCrewLocation(group, pin))
        network.run()
        network.advance(60 * 60 * 1000L)
        assertEquals(sent + 1, alice.environment.nostrMessages.size)
        assertTrue(bob.crewRadar.activePins(group).isEmpty())

        network.relaysAccept = true
        assertTrue(alice.coordinator.sendCrewLocation(group, pin))
        network.run()
        assertEquals(pin, bob.crewRadar.activePins(group).single().location?.value)
        assertNothingStored(writes)
    }

    @Test
    fun `a live pin meant for the mesh only stays off the relays`() {
        listOf(alice, bob).forEach(network::connectRelays)
        alice.environment.favorites += bob.fingerprint
        bob.environment.favorites += alice.fingerprint
        val group = requireNotNull(alice.coordinator.createGroup("Trip").conversationID)
        assertTrue(alice.coordinator.invite(group, listOf(bob.fingerprint)).success)
        network.run()
        // Over the relays when asked: this route works.
        val before = alice.environment.nostrMessages.size
        assertTrue(alice.coordinator.sendCrewLocation(group, pin))
        assertEquals(before + 1, alice.environment.nostrMessages.size)
        val sent = alice.environment.nostrMessages.size
        val broadcasts = alice.environment.broadcasts.size

        assertTrue(alice.coordinator.sendCrewLocation(group, pin, viaRelays = false))
        network.run()

        assertEquals(sent, alice.environment.nostrMessages.size)
        assertEquals(broadcasts + 1, alice.environment.broadcasts.size)
    }

    @Test
    fun `a check-in with a pin waiting on relays that drop is marked as not delivered`() {
        listOf(alice, bob).forEach(network::connectRelays)
        alice.environment.favorites += bob.fingerprint
        bob.environment.favorites += alice.fingerprint
        val group = requireNotNull(alice.coordinator.createGroup("Trip").conversationID)
        assertTrue(alice.coordinator.invite(group, listOf(bob.fingerprint)).success)
        network.run()
        val text = "✅ Safe · 70%"

        assertTrue(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SAFE, pin))
        assertEquals(DeliveryStatus.Sending, alice.status(text))

        // The relays go away before they answer, and the check-in is never retried.
        network.disconnectRelays(alice)
        assertEquals(
            DeliveryStatus.Failed(alice.environment.text(GroupText.MESSAGE_NOT_DELIVERED)),
            alice.status(text)
        )
        network.connectRelays(alice)
        network.run()
        assertTrue(alice.status(text) is DeliveryStatus.Failed)
    }

    @Test
    fun `a check-in without a pin is queued like a message`() {
        val group = trip(bob)
        network.unlink(alice, bob)

        assertTrue(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SAFE, location = null))
        assertTrue(alice.environment.gossipRecorded.last())
        network.run()
        assertEquals(DeliveryStatus.Sending, alice.status("✅ Safe"))
        assertEquals(1, alice.outbox.messages.size)

        network.link(alice, bob)
        assertEquals(listOf("✅ Safe"), bob.texts(group))
        val received = bob.crewRadar.activePins(group).single()
        assertEquals(CrewCheckInPayload(CrewCheckInStatus.SAFE), received.checkIn?.value)
        assertNull(received.location?.value)
        assertEquals(DeliveryStatus.Sent, alice.status("✅ Safe"))
        assertEquals(
            listOf(
                CrewCheckInNotification(
                    conversationID = group,
                    groupName = "Trip",
                    senderNickname = alice.person.nickname,
                    senderFingerprint = alice.fingerprint,
                    checkIn = CrewCheckInPayload(CrewCheckInStatus.SAFE),
                    hasLocation = false
                )
            ),
            bob.environment.crewCheckInNotifications
        )
        assertTrue(bob.environment.notifications.isEmpty())
    }

    @Test
    fun `expired queued check-ins do not fire dedicated radar alerts`() {
        val group = trip(bob)
        network.unlink(alice, bob)

        assertTrue(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, location = null))
        network.run()

        // Advance past CHECK_IN_TTL_MS (30 min) before the queued message arrives.
        network.advance(CrewRadarStore.CHECK_IN_TTL_MS + 60_000L)
        network.link(alice, bob)

        // The message still lands in conversation history, but must not fire an urgent radar alert
        // when the check-in has already expired from CrewRadarStore.
        assertEquals(listOf("🆘 SOS — Need immediate assistance"), bob.texts(group))
        assertTrue(bob.crewRadar.activePins(group).isEmpty())
        assertTrue(bob.environment.crewCheckInNotifications.isEmpty())
        assertEquals(1, bob.environment.notifications.size)
    }

    @Test
    fun `a check-in with a pin shows its text and is never queued`() {
        val group = trip(bob)
        val writes = alice.outboxVault.writes
        val text = "🆘 SOS — Need immediate assistance · 70%"

        assertTrue(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, pin))
        network.run()

        assertEquals(listOf(text), alice.texts(group))
        assertEquals(DeliveryStatus.Sent, alice.status(text))
        assertEquals(listOf(text), bob.texts(group))
        assertEquals(
            listOf(
                CrewCheckInNotification(
                    conversationID = group,
                    groupName = "Trip",
                    senderNickname = alice.person.nickname,
                    senderFingerprint = alice.fingerprint,
                    checkIn = CrewCheckInPayload(CrewCheckInStatus.SOS, 70),
                    hasLocation = true
                )
            ),
            bob.environment.crewCheckInNotifications
        )
        assertTrue(bob.environment.notifications.isEmpty())
        val received = bob.crewRadar.activePins(group).single()
        assertEquals(pin, received.location?.value)
        assertEquals(CrewCheckInPayload(CrewCheckInStatus.SOS, 70), received.checkIn?.value)
        val rawCheckInBroadcast = alice.environment.broadcasts.last()
        val checkInEnvelope = GroupMessageEnvelope.decode(rawCheckInBroadcast)!!
        assertFalse(checkInEnvelope.isSilentTelemetry)
        assertNull(GroupCrypto.openMessage(checkInEnvelope, alice.record.key.bytes).senderNostrPubkeyHex)
        assertTrue(
            "Expected located check-in payload <= 460 bytes so urgent SOS stays unfragmented on BLE, was ${rawCheckInBroadcast.size}",
            rawCheckInBroadcast.size <= 460
        )
        assertFalse(alice.environment.gossipRecorded.last())
        assertNothingStored(writes)
    }

    @Test
    fun `a textless check-in still notifies once`() {
        val group = trip(bob)
        val record = bob.record
        val payload = GroupCrypto.sealMessage(
            content = "",
            messageID = "checkin-textless-1",
            senderNickname = alice.person.nickname,
            senderSigningKey = alice.person.signingKey,
            senderNostrBinding = null,
            timestampMs = network.nowMs,
            groupID = record.group.groupID,
            epoch = record.group.epoch,
            key = record.key.bytes,
            crew = CrewTelemetry(
                location = pin,
                checkIn = CrewCheckInPayload(CrewCheckInStatus.NEED_HELP, 70)
            ),
            sign = alice.person::sign
        )

        bob.coordinator.onMessage(payload, viaNostr = false)
        bob.coordinator.onMessage(payload, viaNostr = false)
        assertEquals(1, bob.environment.crewCheckInNotifications.size)
        assertEquals(CrewCheckInStatus.NEED_HELP, bob.environment.crewCheckInNotifications.single().checkIn.status)
        assertTrue(bob.texts(group).isEmpty())
    }

    @Test
    fun `check-ins are passed on while the group is open, other messages are not`() {
        val group = trip(bob)
        bob.environment.openConversation = group

        assertTrue(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, location = null))
        assertTrue(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SAFE, location = null))
        network.run()

        assertEquals(
            listOf(CrewCheckInStatus.SOS, CrewCheckInStatus.SAFE),
            bob.environment.crewCheckInNotifications.map { it.checkIn.status }
        )
        assertTrue(bob.environment.notifications.isEmpty())
    }

    @Test
    fun `an SOS that arrives after a newer check-in raises no alert`() {
        val group = trip(bob)
        val record = bob.record
        fun receive(status: CrewCheckInStatus, timestampMs: Long) = bob.coordinator.onMessage(
            GroupCrypto.sealMessage(
                content = status.fallbackText(null),
                messageID = "checkin-${status.name}",
                senderNickname = alice.person.nickname,
                senderSigningKey = alice.person.signingKey,
                senderNostrBinding = null,
                timestampMs = timestampMs,
                groupID = record.group.groupID,
                epoch = record.group.epoch,
                key = record.key.bytes,
                crew = CrewTelemetry(location = null, checkIn = CrewCheckInPayload(status)),
                sign = alice.person::sign
            ),
            viaNostr = false
        )

        receive(CrewCheckInStatus.SAFE, network.nowMs)
        receive(CrewCheckInStatus.SOS, network.nowMs - 60_000L)

        assertEquals(
            listOf(CrewCheckInStatus.SAFE),
            bob.environment.crewCheckInNotifications.map { it.checkIn.status }
        )
        // It is still a message that was not seen yet.
        assertEquals(2, bob.texts(group).size)
        assertEquals(1, bob.environment.notifications.size)
    }

    @Test
    fun `a check-in with a pin that reaches nobody is marked as not delivered`() {
        val group = trip(bob)
        network.unlink(alice, bob)
        val text = "⚠️ Need help · 70%"

        assertFalse(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.NEED_HELP, pin))
        network.run()

        assertEquals(
            DeliveryStatus.Failed(alice.environment.text(GroupText.MESSAGE_NOT_DELIVERED)),
            alice.status(text)
        )
        assertTrue(alice.crewRadar.activePins(group).isEmpty())
        assertTrue(alice.outbox.messages.isEmpty())
    }

    @Test
    fun `blocked members and Nostr keys skip pins and check-ins`() {
        val group = network.relayTrip(alice, bob, carol)
        alice.environment.blocked += bob.fingerprint
        network.link(alice, bob)
        val broadcastsBefore = alice.environment.broadcasts.size
        val nostrBefore = alice.environment.nostrMessages.size
        assertEquals(
            CrewPinDispatch(accepted = true, sentOverRelays = false),
            alice.coordinator.sendCrewLocationDetailed(group, pin, viaRelays = false)
        )
        assertTrue(alice.coordinator.sendCrewLocation(group, pin))
        assertTrue(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, pin))
        network.run()
        assertEquals(broadcastsBefore, alice.environment.broadcasts.size)
        assertEquals(nostrBefore + 2, alice.environment.nostrMessages.size)
        assertEquals(1, carol.texts(group).size)
        assertTrue(bob.texts(group).isEmpty())

        network.disconnectRelays(alice)
        assertFalse(alice.coordinator.sendCrewLocation(group, pin))
        assertFalse(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, pin))
        network.connectRelays(alice)

        network.unlink(alice, bob)
        alice.environment.blocked.clear()
        alice.environment.blockedNostrPubkeys += bob.person.nostr.publicKeyHex.lowercase()
        assertTrue(alice.coordinator.sendCrewLocation(group, pin))
        network.run()
        assertEquals(nostrBefore + 3, alice.environment.nostrMessages.size)
        assertTrue(bob.crewRadar.activePins(group).isEmpty())

        alice.environment.blockedNostrPubkeys.clear()
        alice.environment.blocked += listOf(bob.fingerprint, carol.fingerprint)
        assertFalse(alice.coordinator.sendCrewLocation(group, pin))
        assertFalse(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, pin))
        assertFalse(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SAFE, location = null))
        network.run()
        assertEquals(nostrBefore + 3, alice.environment.nostrMessages.size)
        assertTrue(alice.status("✅ Safe") is DeliveryStatus.Failed)
    }

    @Test
    fun `blocking a member mid-flight cancels pin and check-in delivery`() {
        val group = network.relayTrip(alice, bob, carol)
        assertTrue(alice.coordinator.sendCrewLocation(group, pin))
        assertTrue(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, pin))
        alice.environment.blocked += bob.fingerprint
        network.run()
        assertEquals(pin, carol.crewRadar.activePins(group).single().location?.value)
        assertEquals(1, carol.texts(group).size)
        assertTrue(bob.crewRadar.activePins(group).isEmpty())
        assertTrue(bob.texts(group).isEmpty())

        assertTrue(alice.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.NEED_HELP, pin))
        alice.environment.blocked += carol.fingerprint
        network.run()
        val failed = alice.environment.messages.getValue(group).last()
        assertEquals(
            DeliveryStatus.Failed(alice.environment.text(GroupText.MESSAGE_NOT_DELIVERED)),
            alice.environment.statuses[failed.id] ?: failed.deliveryStatus
        )
    }

    @Test
    fun `only members count, and not when blocked, from the future or echoed back`() {
        val group = trip(bob)
        val record = bob.record
        fun receive(author: TestPerson, timestampMs: Long = network.nowMs) {
            bob.coordinator.onMessage(
                GroupCrypto.sealMessage(
                    "", "pin-${author.number}-$timestampMs", author.nickname, author.signingKey,
                    null, timestampMs, record.group.groupID, record.group.epoch, record.key.bytes,
                    crew = CrewTelemetry(pin, null), sign = author::sign
                ),
                viaNostr = false
            )
        }
        receive(dave.person)
        receive(bob.person)
        receive(alice.person, network.nowMs + 120_001)
        bob.environment.blocked += alice.fingerprint
        receive(alice.person)
        assertTrue(bob.crewRadar.pins.value.isEmpty())

        bob.environment.blocked -= alice.fingerprint
        receive(alice.person)
        assertEquals(alice.fingerprint, bob.crewRadar.activePins(group).single().fingerprint)
    }

    @Test
    fun `pins expire on the receiving phone`() {
        val group = trip(bob)
        alice.coordinator.sendCrewLocation(group, pin)
        network.run()
        network.nowMs += pin.ttlSeconds * 1000L
        assertTrue(bob.crewRadar.activePins(group).isEmpty())
    }

    @Test
    fun `removed members, left groups and a panic wipe take their pins along`() {
        val group = trip(bob, carol)
        network.link(bob, carol)
        carol.coordinator.sendCrewLocation(group, pin)
        alice.coordinator.sendCrewLocation(group, pin)
        network.run()
        assertEquals(setOf(alice.fingerprint, carol.fingerprint), bob.crewRadar.pins.value[group]?.keys)
        bob.crewRadar.startSharing(group, CrewShareDuration.UNTIL_STOPPED)

        // Alice removes Carol: everyone else drops Carol's pin, and Carol loses the group.
        carol.crewRadar.startSharing(group, CrewShareDuration.UNTIL_STOPPED)
        assertTrue(alice.coordinator.remove(group, carol.fingerprint).success)
        network.run()
        assertEquals(setOf(alice.fingerprint), bob.crewRadar.pins.value[group]?.keys)
        assertEquals(setOf(alice.fingerprint), alice.crewRadar.pins.value[group]?.keys)
        assertNull(carol.crewRadar.pins.value[group])
        assertFalse(carol.crewRadar.isSharing(group))

        assertTrue(bob.coordinator.leave(group).success)
        assertNull(bob.crewRadar.pins.value[group])
        assertFalse(bob.crewRadar.isSharing(group))

        alice.crewRadar.startSharing(group, CrewShareDuration.UNTIL_STOPPED)
        assertTrue(alice.coordinator.wipe())
        assertTrue(alice.crewRadar.pins.value.isEmpty())
        assertTrue(alice.crewRadar.sharing.value.isEmpty())
    }

    private val TestPhone.fingerprint get() = person.fingerprint

    /** Nothing was written to the outbox, in memory or on disk. */
    private fun assertNothingStored(writesBefore: Int) {
        assertTrue(alice.outbox.messages.isEmpty())
        assertEquals(writesBefore, alice.outboxVault.writes)
    }

    /** A group founded by Alice with everyone in range of her. */
    private fun trip(vararg members: TestPhone): String {
        members.forEach { network.link(alice, it) }
        val group = alice.coordinator.createGroup("Trip", members.map { it.fingerprint })
        network.run()
        members.forEach { assertEquals(alice.group.peerID, it.group.peerID) }
        return requireNotNull(group.conversationID)
    }
}
