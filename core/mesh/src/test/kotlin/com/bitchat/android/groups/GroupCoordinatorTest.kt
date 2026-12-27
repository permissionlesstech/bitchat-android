package com.bitchat.android.groups

import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.RemoteMediaReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Several simulated phones that run the real group logic against each other. */
class GroupCoordinatorTest {
    private val network = TestNetwork()
    private val alice = network.phone(1)
    private val bob = network.phone(2)
    private val carol = network.phone(3)
    private val dave = network.phone(4)

    init {
        listOf(alice, bob, carol, dave).forEach { it.knows(alice, bob, carol, dave) }
    }

    // Membership

    @Test
    fun `invited people join in one epoch and can talk both ways`() {
        val group = trip(bob, carol)

        assertEquals(2, alice.group.epoch)
        listOf(bob, carol).forEach {
            assertSameGroup(alice, it)
            assertEquals(1, it.environment.systemMessages.size)
            assertEquals(
                listOf(
                    GroupInviteNotification(
                        group,
                        "Trip",
                        text(GroupText.JOINED, "Trip", alice.person.nickname)
                    )
                ),
                it.environment.groupInviteNotifications
            )
        }
        assertTrue(alice.record.pending.isEmpty())

        send(alice, "hello")
        send(bob, "hi")
        assertEquals(listOf("hello", "hi"), alice.texts(group))
        assertEquals(listOf("hello", "hi"), bob.texts(group))
        // Bob and Carol are not in range of each other.
        assertEquals(listOf("hello"), carol.texts(group))
        assertEquals(listOf("hello"), carol.environment.notifications)
        // Reconnecting does not duplicate the invite notification.
        network.unlink(alice, carol)
        network.link(alice, carol)
        assertEquals(1, carol.environment.groupInviteNotifications.size)
    }

    @Test
    fun `only people with confirmed support can be invited`() {
        val group = created()
        network.link(alice, bob)
        listOf(
            GroupSupport.UNSUPPORTED to GroupText.NOT_SUPPORTED,
            GroupSupport.UNKNOWN to GroupText.SUPPORT_UNKNOWN
        ).forEach { (support, message) ->
            alice.environment.groupSupport[bob.fingerprint] = support
            val result = alice.coordinator.invite(group, listOf(bob.fingerprint))
            assertFalse(result.success)
            assertEquals(text(message, bob.person.nickname), result.message)
        }
        val unreachable = alice.coordinator.invite(group, listOf(carol.fingerprint))
        assertEquals(text(GroupText.NOT_REACHABLE, carol.person.nickname), unreachable.message)
        assertEquals(1, alice.group.epoch)
        assertTrue(alice.environment.sentStates.isEmpty())
    }

    @Test
    fun `group support follows capabilities and announcements`() {
        assertEquals(GroupSupport.UNKNOWN, GroupSupport.from(null, false))
        assertEquals(GroupSupport.UNSUPPORTED, GroupSupport.from(null, true))
        assertEquals(
            GroupSupport.UNSUPPORTED, GroupSupport.from(PeerCapabilities.PRIVATE_MEDIA, false)
        )
        assertEquals(GroupSupport.SUPPORTED, GroupSupport.from(PeerCapabilities.GROUPS, false))
    }

    @Test
    fun `a shared nickname needs a suffix`() {
        val group = created()
        network.link(alice, bob)
        network.link(alice, carol)
        val same = alice.environment.contacts().filter { it.isOnMesh }
        val selector = MemberSelector.parse("@sam#${same[0].fingerprint.takeLast(8)}")!!
        assertTrue(selector.matches("Sam", same[0].fingerprint))
        assertFalse(selector.matches("Sam", same[1].fingerprint))
        assertTrue(MemberSelector.parse("sam")!!.matches("sam", same[1].fingerprint))
        assertNull(MemberSelector.parse("@sam#zz"))
        assertNull(MemberSelector.parse("@"))

        assertTrue(alice.coordinator.inviteByName(group, "@${bob.person.nickname}").success)
        assertFalse(alice.coordinator.inviteByName(group, "@nobody").success)
        assertTrue(alice.coordinator.removeByName(group, bob.person.nickname).success)
        assertEquals(1, alice.group.members.size)
    }

    @Test
    fun `members without admin rights cannot change the group`() {
        val group = trip(bob, carol)
        val before = bob.group
        val refusal = text(GroupText.ADMINS_ONLY)
        assertEquals(refusal, bob.coordinator.remove(group, carol.fingerprint).message)
        assertEquals(refusal, bob.coordinator.invite(group, listOf(dave.fingerprint)).message)
        assertEquals(refusal, bob.coordinator.setAdmin(group, bob.fingerprint, true).message)
        assertEquals(before, bob.group)
    }

    @Test
    fun `a removed member is told and cannot read on`() {
        val group = trip(bob, carol)
        val oldKey = alice.record.key

        assertTrue(alice.coordinator.remove(group, bob.fingerprint).success)
        network.run()

        assertTrue(bob.store.groups.value.isEmpty())
        assertEquals(
            text(GroupText.REMOVED_FROM, "Trip"), bob.environment.systemMessages.last()
        )
        assertEquals(
            listOf(GroupRemovedNotification(group, "Trip")),
            bob.environment.groupRemovedNotifications
        )
        assertEquals(3, carol.group.epoch)
        // The notice for the removed member must reveal neither key.
        val notice = alice.environment.sentStates.last {
            it.to == bob.environment.myPeerID
        }.let { GroupStatePayload.decode(it.payload)!! }
        assertNotEquals(alice.record.key, GroupKey(notice.key))
        assertNotEquals(oldKey, GroupKey(notice.key))
        assertFalse(notice.group.isMember(bob.fingerprint))

        send(alice, "without bob")
        assertTrue(bob.texts(group).isEmpty())
        assertEquals(listOf("without bob"), carol.texts(group))
    }

    @Test
    fun `the founder cannot be removed or demoted`() {
        val group = trip(bob)
        assertTrue(alice.coordinator.setAdmin(group, bob.fingerprint, true).success)
        network.run()
        assertFalse(bob.coordinator.remove(group, alice.fingerprint).success)
        assertFalse(bob.coordinator.setAdmin(group, alice.fingerprint, false).success)
        assertTrue(bob.group.isAdmin(alice.fingerprint))
    }

    @Test
    fun `a co-admin can invite and remove, and loses that right when demoted`() {
        val group = trip(bob, carol)
        network.link(bob, carol)
        network.link(bob, dave)
        assertTrue(alice.coordinator.setAdmin(group, bob.fingerprint, true).success)
        network.run()
        assertEquals(
            listOf(GroupAdminNotification(group, "Trip", isNowAdmin = true)),
            bob.environment.groupAdminNotifications
        )

        assertTrue(bob.coordinator.invite(group, listOf(dave.fingerprint)).success)
        network.run()
        listOf(alice, bob, carol, dave).forEach { assertEquals(4, it.group.members.size) }
        assertEquals(alice.fingerprint, dave.group.creatorFingerprint)
        assertTrue(dave.group.isAdmin(bob.fingerprint))

        assertTrue(bob.coordinator.remove(group, carol.fingerprint).success)
        network.run()
        assertTrue(carol.store.groups.value.isEmpty())
        assertEquals(bob.record.key, alice.record.key)

        assertTrue(alice.coordinator.setAdmin(group, bob.fingerprint, false).success)
        network.run()
        assertFalse(bob.coordinator.remove(group, dave.fingerprint).success)
        assertEquals(
            listOf(
                GroupAdminNotification(group, "Trip", isNowAdmin = true),
                GroupAdminNotification(group, "Trip", isNowAdmin = false)
            ),
            bob.environment.groupAdminNotifications
        )
    }

    @Test
    fun `someone who left stays out until a new invite`() {
        val group = trip(bob, carol)
        assertTrue(bob.coordinator.leave(group).success)
        assertTrue(bob.store.groups.value.isEmpty())

        assertTrue(alice.coordinator.setAdmin(group, carol.fingerprint, true).success)
        network.run()
        bob.restart()
        alice.coordinator.setAdmin(group, carol.fingerprint, false)
        network.run()
        assertTrue(bob.store.groups.value.isEmpty())

        alice.coordinator.remove(group, bob.fingerprint)
        alice.coordinator.invite(group, listOf(bob.fingerprint))
        network.run()
        assertSameGroup(alice, bob)
    }

    @Test
    fun `a group holds 64 people`() {
        val group = created()
        val crowd = (10 until 74).map { TestPerson(it) }
        crowd.forEach {
            alice.environment.people[it.fingerprint] = it
            alice.environment.favorites += it.fingerprint
        }
        val result = alice.coordinator.invite(group, crowd.map { it.fingerprint })
        assertEquals(text(GroupText.FULL, 64), result.message)
        assertEquals(64, alice.group.members.size)
        assertEquals(2, alice.group.epoch)
    }

    // Authority over states

    @Test
    fun `a co-admin cannot take the group over`() {
        val group = trip(bob, carol)
        alice.coordinator.setAdmin(group, bob.fingerprint, true)
        network.link(bob, carol)
        network.run()
        val before = carol.group

        val usurped = before.copy(
            epoch = before.epoch + 1,
            creatorFingerprint = bob.fingerprint,
            adminFingerprints = listOf(bob.fingerprint)
        )
        assertRejected(carol, usurped, signer = bob)
        assertRejected(carol, usurped.copy(members = listOf(bob.person.member())), signer = bob)
        // The founder's entry with someone else's signing key.
        assertRejected(
            carol,
            before.copy(
                epoch = before.epoch + 1,
                members = before.members.map {
                    if (it.fingerprint != alice.fingerprint) it
                    else it.copy(signingKey = bob.person.signingKey)
                }
            ),
            signer = bob
        )
        assertEquals(before, carol.group)
    }

    @Test
    fun `an outsider who knows the group ID cannot replace or delete it`() {
        val group = trip(bob)
        val before = bob.group
        val hijacked = BitchatGroup(
            before.groupID,
            "Trip",
            before.epoch + 1,
            listOf(dave.person.member(), bob.person.member()),
            dave.fingerprint
        )
        assertRejected(bob, hijacked, signer = dave)
        assertRejected(bob, hijacked.copy(members = listOf(dave.person.member())), signer = dave)
        assertNotNull(bob.store.group(group))
    }

    @Test
    fun `an ordinary member's state is rejected`() {
        trip(bob, carol)
        val before = carol.group
        assertRejected(
            carol,
            before.copy(
                epoch = before.epoch + 1,
                adminFingerprints = listOf(alice.fingerprint, bob.fingerprint)
            ),
            signer = bob
        )
    }

    @Test
    fun `a state counts only when its signer delivers it`() {
        trip(bob)
        val next = bob.group.copy(epoch = 3, name = "Renamed")
        val payload = signed(next, alice)
        fun deliver(sender: GroupStateSender) {
            bob.coordinator.onState(sender, PendingState.KEY_UPDATE, payload)
            network.run()
        }
        deliver(GroupStateSender(dave.fingerprint))
        deliver(GroupStateSender(null, "ab".repeat(32)))
        deliver(GroupStateSender(null, null))
        assertEquals("Trip", bob.group.name)
        deliver(GroupStateSender(alice.fingerprint))
        assertEquals("Renamed", bob.group.name)
    }

    @Test
    fun `old states and huge epoch jumps are ignored`() {
        trip(bob)
        val current = bob.group
        assertRejected(bob, current.copy(epoch = 1, name = "Old"), signer = alice)
        assertRejected(bob, current.copy(epoch = 1, members = listOf(alice.person.member())), alice)
        assertRejected(bob, current.copy(epoch = 2 + 1_025, name = "Far"), signer = alice)
        receive(bob, current.copy(epoch = 2 + 1_024, name = "Near"), signer = alice)
        assertEquals("Near", bob.group.name)
    }

    @Test
    fun `admins who change the group at once end up with the same key`() {
        // The keys are random, so repeat this until each of the two admins has won.
        val winners = mutableSetOf<String>()
        while (winners.size < 2) winners += GroupCoordinatorTest().winnerOfConcurrentChange()
    }

    private fun winnerOfConcurrentChange(): String {
        val group = trip(bob, carol)
        alice.coordinator.setAdmin(group, bob.fingerprint, true)
        network.run()
        network.unlink(alice, bob)
        network.unlink(alice, carol)
        alice.coordinator.setAdmin(group, carol.fingerprint, true)
        bob.coordinator.remove(group, carol.fingerprint)
        assertEquals(alice.group.epoch, bob.group.epoch)
        assertNotEquals(alice.record.key, bob.record.key)
        val winner = if (alice.record.key < bob.record.key) alice else bob
        val winningGroup = winner.group
        val winningKey = winner.record.key

        network.link(alice, bob)
        assertSameGroup(alice, bob)
        assertEquals(winningKey, alice.record.key)
        assertEquals(winningGroup.members.size, alice.group.members.size)
        assertEquals(winningGroup.adminFingerprints, bob.group.adminFingerprints)
        return winner.fingerprint
    }

    @Test
    fun `strangers can add us to a few groups only`() {
        fun inviteFrom(phone: TestPhone, id: Int) = receive(
            alice,
            BitchatGroup(
                ByteArray(16) { id.toByte() },
                "Group $id",
                1,
                listOf(phone.person.member(), alice.person.member()),
                phone.fingerprint
            ),
            phone,
            PendingState.INVITE
        )
        repeat(3) { inviteFrom(bob, it) }
        assertEquals(2, alice.store.groups.value.size)
        (10 until 20).forEach { inviteFrom(TestPhone(network, TestPerson(it)), it) }
        assertEquals(8, alice.store.groups.value.size)

        // Writing to a group means we want it, which makes room for another.
        assertTrue(alice.coordinator.send("hi", alice.store.groups.value.first().peerID))
        inviteFrom(bob, 3)
        assertEquals(9, alice.store.groups.value.size)
    }

    @Test
    fun `unsolicited invite-then-remove churn cannot evict protected departed groups`() {
        val victim = TestPhone(network, TestPerson(10))
        val friend = TestPhone(network, TestPerson(11))
        val leftFounder = TestPhone(network, TestPerson(12))
        val rejoinFounder = TestPhone(network, TestPerson(13))
        val churner = TestPhone(network, TestPerson(14))

        // Engaged group removed remotely stays protected.
        val engaged = churnGroup(friend, victim, 0x01, tag = 0x10)
        val engagedKey = GroupKey(ByteArray(32) { 0x11 })
        receive(victim, engaged, friend, PendingState.INVITE, engagedKey)
        assertTrue(victim.coordinator.send("hi", engaged.peerID))
        val engagedRemoved = engaged.copy(epoch = 2, members = listOf(friend.person.member()))
        receive(victim, engagedRemoved, friend, PendingState.KEY_UPDATE, engagedKey)
        assertNull(victim.store.group(engaged.peerID))

        // Explicitly left unsolicited group stays protected.
        val leftUnsol = churnGroup(leftFounder, victim, 0x02, tag = 0x10)
        receive(victim, leftUnsol, leftFounder, PendingState.INVITE)
        assertTrue(victim.coordinator.leave(leftUnsol.peerID).success)

        // Previously protected group rejoined and remotely removed before writing stays protected.
        val rejoined = churnGroup(rejoinFounder, victim, 0x03, tag = 0x10)
        receive(victim, rejoined, rejoinFounder, PendingState.INVITE)
        assertTrue(victim.coordinator.leave(rejoined.peerID).success)
        val rejoinEpoch2 = rejoined.copy(epoch = 2)
        receive(victim, rejoinEpoch2, rejoinFounder, PendingState.INVITE)
        assertNotNull(victim.store.group(rejoined.peerID))
        val rejoinRemoved = rejoined.copy(epoch = 3, members = listOf(rejoinFounder.person.member()))
        receive(victim, rejoinRemoved, rejoinFounder, PendingState.KEY_UPDATE)
        assertNull(victim.store.group(rejoined.peerID))

        // 129 invite-then-remove cycles from one founder succeed each time and churn only the
        // evictable unsolicited history.
        val cycles = GroupStore.MAX_DEPARTED + 1
        repeat(cycles) { idx ->
            val churn = churnGroup(churner, victim, idx)
            receive(victim, churn, churner, PendingState.INVITE)
            assertNotNull(victim.store.group(churn.peerID))
            receive(
                victim,
                churn.copy(epoch = 2, members = listOf(churner.person.member())),
                churner,
                PendingState.KEY_UPDATE
            )
            assertNull(victim.store.group(churn.peerID))
            assertEquals(2L, victim.store.departedEpoch(churn.peerID))
        }

        victim.restart()
        val snapshot = GroupStorageCoding.decodeGroups(victim.groupVault.bytes!!)
        assertEquals(2L, snapshot.departedEpochs[engaged.peerID])
        assertEquals(1L, snapshot.departedEpochs[leftUnsol.peerID])
        assertEquals(3L, snapshot.departedEpochs[rejoined.peerID])
        assertEquals(2L, victim.store.departedEpoch(engaged.peerID))
        assertEquals(1L, victim.store.departedEpoch(leftUnsol.peerID))
        assertEquals(3L, victim.store.departedEpoch(rejoined.peerID))
        assertEquals(GroupStore.MAX_DEPARTED, snapshot.unsolicitedDepartedEpochs.size)
        val oldestChurn = churnGroup(churner, victim, 0)
        val newestChurn = churnGroup(churner, victim, cycles - 1)
        assertFalse(oldestChurn.peerID in snapshot.unsolicitedDepartedEpochs)
        assertEquals(2L, snapshot.unsolicitedDepartedEpochs[newestChurn.peerID])

        // Stale states are rejected against both protected and retained unsolicited histories.
        receive(victim, engaged, friend, PendingState.INVITE, engagedKey)
        receive(victim, engaged, friend, PendingState.KEY_UPDATE, engagedKey)
        receive(victim, leftUnsol, leftFounder, PendingState.INVITE)
        receive(victim, rejoinEpoch2, rejoinFounder, PendingState.INVITE)
        receive(victim, newestChurn.copy(epoch = 2), churner, PendingState.INVITE)
        receive(victim, newestChurn.copy(epoch = 2), churner, PendingState.KEY_UPDATE)
        assertTrue(victim.store.groups.value.isEmpty())
    }

    @Test
    fun `previously protected rejoin stays protected after restart and remote removal`() {
        val victim = TestPhone(network, TestPerson(20))
        val founder = TestPhone(network, TestPerson(21))
        val group = churnGroup(founder, victim, 0x10, tag = 0x20)

        receive(victim, group, founder, PendingState.INVITE)
        assertTrue(victim.coordinator.leave(group.peerID).success)
        receive(victim, group.copy(epoch = 2), founder, PendingState.INVITE)
        victim.restart()
        assertTrue(victim.store.record(group.peerID)!!.wasProtectedAtJoin)
        receive(victim, group.copy(epoch = 3, members = listOf(founder.person.member())), founder)

        val snapshot = GroupStorageCoding.decodeGroups(victim.groupVault.bytes!!)
        assertEquals(3L, snapshot.departedEpochs[group.peerID])
        assertFalse(group.peerID in snapshot.unsolicitedDepartedEpochs)
        receive(victim, group.copy(epoch = 3), founder, PendingState.INVITE)
        receive(victim, group.copy(epoch = 3), founder, PendingState.KEY_UPDATE)
        assertTrue(victim.store.groups.value.isEmpty())
    }

    @Test
    fun `repeated remote removal of an unengaged unsolicited group stays evictable`() {
        val victim = TestPhone(network, TestPerson(30))
        val churner = TestPhone(network, TestPerson(31))
        val target = churnGroup(churner, victim, 0x01, tag = 0x30)

        receive(victim, target, churner, PendingState.INVITE)
        receive(victim, target.copy(epoch = 2, members = listOf(churner.person.member())), churner)
        receive(victim, target.copy(epoch = 3), churner, PendingState.INVITE)
        receive(victim, target.copy(epoch = 4, members = listOf(churner.person.member())), churner)
        val snapshot = GroupStorageCoding.decodeGroups(victim.groupVault.bytes!!)
        assertFalse(target.peerID in snapshot.departedEpochs)
        assertEquals(4L, snapshot.unsolicitedDepartedEpochs[target.peerID])
        receive(victim, target.copy(epoch = 4), churner, PendingState.INVITE)
        receive(victim, target.copy(epoch = 4), churner, PendingState.KEY_UPDATE)
        assertTrue(victim.store.groups.value.isEmpty())
    }

    @Test
    fun `leaving a rejoined unsolicited group records a protected departure`() {
        val victim = TestPhone(network, TestPerson(40))
        val churner = TestPhone(network, TestPerson(41))
        val target = churnGroup(churner, victim, 0x01, tag = 0x40)

        receive(victim, target, churner, PendingState.INVITE)
        receive(victim, target.copy(epoch = 2, members = listOf(churner.person.member())), churner)
        receive(victim, target.copy(epoch = 3), churner, PendingState.INVITE)
        assertTrue(victim.coordinator.leave(target.peerID).success)

        val snapshot = GroupStorageCoding.decodeGroups(victim.groupVault.bytes!!)
        assertEquals(3L, snapshot.departedEpochs[target.peerID])
        assertFalse(target.peerID in snapshot.unsolicitedDepartedEpochs)
        receive(victim, target.copy(epoch = 3), churner, PendingState.INVITE)
        receive(victim, target.copy(epoch = 3), churner, PendingState.KEY_UPDATE)
        assertTrue(victim.store.groups.value.isEmpty())
    }

    @Test
    fun `stale Nostr messages for departed groups do not displace waiting messages`() {
        val victim = TestPhone(network, TestPerson(50))
        val protectedFounder = TestPhone(network, TestPerson(51))
        val unsolFounder = TestPhone(network, TestPerson(52))
        val upcomingFounder = TestPhone(network, TestPerson(53))
        val key = GroupKey(ByteArray(32) { 0x22 })

        val protectedGroup = churnGroup(protectedFounder, victim, 0x01, tag = 0x60).copy(epoch = 2)
        receive(victim, protectedGroup, protectedFounder, PendingState.INVITE, key)
        assertTrue(victim.coordinator.leave(protectedGroup.peerID).success)

        val unsolGroup = churnGroup(unsolFounder, victim, 0x02, tag = 0x60).copy(epoch = 2)
        receive(victim, unsolGroup.copy(epoch = 1), unsolFounder, PendingState.INVITE, key)
        receive(
            victim,
            unsolGroup.copy(members = listOf(unsolFounder.person.member())),
            unsolFounder,
            PendingState.KEY_UPDATE,
            key
        )

        val upcoming = churnGroup(upcomingFounder, victim, 0x03, tag = 0x60)
        victim.coordinator.onMessage(
            message(upcoming, key, upcomingFounder.person, "valid-early"), viaNostr = true
        )
        repeat(GroupInbox.MAX_WAITING) { idx ->
            victim.coordinator.onMessage(
                message(protectedGroup, key, protectedFounder.person, "prot-stale-$idx"),
                viaNostr = true
            )
            victim.coordinator.onMessage(
                message(unsolGroup, key, unsolFounder.person, "unsol-stale-$idx"),
                viaNostr = true
            )
        }
        receive(victim, upcoming, upcomingFounder, PendingState.INVITE, key)
        assertEquals(listOf("valid-early"), victim.texts(upcoming.peerID))
    }

    @Test
    fun `sending in an unsolicited group fails closed on vault write failure and protects on retry`() {
        val victim = TestPhone(network, TestPerson(54))
        val founder = TestPhone(network, TestPerson(55))
        val group = churnGroup(founder, victim, 0x01, tag = 0x70)

        receive(victim, group, founder, PendingState.INVITE)
        assertTrue(victim.store.record(group.peerID)!!.isUnsolicited)

        victim.groupVault.failsWrites = true
        assertFalse(victim.coordinator.send("first", group.peerID))
        assertTrue(victim.store.record(group.peerID)!!.isUnsolicited)
        assertTrue(victim.texts(group.peerID).isEmpty())
        assertTrue(victim.environment.broadcasts.isEmpty())
        assertTrue(victim.outbox.messages.isEmpty())
        assertEquals(
            text(GroupText.MESSAGE_NOT_DELIVERED),
            victim.environment.messages[group.peerID]?.single()?.content
        )

        victim.groupVault.failsWrites = false
        assertTrue(victim.coordinator.send("first", group.peerID))
        assertFalse(victim.store.record(group.peerID)!!.isUnsolicited)
        assertEquals(listOf("first"), victim.texts(group.peerID))

        receive(victim, group.copy(epoch = 2, members = listOf(founder.person.member())), founder)
        val snapshot = GroupStorageCoding.decodeGroups(victim.groupVault.bytes!!)
        assertEquals(2L, snapshot.departedEpochs[group.peerID])
        assertFalse(group.peerID in snapshot.unsolicitedDepartedEpochs)
    }

    @Test
    fun `protected rejoin still sends SOS during vault write failure and stays protected on removal`() {
        val group = trip(bob)
        assertTrue(bob.coordinator.leave(group).success)
        assertTrue(alice.coordinator.remove(group, bob.fingerprint).success)
        assertTrue(alice.coordinator.invite(group, listOf(bob.fingerprint)).success)
        network.run()
        bob.restart()

        val rejoined = requireNotNull(bob.store.record(group))
        assertTrue(rejoined.isUnsolicited && rejoined.wasProtectedAtJoin)

        bob.groupVault.failsWrites = true
        assertTrue(bob.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, location = null))
        network.run()
        assertEquals(
            listOf(CrewCheckInStatus.SOS),
            alice.environment.crewCheckInNotifications.map { it.checkIn.status }
        )
        assertEquals(listOf(CrewCheckInStatus.SOS.fallbackText(null)), alice.texts(group))

        bob.groupVault.failsWrites = false
        assertTrue(alice.coordinator.remove(group, bob.fingerprint).success)
        network.run()
        assertNull(bob.store.group(group))
        bob.restart()
        val snapshot = GroupStorageCoding.decodeGroups(bob.groupVault.bytes!!)
        assertEquals(alice.group.epoch, snapshot.departedEpochs[group])
        assertFalse(group in snapshot.unsolicitedDepartedEpochs)
        assertEquals(alice.group.epoch, bob.store.departedEpoch(group))
    }

    @Test
    fun `established group sends SOS without extra group vault write when writes fail`() {
        val group = trip(bob)
        send(bob, "ready")
        assertFalse(bob.store.record(group)!!.isUnsolicited)
        val writesBefore = bob.groupVault.writes

        network.nowMs += 1
        assertTrue(bob.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, location = null))
        network.run()
        assertEquals(writesBefore, bob.groupVault.writes)

        bob.groupVault.failsWrites = true
        network.nowMs += 1
        assertTrue(bob.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, location = null))
        network.run()
        assertEquals(writesBefore, bob.groupVault.writes)
        assertEquals(
            listOf(CrewCheckInStatus.SOS, CrewCheckInStatus.SOS),
            alice.environment.crewCheckInNotifications.map { it.checkIn.status }
        )
    }

    @Test
    fun `urgent check-ins deliver during vault write failure while non-urgent sends stay blocked`() {
        val group = trip(bob)
        val preRemovalGroup = bob.group
        val preRemovalKey = bob.record.key
        assertTrue(bob.record.isUnsolicited && !bob.record.wasProtectedAtJoin)
        val pin = CrewLocationBeacon.of(0.0001, -0.0002, accuracyMeters = 8, batteryPercent = 70)!!

        bob.groupVault.failsWrites = true
        assertFalse(bob.coordinator.send("ordinary", group))
        assertFalse(bob.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SAFE, location = null))
        assertFalse(bob.coordinator.sendCrewLocation(group, pin))
        network.run()
        assertTrue(alice.texts(group).isEmpty())
        assertTrue(alice.environment.crewCheckInNotifications.isEmpty())

        network.nowMs += 1
        assertTrue(bob.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, location = null))
        network.nowMs += 1
        assertTrue(bob.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.NEED_HELP, location = null))
        network.nowMs += 1
        assertTrue(bob.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, location = pin))
        network.nowMs += 1
        assertTrue(bob.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.NEED_HELP, location = pin))
        network.run()

        assertEquals(
            listOf(
                CrewCheckInStatus.SOS to false,
                CrewCheckInStatus.NEED_HELP to false,
                CrewCheckInStatus.SOS to true,
                CrewCheckInStatus.NEED_HELP to true
            ),
            alice.environment.crewCheckInNotifications.map { it.checkIn.status to it.hasLocation }
        )
        assertEquals(pin, alice.crewRadar.activePins(group).single().location?.value)
        assertTrue(bob.record.isUnsolicited)

        // Subsequent ordinary text while writes still fail remains blocked.
        assertFalse(bob.coordinator.send("blocked-after-sos", group))
        network.run()
        assertFalse("blocked-after-sos" in alice.texts(group))

        // Once writes recover, immediate remote removal enters protected history and resists churn.
        bob.groupVault.failsWrites = false
        assertTrue(alice.coordinator.remove(group, bob.fingerprint).success)
        network.run()
        assertNull(bob.store.group(group))

        val churner = TestPhone(network, TestPerson(60))
        repeat(GroupStore.MAX_DEPARTED + 1) { idx ->
            val churn = churnGroup(churner, bob, idx, tag = 0x71)
            receive(bob, churn, churner, PendingState.INVITE)
            receive(bob, churn.copy(epoch = 2, members = listOf(churner.person.member())), churner)
        }
        val snapshot = GroupStorageCoding.decodeGroups(bob.groupVault.bytes!!)
        assertEquals(alice.group.epoch, snapshot.departedEpochs[group])
        assertFalse(group in snapshot.unsolicitedDepartedEpochs)
        receive(bob, preRemovalGroup, alice, PendingState.INVITE, preRemovalKey)
        receive(bob, preRemovalGroup, alice, PendingState.KEY_UPDATE, preRemovalKey)
        assertNull(bob.store.group(group))
    }

    @Test
    fun `unrelated snapshot write persists pending emergency protection across restart`() {
        val group = trip(bob)
        assertTrue(bob.record.isUnsolicited && !bob.record.wasProtectedAtJoin)

        bob.groupVault.failsWrites = true
        assertTrue(bob.coordinator.sendCrewCheckIn(group, CrewCheckInStatus.SOS, location = null))
        assertTrue(bob.record.isUnsolicited)

        bob.groupVault.failsWrites = false
        assertTrue(bob.coordinator.createGroup("Unrelated").success)
        assertFalse(bob.store.record(group)!!.isUnsolicited)

        bob.restart()
        assertFalse(bob.store.record(group)!!.isUnsolicited)
        assertTrue(alice.coordinator.remove(group, bob.fingerprint).success)
        network.run()
        assertNull(bob.store.group(group))

        val snapshot = GroupStorageCoding.decodeGroups(bob.groupVault.bytes!!)
        assertEquals(alice.group.epoch, snapshot.departedEpochs[group])
        assertFalse(group in snapshot.unsolicitedDepartedEpochs)
    }

    private fun churnGroup(
        founder: TestPhone,
        victim: TestPhone,
        index: Int,
        tag: Byte = 0x50
    ) = BitchatGroup(
        ByteArray(16).also {
            it[0] = tag
            it[1] = (index shr 8).toByte()
            it[2] = index.toByte()
        },
        "Group $tag-$index",
        1,
        listOf(founder.person.member(), victim.person.member()),
        founder.fingerprint
    )

    @Test
    fun `blocked people cannot add us or write to us`() {
        val group = trip(bob, carol)
        network.link(bob, carol)
        carol.environment.blocked += bob.fingerprint
        send(bob, "ignored")
        assertTrue(carol.texts(group).isEmpty())

        val invite = BitchatGroup(
            ByteArray(16), "Spam", 1, listOf(bob.person.member(), carol.person.member()),
            bob.fingerprint
        )
        receive(carol, invite, bob, PendingState.INVITE)
        assertEquals(1, carol.store.groups.value.size)
    }

    // Delivery of states

    @Test
    fun `a member out of range gets the state on return, even after a restart`() {
        val group = trip(bob, carol)
        network.unlink(alice, carol)
        alice.coordinator.remove(group, bob.fingerprint)
        network.run()
        assertEquals(2, carol.group.epoch)
        assertEquals(setOf(carol.fingerprint), alice.record.pending.keys)

        alice.restart()
        network.link(alice, carol)
        assertSameGroup(alice, carol)
        assertTrue(alice.record.pending.isEmpty())
    }

    @Test
    fun `a state lost on a stale session arrives with the next session`() {
        val group = trip(bob, carol)
        network.staleSessions += bob
        alice.coordinator.setAdmin(group, carol.fingerprint, true)
        network.run()
        assertEquals(2, bob.group.epoch)
        assertTrue(alice.record.pending.isEmpty())

        network.staleSessions -= bob
        network.link(alice, bob)
        assertSameGroup(alice, bob)
        val writes = bob.groupVault.writes
        network.link(alice, bob)
        assertEquals("A repeated state is not written again", writes, bob.groupVault.writes)
    }

    @Test
    fun `an invite lost on a dropping link arrives when the member is back`() {
        network.link(alice, bob)
        network.staleSessions += bob
        val group = requireNotNull(
            alice.coordinator.createGroup("Trip", listOf(bob.fingerprint)).conversationID
        )
        network.run()
        assertNull(bob.store.group(group))
        network.staleSessions -= bob
        network.unlink(alice, bob)
        network.link(alice, bob)
        assertSameGroup(alice, bob)
    }

    @Test
    fun `a message lost on a dropping link is offered again when the member is back`() {
        val group = trip(bob)
        network.lossyLinks += bob
        send(alice, "lost on the way")
        assertTrue(bob.texts(group).isEmpty())
        network.lossyLinks -= bob
        network.unlink(alice, bob)
        network.link(alice, bob)
        assertEquals(listOf("lost on the way"), bob.texts(group))

        // Only recent messages are repeated. Older ones are left to gossip sync.
        network.lossyLinks += bob
        send(alice, "long ago")
        network.lossyLinks -= bob
        network.nowMs += 11 * 60 * 1000
        network.unlink(alice, bob)
        network.link(alice, bob)
        assertEquals(listOf("lost on the way"), bob.texts(group))
    }

    @Test
    fun `returning members make each message repeat at most every ten seconds`() {
        val group = trip(bob, carol)
        network.lossyLinks += setOf(bob, carol)
        send(alice, "lost on the way")
        network.lossyLinks -= setOf(bob, carol)
        val payload = alice.environment.broadcasts.last()
        val outboxWrites = alice.outboxVault.writes
        fun repeats() = alice.environment.broadcasts.count { it.contentEquals(payload) } - 1

        // Links flap, both members return, and a new session comes up for one of them.
        repeat(3) {
            network.unlink(alice, bob)
            network.link(alice, bob)
        }
        network.link(alice, carol)
        alice.coordinator.onPeerConnected(bob.fingerprint)
        network.run()
        assertEquals(1, repeats())
        assertEquals(listOf("lost on the way"), bob.texts(group))
        assertEquals(listOf("lost on the way"), carol.texts(group))
        assertEquals("Repeats leave the stored outbox alone", outboxWrites, alice.outboxVault.writes)
        assertEquals(DeliveryStatus.Sent, alice.status("lost on the way"))

        network.advance(10_000)
        network.link(alice, bob)
        assertEquals(2, repeats())
    }

    @Test
    fun `a member whose state and answer got lost keeps asking until it arrives`() {
        val group = trip(bob)
        network.staleSessions += bob
        alice.coordinator.setAdmin(group, bob.fingerprint, true)
        network.run()
        send(alice, "new key")
        // Bob saw a message he cannot open and asked, but the answer was lost too.
        assertEquals(2, bob.group.epoch)
        assertTrue(bob.texts(group).isEmpty())

        network.staleSessions -= bob
        network.advance(10_000)
        assertEquals(3, bob.group.epoch)
        assertEquals(listOf("new key"), bob.texts(group))
    }

    @Test
    fun `a removal notice lost twice in a row still arrives`() {
        // The admin's notice is lost while the session is replaced, and so is the answer to the
        // first request after the next session comes up.
        val group = trip(bob, carol)
        network.staleSessions += bob
        alice.coordinator.remove(group, bob.fingerprint)
        network.run()
        send(alice, "after bob")
        network.unlink(alice, bob)
        network.link(alice, bob)
        assertNotNull(bob.store.group(group))

        network.staleSessions -= bob
        network.advance(10_000)
        assertNull(bob.store.group(group))
        assertTrue(bob.texts(group).isEmpty())
    }

    @Test
    fun `each new key request is answered once, but a flood is not`() {
        val group = trip(bob, carol)
        network.staleSessions += bob
        alice.coordinator.remove(group, bob.fingerprint)
        network.run()
        fun notices() = alice.environment.sentStates.count { it.to == bob.environment.myPeerID }
        fun ask(timestampMs: Long) {
            val request = GroupKeySyncRequest.makeSigned(
                alice.group.groupID, 1, alice.group.epoch, bob.fingerprint, timestampMs,
                bob.person::sign
            )!!.encode()
            alice.coordinator.onState(
                GroupStateSender(bob.fingerprint), PendingState.KEY_UPDATE, request
            )
            network.run()
        }

        val first = notices()
        ask(network.nowMs)
        ask(network.nowMs)
        assertEquals("The same request over a second route", first + 1, notices())
        repeat(10) { ask(network.nowMs + 1 + it) }
        assertEquals("At most six answers a minute", first + 6, notices())

        network.advance(60_000)
        ask(network.nowMs)
        assertEquals(first + 7, notices())
        assertNotNull(group)
    }

    @Test
    fun `a lost removal notice is sent again`() {
        val group = trip(bob, carol)
        network.staleSessions += bob
        alice.coordinator.remove(group, bob.fingerprint)
        network.run()
        assertNotNull(bob.store.group(group))

        // Bob hears a message he cannot open and asks for the key.
        network.staleSessions -= bob
        send(alice, "after bob")
        assertNull(bob.store.group(group))
        assertTrue(bob.texts(group).isEmpty())
    }

    @Test
    fun `an invite that never arrived is still sent as an invite`() {
        val group = created()
        listOf(bob, carol).forEach { alice.environment.favorites += it.fingerprint }
        alice.coordinator.invite(group, listOf(bob.fingerprint))
        alice.coordinator.invite(group, listOf(carol.fingerprint))
        network.link(alice, bob)
        assertEquals(PendingState.INVITE, alice.environment.sentStates.last().kind)
        assertSameGroup(alice, bob)
    }

    @Test
    fun `relay refusals back off and stop after eight attempts`() {
        val group = created()
        alice.environment.favorites += bob.fingerprint
        network.connectRelays(alice)
        network.relaysAccept = false
        alice.coordinator.invite(group, listOf(bob.fingerprint))
        network.run()
        assertEquals(1, alice.environment.sentStates.size)
        alice.coordinator.flush()
        network.run()
        assertEquals(1, alice.environment.sentStates.size)
        network.advance(15_000)
        assertEquals(2, alice.environment.sentStates.size)
        network.advance(29_000)
        assertEquals(2, alice.environment.sentStates.size)
        network.advance(60 * 60 * 1000)
        assertEquals(8, alice.environment.sentStates.size)
        assertEquals(setOf(bob.fingerprint), alice.record.pending.keys)

        // A new connection starts over.
        network.relaysAccept = true
        network.disconnectRelays(alice)
        network.connectRelays(alice)
        assertEquals(9, alice.environment.sentStates.size)
        assertTrue(alice.record.pending.isEmpty())
    }

    // Nostr

    @Test
    fun `a group works over Nostr alone`() {
        listOf(alice, bob).forEach(network::connectRelays)
        alice.environment.favorites += bob.fingerprint
        bob.environment.favorites += alice.fingerprint
        val group = created()
        assertTrue(alice.coordinator.invite(group, listOf(bob.fingerprint)).success)
        network.run()
        assertSameGroup(alice, bob)
        assertTrue(alice.record.pending.isEmpty())

        send(alice, "hello")
        send(bob, "hi")
        assertEquals(listOf("hello", "hi"), alice.texts(group))
        assertEquals(listOf("hello", "hi"), bob.texts(group))
        assertEquals(DeliveryStatus.Sent, alice.status("hello"))

        alice.coordinator.remove(group, bob.fingerprint)
        network.run()
        assertTrue(bob.store.groups.value.isEmpty())
    }

    @Test
    fun `members who are not favorites reach each other through the roster`() {
        val group = trip(bob, carol)
        // Each learned the others' routes from the state or from a signed message.
        send(bob, "learn my key")
        alice.coordinator.setAdmin(group, bob.fingerprint, true)
        network.run()
        listOf(alice, bob, carol).forEach {
            network.unlink(alice, it)
            network.connectRelays(it)
        }
        assertEquals(bob.person.nostr.publicKeyHex, carol.group.member(bob.fingerprint)!!.nostrPubkeyHex)

        send(bob, "over the internet")
        assertTrue("over the internet" in alice.texts(group))
        send(carol, "me too")
        assertTrue("me too" in bob.texts(group))
        // A co-admin's change arrives although nobody is anybody's favorite.
        bob.coordinator.setAdmin(group, carol.fingerprint, true)
        network.run()
        assertTrue(alice.group.isAdmin(carol.fingerprint))
    }

    @Test
    fun `nobody can claim another member's Nostr key`() {
        val group = trip(bob, carol)
        val bobKey = bob.person.nostr.publicKeyHex
        val bobMember = alice.group.member(bob.fingerprint)!!
        assertTrue(alice.store.recordVerifiedRoute(group, bobMember, bobKey))
        val carolMember = alice.group.member(carol.fingerprint)!!
        assertFalse(alice.store.recordVerifiedRoute(group, carolMember, bobKey))
        assertEquals(bobKey, alice.group.member(bob.fingerprint)!!.nostrPubkeyHex)
    }

    @Test
    fun `a message heard over both transports appears once`() {
        val group = trip(bob)
        listOf(alice, bob).forEach(network::connectRelays)
        alice.environment.favorites += bob.fingerprint
        send(alice, "once")
        assertEquals(1, alice.environment.nostrMessages.size)
        assertEquals(listOf("once"), bob.texts(group))
    }

    // Messages

    @Test
    fun `an undelivered message waits and survives a restart`() {
        val group = trip(bob)
        network.unlink(alice, bob)
        send(alice, "later")
        assertEquals(DeliveryStatus.Sending, alice.status("later"))

        alice.restart()
        network.link(alice, bob)
        assertEquals(listOf("later"), bob.texts(group))
        assertEquals(DeliveryStatus.Sent, alice.status("later"))
    }

    @Test
    fun `a message nobody got is marked as not delivered after a day`() {
        trip(bob)
        network.unlink(alice, bob)
        send(alice, "lost")
        network.advance(24 * 60 * 60 * 1000L + 1)
        alice.coordinator.flush()
        assertTrue(alice.status("lost") is DeliveryStatus.Failed)
        assertTrue(alice.outbox.messages.isEmpty())
    }

    @Test
    fun `losing the connection does not use up attempts`() {
        val group = trip(bob)
        network.unlink(alice, bob)
        alice.environment.favorites += bob.fingerprint
        network.connectRelays(alice)
        repeat(20) {
            network.relaysAccept = false
            alice.coordinator.flush()
            network.disconnectRelays(alice)
            network.relaysAccept = true
            alice.isOnNostr = true
        }
        send(alice, "patience")
        network.connectRelays(bob)
        assertEquals(listOf("patience"), bob.texts(group))
    }

    @Test
    fun `a message that relays keep refusing fails`() {
        trip(bob)
        network.unlink(alice, bob)
        alice.environment.favorites += bob.fingerprint
        network.connectRelays(alice)
        network.relaysAccept = false
        send(alice, "refused")
        network.advance(10 * 60 * 1000)
        assertTrue(alice.status("refused") is DeliveryStatus.Failed)
        assertEquals(8, alice.environment.nostrMessages.size)
    }

    @Test
    fun `a message for a key we lack waits for it and asks an admin`() {
        val group = trip(bob, carol)
        network.link(bob, carol)
        network.unlink(alice, carol)
        // Carol misses this change but hears Bob, who has the new key.
        alice.coordinator.setAdmin(group, bob.fingerprint, true)
        network.run()
        network.run()
        send(bob, "new epoch")
        assertEquals(2, carol.group.epoch)
        assertTrue(carol.texts(group).isEmpty())

        network.link(alice, carol)
        assertEquals(3, carol.group.epoch)
        assertEquals(listOf("new epoch"), carol.texts(group))
    }

    @Test
    fun `an admin answers a key request from a member whose state got lost`() {
        val group = trip(bob, carol)
        alice.coordinator.setAdmin(group, carol.fingerprint, true)
        network.run()
        // Bob goes back to the state before, as if the update had been lost on the way.
        val old = alice.environment.sentStates.first { it.to == bob.environment.myPeerID }
        bob.store.wipe()
        bob.coordinator.onState(GroupStateSender(alice.fingerprint), PendingState.INVITE, old.payload)
        network.run()
        assertEquals(2, bob.group.epoch)

        send(alice, "can you read this?")
        assertEquals(3, bob.group.epoch)
        assertEquals(listOf("can you read this?"), bob.texts(group))
    }

    @Test
    fun `key requests are refused to strangers and repeated at most every ten seconds`() {
        val group = trip(bob)
        val request = GroupKeySyncRequest.makeSigned(
            alice.group.groupID, 1, 2, dave.fingerprint, network.nowMs, dave.person::sign
        )!!.encode()
        val sent = alice.environment.sentStates.size
        listOf(dave.fingerprint, bob.fingerprint).forEach {
            alice.coordinator.onState(GroupStateSender(it), PendingState.KEY_UPDATE, request)
        }
        assertEquals(sent, alice.environment.sentStates.size)

        val ahead = message(alice.group.copy(epoch = 9), alice.record.key, alice.person, "x")
        val before = bob.environment.sentStates.size
        repeat(5) { bob.coordinator.onMessage(ahead, viaNostr = false) }
        assertEquals(before + 1, bob.environment.sentStates.size)
        network.nowMs += 10_000
        bob.coordinator.onMessage(ahead, viaNostr = false)
        assertEquals(before + 2, bob.environment.sentStates.size)
        assertNotNull(bob.store.group(group))
    }

    @Test
    fun `messages that overtake their invite on Nostr are shown after joining`() {
        val invited = BitchatGroup(
            ByteArray(16), "Trip", 1, listOf(alice.person.member(), bob.person.member()),
            alice.fingerprint
        )
        val key = GroupKey(ByteArray(32) { 5 })
        bob.coordinator.onMessage(message(invited, key, alice.person, "early"), viaNostr = true)
        bob.coordinator.onMessage(message(invited, key, alice.person, "relayed"), viaNostr = false)
        receive(bob, invited, alice, PendingState.INVITE, key)
        assertEquals(listOf("early"), bob.texts(invited.peerID))
    }

    @Test
    fun `only members can write, under their own name`() {
        val group = trip(bob, carol)
        val key = bob.record.key
        val stranger = message(bob.group, key, dave.person, "I hold the key")
        bob.coordinator.onMessage(stranger, viaNostr = false)
        val echo = message(bob.group, key, bob.person, "not from me")
        bob.coordinator.onMessage(echo, viaNostr = false)
        assertTrue(bob.texts(group).isEmpty())

        val renamed = message(bob.group, key, carol.person, "hello", nickname = "alice")
        bob.coordinator.onMessage(renamed, viaNostr = false)
        assertEquals(carol.person.nickname, bob.environment.messages[group]!!.last().sender)
    }

    @Test
    fun `a member without a visible name is named after their fingerprint`() {
        val nameless = alice.person.member().copy(nickname = " ")
        val invited = BitchatGroup(
            ByteArray(16), "Trip", 1, listOf(nameless, bob.person.member()), alice.fingerprint
        )
        val key = GroupKey(ByteArray(32) { 5 })
        bob.coordinator.onMessage(
            message(invited, key, alice.person, "hello", nickname = "\u200B"), viaNostr = true
        )
        receive(bob, invited, alice, PendingState.INVITE, key)

        val hello = bob.environment.messages[invited.peerID]!!.single { it.content == "hello" }
        assertEquals("anon${alice.fingerprint.take(4)}", hello.sender)
    }

    @Test
    fun `messages from the future and messages without text are not shown`() {
        val group = trip(bob)
        fun receive(content: String, offsetMs: Long) = bob.coordinator.onMessage(
            message(bob.group, bob.record.key, alice.person, content, network.nowMs + offsetMs),
            viaNostr = false
        )
        receive("too far ahead", 120_001)
        receive("", 0)
        assertTrue(bob.texts(group).isEmpty())
        receive("slightly fast clock", 60_000)
        val shown = bob.environment.messages[group]!!.last()
        assertEquals("slightly fast clock", shown.content)
        assertEquals(network.nowMs, shown.timestamp.time)
    }

    @Test
    fun `a voice note keeps its ID and never shows its reference as text`() {
        val group = trip(bob)
        val note = RemoteMediaReference(
            "https://media.example/stored", "A".repeat(43), "a".repeat(64), "b".repeat(64),
            "audio/mp4", "voice_0102030405060708.m4a", 100
        ).encode()

        assertTrue(alice.coordinator.sendPrepared("NOTE-1", note, group))
        network.run()

        // Alice's own row was there before the upload, so sending adds none.
        assertTrue(alice.texts(group).isEmpty())
        assertEquals(DeliveryStatus.Sent, alice.environment.statuses["NOTE-1"])
        val received = bob.environment.messages[group]!!.last()
        assertEquals("NOTE-1", received.id)
        assertEquals("NOTE-1", received.wireMessageID)
        assertEquals(BitchatMessageType.Audio, received.type)
        assertEquals("Sent a voice message", bob.environment.notifications.last())
    }

    @Test
    fun `a voice note heard live adds no second message and notifies once`() {
        val group = trip(bob)
        val before = bob.environment.notifications.size
        val messages = bob.environment.messages[group].orEmpty().size
        bob.environment.heardLive += "NOTE-1"

        assertTrue(alice.coordinator.sendPrepared("NOTE-1", "note", group))
        network.run()

        assertEquals(messages, bob.environment.messages[group].orEmpty().size)
        assertEquals(before + 1, bob.environment.notifications.size)
    }

    @Test
    fun `a voice note for a group we left is refused in silence`() {
        val group = trip(bob)
        bob.coordinator.leave(group)

        assertFalse(bob.coordinator.sendPrepared("NOTE-1", "note", group))
        assertTrue(bob.environment.messages[group].isNullOrEmpty())
        assertTrue(bob.environment.statuses.isEmpty())
    }

    @Test
    fun `an open chat does not notify`() {
        val group = trip(bob)
        val before = bob.environment.notifications.size
        bob.environment.openConversation = group
        send(alice, "quiet")
        bob.environment.openConversation = null
        send(alice, "loud")
        assertEquals(listOf("loud"), bob.environment.notifications.drop(before))
    }

    @Test
    fun `a reaction notifies as a reaction, and taking it back does not notify`() {
        val group = trip(bob)
        send(alice, "summit at noon")
        val target = bob.environment.messages[group]!!.last().id
        val before = bob.environment.notifications.size
        val reaction = MessageReactionCodec.encode("👍", target)
        send(alice, reaction)
        send(alice, reaction)
        assertEquals(listOf("reacted 👍"), bob.environment.notifications.drop(before))
        assertEquals(2, bob.environment.messages[group]!!.count { it.content == reaction })
    }

    @Test
    fun `the same reaction from two members notifies twice`() {
        val group = trip(bob, carol)
        network.link(bob, carol)
        send(alice, "summit at noon")
        val target = carol.environment.messages[group]!!.last().id
        val before = alice.environment.notifications.size
        val reaction = MessageReactionCodec.encode("👍", target)
        send(bob, reaction)
        send(carol, reaction)
        assertEquals(
            listOf("reacted 👍", "reacted 👍"),
            alice.environment.notifications.drop(before)
        )
    }

    @Test
    fun `a new group is marked until it is opened`() {
        val group = trip(bob)
        assertEquals(setOf(group), bob.store.unseenGroupIDs.value)
        assertTrue(alice.store.unseenGroupIDs.value.isEmpty())
        bob.restart()
        bob.coordinator.markSeen(group)
        assertTrue(bob.store.unseenGroupIDs.value.isEmpty())
    }

    @Test
    fun `refused drafts are reported`() {
        val group = trip(bob)
        assertFalse(alice.coordinator.send("  ", group))
        assertFalse(alice.coordinator.send("x".repeat(60_001), group))
        assertEquals(text(GroupText.MESSAGE_TOO_LONG), alice.environment.messages[group]?.last()?.content)
        assertFalse(alice.coordinator.send("hi", GroupIds.peerID(ByteArray(16))))
        alice.environment.signingWorks = false
        assertFalse(alice.coordinator.send("hi", group))
        assertTrue(alice.texts(group).isEmpty())
    }

    // Storage

    @Test
    fun `events wait while the key store is unavailable`() {
        val group = trip(bob)
        bob.groupVault.isAvailable = false
        bob.restart()
        send(alice, "while locked")
        assertFalse(bob.coordinator.send("hi", group))
        assertEquals(text(GroupText.STILL_LOADING), bob.coordinator.list().message)
        assertTrue(bob.texts(group).isEmpty())

        bob.groupVault.isAvailable = true
        assertTrue(bob.coordinator.load())
        network.run()
        assertEquals(listOf("while locked"), bob.texts(group))
    }

    @Test
    fun `a panic wipe leaves nothing, even if the store never opened`() {
        val group = trip(bob)
        network.unlink(alice, bob)
        send(alice, "secret")
        assertNotNull(alice.outboxVault.bytes)
        alice.groupVault.isAvailable = false
        alice.restart()
        alice.coordinator.onMessage(byteArrayOf(1), viaNostr = false)

        assertTrue(alice.coordinator.wipe())
        assertNull(alice.groupVault.bytes)
        assertNull(alice.outboxVault.bytes)
        alice.groupVault.isAvailable = true
        alice.restart()
        assertNull(alice.store.group(group))
        assertTrue(alice.outbox.messages.isEmpty())
    }

    @Test
    fun `a failed write changes nothing`() {
        val group = trip(bob)
        val before = alice.record
        alice.groupVault.failsWrites = true
        assertFalse(alice.coordinator.remove(group, bob.fingerprint).success)
        assertFalse(alice.coordinator.leave(group).success)
        assertFalse(alice.coordinator.createGroup("Other").success)
        assertEquals(before, alice.record)
    }

    // Helpers

    private val TestPhone.fingerprint get() = person.fingerprint

    private fun created(): String =
        requireNotNull(alice.coordinator.createGroup("Trip").conversationID)

    /** A group founded by Alice with everyone in range of her. */
    private fun trip(vararg members: TestPhone): String {
        members.forEach { network.link(alice, it) }
        val group = alice.coordinator.createGroup("Trip", members.map { it.fingerprint })
        network.run()
        members.forEach { assertEquals(alice.group.peerID, it.group.peerID) }
        return requireNotNull(group.conversationID)
    }

    /** Everyone adds their own Nostr route, so routes may differ until the next state. */
    private fun assertSameGroup(a: TestPhone, b: TestPhone) {
        fun BitchatGroup.withoutRoutes() =
            copy(members = members.map { it.copy(nostrPubkeyHex = null) })
        assertEquals(a.group.withoutRoutes(), b.group.withoutRoutes())
        assertEquals(a.record.key, b.record.key)
    }

    private fun send(phone: TestPhone, content: String) {
        network.nowMs += 1
        assertTrue(phone.coordinator.send(content, phone.store.groups.value.single().peerID))
        network.run()
    }

    private fun signed(
        group: BitchatGroup,
        signer: TestPhone,
        key: GroupKey = GroupKey(ByteArray(32))
    ) = GroupStatePayload.makeSigned(group, key.bytes, signer.fingerprint, signer.person::sign)!!
        .encode()!!

    private fun receive(
        phone: TestPhone,
        group: BitchatGroup,
        signer: TestPhone,
        kind: PendingState = PendingState.KEY_UPDATE,
        key: GroupKey = GroupKey(ByteArray(32))
    ) {
        phone.coordinator.onState(
            GroupStateSender(signer.fingerprint), kind, signed(group, signer, key)
        )
        network.run()
    }

    private fun assertRejected(phone: TestPhone, group: BitchatGroup, signer: TestPhone) {
        val before = phone.record
        PendingState.entries.forEach { receive(phone, group, signer, it) }
        assertEquals(before, phone.record)
    }

    private fun message(
        group: BitchatGroup,
        key: GroupKey,
        author: TestPerson,
        content: String,
        timestampMs: Long = network.nowMs,
        nickname: String = author.nickname
    ) = GroupCrypto.sealMessage(
        content, "id-$content", nickname, author.signingKey, null, timestampMs,
        group.groupID, group.epoch, key.bytes, sign = author::sign
    )

    private fun text(id: GroupText, vararg arguments: Any) = alice.environment.text(id, *arguments)
}
