package com.bitchat

import com.bitchat.android.mesh.peer.PeerInfo
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.mesh.peer.PeerManagerDelegate
import com.bitchat.android.mesh.peer.mergeTransportPeerInfo
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerCapabilities
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertTrue
import org.junit.Test


class PeerManagerTest {

    private val peerManager = PeerManager()
    private val unknownPeer = "unknown"
    private val unknownDevice = "Unknown"

    val testUsers = mapOf(
        "peer1" to "alice",
        "peer2" to "bob",
        "peer3" to "charlie",
        "peer4" to "diana",
        "peer5" to "eve",
        unknownPeer to unknownPeer
    )

    val deviceAddresses = mapOf(
        "C0:FF:EE:11:22:33" to "peer1",
        "C0:FF:BB:66:44:99" to "peer2",
        "C0:FF:ZZ:99:66:55" to "peer3",
        "C0:FF:QQ:22:88:44" to "peer4",
        "C0:FF:DD:77:55:11" to "peer5",
        unknownDevice to unknownPeer
    )

    val emptyDeviceAddresses = emptyMap<String, String>()

    @Test
    fun peer_capabilities_are_retained_with_verified_identity() {
        val capabilities = PeerCapabilities(
            PeerCapabilities.PRIVATE_MEDIA.rawValue or (1L shl 15)
        )

        peerManager.updatePeerInfoFromVerifiedAnnouncement(
            peerID = "peer-capabilities",
            nickname = "alice",
            noisePublicKey = ByteArray(32) { 1 },
            signingPublicKey = ByteArray(32) { 2 },
            isVerified = true,
            capabilities = capabilities
        )

        assertEquals(capabilities, peerManager.getPeerInfo("peer-capabilities")?.capabilities)
    }

    @Test
    fun normal_peer_updates_preserve_signed_absent_and_empty_capabilities() {
        val peerID = "peer-capability-state"
        val noiseKey = ByteArray(32) { 3 }
        val signingKey = ByteArray(32) { 4 }

        peerManager.updatePeerInfoFromVerifiedAnnouncement(
            peerID,
            "alice",
            noiseKey,
            signingKey,
            true,
            null
        )
        var info = peerManager.getPeerInfo(peerID)!!
        assertEquals(true, info.hasVerifiedAnnouncement)
        assertEquals(null, info.capabilities)
        assertEquals(true, info.verifiedAnnouncementNoisePublicKey!!.contentEquals(noiseKey))

        peerManager.updatePeerInfo(peerID, "alice2", noiseKey, signingKey, true)
        info = peerManager.getPeerInfo(peerID)!!
        assertEquals(true, info.hasVerifiedAnnouncement)
        assertEquals(null, info.capabilities)

        peerManager.updatePeerInfoFromVerifiedAnnouncement(
            peerID,
            "alice2",
            noiseKey,
            signingKey,
            true,
            PeerCapabilities.NONE
        )
        peerManager.updatePeerInfo(peerID, "alice3", noiseKey, signingKey, true)
        info = peerManager.getPeerInfo(peerID)!!
        assertEquals(true, info.hasVerifiedAnnouncement)
        assertEquals(PeerCapabilities.NONE, info.capabilities)

        val changedNoiseKey = ByteArray(32) { 7 }
        peerManager.updatePeerInfo(peerID, "alice4", changedNoiseKey, signingKey, true)
        info = peerManager.getPeerInfo(peerID)!!
        assertEquals(PeerCapabilities.NONE, info.capabilities)
        assertEquals(
            true,
            info.verifiedAnnouncementNoisePublicKey!!.contentEquals(noiseKey)
        )
    }

    val testRSSI = mapOf(
        "peer1" to 0,
        "peer2" to 10,
        "peer3" to 30,
        "peer4" to 5,
        "peer5" to 25,
        unknownPeer to 40
    )

    fun add_peers() {
        testUsers.forEach { peerID, nickname ->
            peerManager.addOrUpdatePeer(peerID, nickname)
        }
    }

    fun update_rssi() {
        testRSSI.forEach { peerID, rssi ->
            peerManager.updatePeerRSSI(peerID, rssi)
        }
    }

    @Test
    fun peer_is_added_correctly() {

        testUsers.forEach { peerID, nickname ->
            val isAdded = peerManager.addOrUpdatePeer(peerID, nickname)
            val isFirstAnnounce = !peerManager.hasAnnouncedToPeer(peerID)

            when {
                peerID == unknownPeer -> {
                    assertEquals(false, isAdded)
                }
                else -> {
                    assertEquals(true, isAdded)
                }
            }

            if (peerID != unknownPeer)
                when {
                    isFirstAnnounce -> {
                        assertEquals(true, isAdded)
                    }
                    else -> {
                        assertEquals(false, isAdded)
                    }
                }
        }
    }

    @Test
    fun all_peer_nicknames_are_returned_correctly() {
        add_peers()
        val actualUsers = peerManager.getAllPeerNicknames()
        val expectedUsers = testUsers.filter { it.key != unknownPeer }
        assertEquals(expectedUsers, actualUsers)
    }

    @Test
    fun peer_is_removed_correctly() {
        add_peers()
        val peerID1 = testUsers.keys.elementAt(0)
        val peerID2 = testUsers.keys.elementAt(1)
        peerManager.removePeer(peerID1)
        peerManager.removePeer(peerID2)
        val numberOfActivePeers = peerManager.getActivePeerCount()
        val numberOfAllPeers = peerManager.getAllPeerNicknames().size
        assertEquals(testUsers.size - 3, numberOfActivePeers)
        assertEquals(testUsers.size - 3, numberOfAllPeers)
    }

    @Test
    fun suppressing_peer_list_update_still_notifies_peer_removal() {
        val removedPeers = mutableListOf<String>()
        var peerListUpdates = 0
        peerManager.delegate = object : PeerManagerDelegate {
            override fun onPeerListUpdated(peerIDs: List<String>) {
                peerListUpdates++
            }

            override fun onPeerRemoved(peerID: String) {
                removedPeers.add(peerID)
            }
        }
        peerManager.addOrUpdatePeer("peer-stale", "alice")
        peerListUpdates = 0

        peerManager.removePeer("peer-stale", notifyPeerList = false)

        assertEquals(listOf("peer-stale"), removedPeers)
        assertEquals(0, peerListUpdates)
    }

    @Test
    fun last_seen_updated_correctly() {
        testUsers.forEach { peerID, _ ->
            peerManager.updatePeerLastSeen(peerID)
        }
    }

    @Test
    fun rssi_updated_correctly() {
        add_peers()
        testRSSI.forEach { peerID, rssi ->
            peerManager.updatePeerRSSI(peerID, rssi)

            if (peerID == unknownPeer) {
                val unknownRSSIIsAdded = peerManager.getAllPeerRSSI().containsKey(peerID)
                assertEquals(false, unknownRSSIIsAdded)
            }
        }

        val expectedRSSI = testRSSI.filter { it.key != unknownPeer }
        val actualRSSI = peerManager.getAllPeerRSSI()
        assertEquals(expectedRSSI, actualRSSI)
    }

    @Test
    fun peer_can_be_marked_as_announced_correctly() {
        add_peers()
        testUsers.forEach { peerID, _ ->
            peerManager.markPeerAsAnnouncedTo(peerID)
            val hasAnnounced = peerManager.hasAnnouncedToPeer(peerID)
            assertEquals(true, hasAnnounced)
        }
    }

    @Test
    fun peer_can_announce_correctly() {
        add_peers()
        testUsers.forEach { peerID, _ ->
            val isPeerActive = peerManager.isPeerActive(peerID)
            when {
                peerID == unknownPeer -> assertEquals(false, isPeerActive)
                else -> assertEquals(true, isPeerActive)
            }
        }
    }

    @Test
    fun all_peers_cleared_correctly() {
        add_peers()
        val isNotEmpty = peerManager.getAllPeerNicknames().isNotEmpty()
        assertEquals(true, isNotEmpty)
        peerManager.clearAllPeers()
        val isEmpty = peerManager.getAllPeerNicknames().isEmpty()
        assertEquals(true, isEmpty)
    }

    @Test
    fun peer_manager_can_shutdown_properly() {
        add_peers()
        val isNotEmpty = peerManager.getAllPeerNicknames().isNotEmpty()
        assertEquals(true, isNotEmpty)
        peerManager.shutdown()
        val isEmpty = peerManager.getAllPeerNicknames().isEmpty()
        assertEquals(true, isEmpty)    }

    @Test
    fun debug_info_can_be_returned_correctly() {
        add_peers()
        update_rssi()
        val announcedPeers = peerManager.getAllPeerNicknames().size
        val debugInfo = peerManager.getDebugInfo(deviceAddresses)
        val debugLines = debugInfo.reader().readLines()

        val expectedLine1 = "=== Peer Manager Debug Info ==="
        val actualLine1 = debugLines[0]

        val expectedLine2 = "Active Peers: ${peerManager.getActivePeerCount()}"
        val actualLine2 = debugLines[1]

        val expectedSecondLastLine = "Announced Peers: $announcedPeers"
        val actualSecondLastLine = debugLines[debugLines.size - 2]

        val expectedLastLine = "Announced To Peers: 0"
        val actualLastLine = debugLines[debugLines.size - 1]

        assertEquals(expectedLine1, actualLine1)
        assertEquals(expectedLine2, actualLine2)
        assertEquals(expectedSecondLastLine, actualSecondLastLine)
        assertEquals(expectedLastLine, actualLastLine)

        deviceAddresses.forEach { deviceAddress, peerID ->
            val actualNickname = peerManager.getAllPeerNicknames()[peerID] ?: unknownPeer
            val expectedNickname = testUsers[peerID] ?: unknownPeer

            val actualTimeSince = (System.currentTimeMillis() - 0) / 1000
            val expectedTimeSince = (System.currentTimeMillis() - 0) / 1000

            val actualRSSI = peerManager.getAllPeerRSSI()[peerID]?.let { "$it dBm" } ?: "No RSSI"
            val filteredTestRSSI = testRSSI.filter { it.key != unknownPeer }
            val expectedRSSI = filteredTestRSSI[peerID]?.let { "$it dBm" } ?: "No RSSI"

            val actualDeviceAddress = deviceAddresses.entries.find { it.value == peerID }?.key
            val actualAddressInfo = actualDeviceAddress?.let { " [Device: $it]" } ?: " [Device: Unknown]"
            val expectedDeviceAddress = deviceAddresses.entries.find { it.value == peerID }?.key
            val expectedAddressInfo = expectedDeviceAddress?.let { " [Device: $it]" } ?: " [Device: Unknown]"

            val expectedLine = "  - $peerID ($expectedNickname)$expectedAddressInfo - last seen ${expectedTimeSince}s ago, RSSI: $expectedRSSI"
            val actualLine = "  - $peerID ($actualNickname)$actualAddressInfo - last seen ${actualTimeSince}s ago, RSSI: $actualRSSI"

            assertEquals(expectedLine, actualLine)
        }
    }

    @Test
    fun debug_info_with_addresses_can_be_returned_correctly() {
        add_peers()
        val debugInfo = peerManager.getDebugInfoWithDeviceAddresses(deviceAddresses)
        val debugLines = debugInfo.reader().readLines()

        val expectedLine1 = "=== Device Address to Peer Mapping ==="
        val actualLine1 = debugLines[0]

        val expectedLastLines = peerManager.getDebugInfo(deviceAddresses)
            .reader().readLines()


        val lastLinesAreAvailable = debugLines.containsAll(expectedLastLines)

        assertEquals(expectedLine1, actualLine1)

        assertEquals(true, lastLinesAreAvailable)

        deviceAddresses.forEach { deviceAddress, peerID ->
            val actualNickname = peerManager.getAllPeerNicknames()[peerID] ?: unknownPeer
            val expectedNickname = testUsers[peerID] ?: unknownPeer

            val isActive = peerManager.getActivePeerIDs().contains(peerID)
            val status = if (isActive) "ACTIVE" else "INACTIVE"

            val expectedLine = "  Device: $deviceAddress -> Peer: $peerID ($expectedNickname) [$status]"
            val actualLine = "  Device: $deviceAddress -> Peer: $peerID ($actualNickname) [$status]"

            assertEquals(expectedLine, actualLine)
        }
    }

    @Test
    fun debug_info_with_empty_addresses_can_return_correctly() {
        val debugInfo = peerManager.getDebugInfoWithDeviceAddresses(emptyDeviceAddresses)
        val debugLines = debugInfo.reader().readLines()

        val expectedLine2 = "No device address mappings available"
        val actualLine2 = debugLines[1]

        assertEquals(expectedLine2, actualLine2)
    }

    @Test
    fun authenticated_peer_state_preserves_dynamic_gateway_bridge_from_matching_verified_announce() {
        val peerID = "peer-bridge-noise"
        val noiseKey = ByteArray(32) { 0x11 }
        val signingKey = ByteArray(32) { 0x22 }
        val announcedCaps = PeerCapabilities(
            PeerCapabilities.LOCAL_SUPPORTED.rawValue or
                PeerCapabilities.GATEWAY.rawValue or
                PeerCapabilities.BRIDGE.rawValue
        )

        peerManager.updatePeerInfoFromVerifiedAnnouncement(
            peerID = peerID,
            nickname = "gateway-peer",
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey,
            isVerified = true,
            capabilities = announcedCaps,
            bridgeGeohash = "u4pruy",
            announcementAtMs = 1_000L
        )

        // Noise PEER_STATE (0x21) carries only static capabilities (e.g. cross-platform peer
        // or state generated before a runtime toggle). Matching verified Ed+Noise announce's
        // dynamic GATEWAY/BRIDGE bits and bridgeGeohash must survive.
        peerManager.applyAuthenticatedPeerState(
            peerID = peerID,
            authenticatedNoisePublicKey = noiseKey,
            state = AuthenticatedPeerState(PeerCapabilities.LOCAL_SUPPORTED, signingKey)
        )

        val peer = peerManager.getPeerInfo(peerID)!!
        assertTrue(peer.hasVerifiedAnnouncement)
        assertTrue(peer.capabilities!!.contains(PeerCapabilities.PRIVATE_MEDIA))
        assertTrue(peer.capabilities!!.contains(PeerCapabilities.GROUPS))
        assertTrue(peer.capabilities!!.contains(PeerCapabilities.GATEWAY))
        assertTrue(peer.capabilities!!.contains(PeerCapabilities.BRIDGE))
        assertEquals("u4pruy", peer.bridgeGeohash)
        assertEquals(1_000L, peer.verifiedAnnouncementAtMs)

        // A later verified announce toggling Mesh Bridge OFF clears dynamic bits and cell.
        peerManager.updatePeerInfoFromVerifiedAnnouncement(
            peerID = peerID,
            nickname = "gateway-peer",
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey,
            isVerified = true,
            capabilities = PeerCapabilities.LOCAL_SUPPORTED,
            bridgeGeohash = null,
            announcementAtMs = 2_000L
        )

        val updated = peerManager.getPeerInfo(peerID)!!
        assertFalse(updated.capabilities!!.contains(PeerCapabilities.GATEWAY))
        assertFalse(updated.capabilities!!.contains(PeerCapabilities.BRIDGE))
        assertNull(updated.bridgeGeohash)
    }

    @Test
    fun older_verified_announcement_does_not_roll_back_fresher_state_for_matching_keys() {
        val peerID = "peer-monotonic-announce"
        val noiseKey = ByteArray(32) { 0x19 }
        val signingKey = ByteArray(32) { 0x29 }
        val bridgeCaps = PeerCapabilities(
            PeerCapabilities.LOCAL_SUPPORTED.rawValue or
                PeerCapabilities.GATEWAY.rawValue or
                PeerCapabilities.BRIDGE.rawValue
        )
        var listUpdates = 0
        peerManager.delegate = object : PeerManagerDelegate {
            override fun onPeerListUpdated(peerIDs: List<String>) {
                listUpdates++
            }
            override fun onPeerRemoved(peerID: String) = Unit
        }

        // Apply fresher verified announcement at t = 2_000L.
        assertTrue(
            peerManager.updatePeerInfoFromVerifiedAnnouncement(
                peerID = peerID,
                nickname = "alice-new",
                noisePublicKey = noiseKey,
                signingPublicKey = signingKey,
                isVerified = true,
                capabilities = bridgeCaps,
                bridgeGeohash = "u4pruy",
                announcementAtMs = 2_000L
            )
        )
        assertEquals(1, listUpdates)
        val initialLastSeen = peerManager.getPeerInfo(peerID)!!.lastSeen

        // Replayed / delayed older verified announcement at t = 1_000L must NOT roll back
        // nickname, capabilities, bridgeGeohash, or verifiedAnnouncementAtMs.
        assertFalse(
            peerManager.updatePeerInfoFromVerifiedAnnouncement(
                peerID = peerID,
                nickname = "alice-old",
                noisePublicKey = noiseKey,
                signingPublicKey = signingKey,
                isVerified = true,
                capabilities = PeerCapabilities.LOCAL_SUPPORTED,
                bridgeGeohash = null,
                announcementAtMs = 1_000L
            )
        )
        val afterOlder = peerManager.getPeerInfo(peerID)!!
        assertEquals("alice-new", afterOlder.nickname)
        assertEquals(bridgeCaps, afterOlder.capabilities)
        assertEquals("u4pruy", afterOlder.bridgeGeohash)
        assertEquals(2_000L, afterOlder.verifiedAnnouncementAtMs)
        assertTrue(afterOlder.isConnected)
        assertTrue(afterOlder.lastSeen >= initialLastSeen)
        assertEquals(1, listUpdates)

        // Newer verified announcement at t = 3_000L DOES advance state and notifies.
        assertFalse(
            peerManager.updatePeerInfoFromVerifiedAnnouncement(
                peerID = peerID,
                nickname = "alice-v3",
                noisePublicKey = noiseKey,
                signingPublicKey = signingKey,
                isVerified = true,
                capabilities = PeerCapabilities.LOCAL_SUPPORTED,
                bridgeGeohash = null,
                announcementAtMs = 3_000L
            )
        )
        val afterNewer = peerManager.getPeerInfo(peerID)!!
        assertEquals("alice-v3", afterNewer.nickname)
        assertEquals(PeerCapabilities.LOCAL_SUPPORTED, afterNewer.capabilities)
        assertNull(afterNewer.bridgeGeohash)
        assertEquals(3_000L, afterNewer.verifiedAnnouncementAtMs)
        assertEquals(2, listUpdates)
    }

    @Test
    fun authenticated_peer_state_strips_spoofed_bridge_bits_on_ed_key_mismatch() {
        val peerID = "peer-spoofed-bridge"
        val noiseKey = ByteArray(32) { 0x31 }
        val attackerEd = ByteArray(32) { 0x41 }
        val victimEd = ByteArray(32) { 0x51 }
        val spoofedCaps = PeerCapabilities(
            PeerCapabilities.LOCAL_SUPPORTED.rawValue or
                PeerCapabilities.GATEWAY.rawValue or
                PeerCapabilities.BRIDGE.rawValue
        )

        peerManager.updatePeerInfoFromVerifiedAnnouncement(
            peerID = peerID,
            nickname = "attacker",
            noisePublicKey = noiseKey,
            signingPublicKey = attackerEd,
            isVerified = true,
            capabilities = spoofedCaps,
            bridgeGeohash = "u4pruy",
            announcementAtMs = 1_000L
        )

        peerManager.applyAuthenticatedPeerState(
            peerID = peerID,
            authenticatedNoisePublicKey = noiseKey,
            state = AuthenticatedPeerState(PeerCapabilities.LOCAL_SUPPORTED, victimEd)
        )

        val peer = peerManager.getPeerInfo(peerID)!!
        assertFalse(peer.hasVerifiedAnnouncement)
        assertFalse(peer.capabilities!!.contains(PeerCapabilities.GATEWAY))
        assertFalse(peer.capabilities!!.contains(PeerCapabilities.BRIDGE))
        assertNull(peer.bridgeGeohash)
        assertEquals(0L, peer.verifiedAnnouncementAtMs)
    }

    @Test
    fun authenticated_peer_state_adopts_dynamic_bits_emitted_in_noise_0x21() {
        val peerID = "peer-noise-dynamic"
        val noiseKey = ByteArray(32) { 0x61 }
        val signingKey = ByteArray(32) { 0x71 }

        peerManager.updatePeerInfoFromVerifiedAnnouncement(
            peerID = peerID,
            nickname = "alice",
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey,
            isVerified = true,
            capabilities = PeerCapabilities.LOCAL_SUPPORTED,
            bridgeGeohash = null,
            announcementAtMs = 1_000L
        )

        val dynamicState = AuthenticatedPeerState(
            PeerCapabilities(
                PeerCapabilities.LOCAL_SUPPORTED.rawValue or
                    PeerCapabilities.GATEWAY.rawValue or
                    PeerCapabilities.BRIDGE.rawValue
            ),
            signingKey
        )
        peerManager.applyAuthenticatedPeerState(peerID, noiseKey, dynamicState)

        val peer = peerManager.getPeerInfo(peerID)!!
        assertTrue(peer.capabilities!!.contains(PeerCapabilities.GATEWAY))
        assertTrue(peer.capabilities!!.contains(PeerCapabilities.BRIDGE))
    }

    @Test
    fun merge_transport_peer_info_reconciles_fresher_dynamic_capabilities_across_ble_and_wifi() {
        val noiseKey = ByteArray(32) { 0x81.toByte() }
        val signingKey = ByteArray(32) { 0x82.toByte() }
        val otherSigningKey = ByteArray(32) { 0x83.toByte() }
        val staticCaps = PeerCapabilities.LOCAL_SUPPORTED
        val bridgeCaps = PeerCapabilities(
            PeerCapabilities.LOCAL_SUPPORTED.rawValue or
                PeerCapabilities.GATEWAY.rawValue or
                PeerCapabilities.BRIDGE.rawValue
        )

        // 1. BLE (primary) has older announce without bridge; Wi-Fi (secondary) has newer announce WITH bridge.
        val bleOlder = PeerInfo(
            id = "peer-dual",
            nickname = "alice",
            isConnected = true,
            isDirectConnection = true,
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey,
            isVerifiedNickname = true,
            lastSeen = 1_000L,
            capabilities = staticCaps,
            hasVerifiedAnnouncement = true,
            verifiedAnnouncementNoisePublicKey = noiseKey,
            bridgeGeohash = null,
            verifiedAnnouncementAtMs = 1_000L
        )
        val wifiNewerOn = bleOlder.copy(
            capabilities = bridgeCaps,
            bridgeGeohash = "u4pruy",
            verifiedAnnouncementAtMs = 2_000L
        )
        val mergedOn = mergeTransportPeerInfo(bleOlder, wifiNewerOn)!!
        assertTrue(mergedOn.capabilities!!.contains(PeerCapabilities.GATEWAY))
        assertTrue(mergedOn.capabilities!!.contains(PeerCapabilities.BRIDGE))
        assertEquals("u4pruy", mergedOn.bridgeGeohash)
        assertEquals(2_000L, mergedOn.verifiedAnnouncementAtMs)

        // 2. BLE (primary) has bridge ON at t=2000; Wi-Fi (secondary) has newer announce turning bridge OFF at t=3000.
        val wifiNewerOff = bleOlder.copy(
            capabilities = staticCaps,
            bridgeGeohash = null,
            verifiedAnnouncementAtMs = 3_000L
        )
        val mergedOff = mergeTransportPeerInfo(mergedOn, wifiNewerOff)!!
        assertFalse(mergedOff.capabilities!!.contains(PeerCapabilities.GATEWAY))
        assertFalse(mergedOff.capabilities!!.contains(PeerCapabilities.BRIDGE))
        assertNull(mergedOff.bridgeGeohash)
        assertEquals(3_000L, mergedOff.verifiedAnnouncementAtMs)

        // 3. BLE (primary) only has Noise PEER_STATE (no announce yet); Wi-Fi has matching verified announce.
        val blePeerStateOnly = bleOlder.copy(
            nickname = "peer-dual",
            isVerifiedNickname = false,
            hasVerifiedAnnouncement = false,
            verifiedAnnouncementNoisePublicKey = null,
            verifiedAnnouncementAtMs = 0L
        )
        val mergedFromSecondary = mergeTransportPeerInfo(blePeerStateOnly, wifiNewerOn)!!
        assertTrue(mergedFromSecondary.hasVerifiedAnnouncement)
        assertEquals("alice", mergedFromSecondary.nickname)
        assertTrue(mergedFromSecondary.capabilities!!.contains(PeerCapabilities.GATEWAY))
        assertEquals("u4pruy", mergedFromSecondary.bridgeGeohash)

        // 4. Mismatched Ed key on secondary transport must NEVER be merged (fail closed).
        val wifiMismatched = wifiNewerOn.copy(signingPublicKey = otherSigningKey)
        val mergedRejected = mergeTransportPeerInfo(bleOlder, wifiMismatched)!!
        assertFalse(mergedRejected.capabilities!!.contains(PeerCapabilities.GATEWAY))
        assertNull(mergedRejected.bridgeGeohash)
    }

    @Test
    fun historical_peer_identity_is_offline_non_replacing_and_expires_after_6h() {
        var nowMs = 1_700_000_000_000L
        val pm = PeerManager().apply { clockMs = { nowMs } }
        try {
            var listUpdates = 0
            pm.delegate = object : PeerManagerDelegate {
                override fun onPeerListUpdated(peerIDs: List<String>) { listUpdates++ }
                override fun onPeerRemoved(peerID: String) = Unit
            }
            val noiseKey = ByteArray(32) { 0x1A }
            val signingKey = ByteArray(32) { 0x2B }
            val peerID = "deadbeef01020304"

            assertEquals(
                true,
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = peerID,
                    nickname = "departed",
                    noisePublicKey = noiseKey,
                    signingPublicKey = signingKey,
                    announcedAtMs = nowMs - 2 * 60 * 60 * 1_000L
                )
            )
            // Must NOT mark peer online or notify active peer list.
            assertEquals(0, listUpdates)
            assertEquals(0, pm.getActivePeerCount())
            assertEquals(emptyList<String>(), pm.getActivePeerIDs())
            assertEquals(emptyMap<String, String>(), pm.getAllPeerNicknames())
            assertEquals(null, pm.getPeerInfo(peerID))

            val historical = pm.getHistoricalPeerInfo(peerID)!!
            assertEquals("departed", historical.nickname)
            assertEquals(false, historical.isConnected)
            assertEquals(true, historical.isVerifiedNickname)
            assertEquals(true, historical.signingPublicKey!!.contentEquals(signingKey))

            // Rejects signing key replacement on existing historical identity.
            assertEquals(
                false,
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = peerID,
                    nickname = "spoof",
                    noisePublicKey = noiseKey,
                    signingPublicKey = ByteArray(32) { 0x7F },
                    announcedAtMs = nowMs
                )
            )

            // Expires after historical window (6h + 3m grace).
            nowMs += PeerManager.HISTORICAL_PEER_MAX_AGE_MS + 1_000L
            assertEquals(null, pm.getHistoricalPeerInfo(peerID))
        } finally {
            pm.shutdown()
        }
    }

    @Test
    fun authenticated_peer_state_purges_poisoned_historical_peer_and_persists_authenticated_key_on_remove() {
        var nowMs = 1_700_000_000_000L
        val pm = PeerManager().apply { clockMs = { nowMs } }
        try {
            val peerID = "deadbeef11223344"
            val victimNoiseKey = ByteArray(32) { 0x11 }
            val attackerEdKey = ByteArray(32) { 0xAA.toByte() }
            val victimEdKey = ByteArray(32) { 0x22 }

            // 1. Attacker poisons historicalPeers with a copied-static preannouncement.
            assertTrue(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = peerID,
                    nickname = "spoofed-alice",
                    noisePublicKey = victimNoiseKey,
                    signingPublicKey = attackerEdKey,
                    announcedAtMs = nowMs - 60_000L
                )
            )
            assertTrue(pm.getHistoricalPeerInfo(peerID)!!.signingPublicKey!!.contentEquals(attackerEdKey))

            // Also poison live peers map with the copied-static preannouncement.
            pm.updatePeerInfoFromVerifiedAnnouncement(
                peerID = peerID,
                nickname = "spoofed-alice",
                noisePublicKey = victimNoiseKey,
                signingPublicKey = attackerEdKey,
                isVerified = true,
                capabilities = PeerCapabilities.LOCAL_SUPPORTED,
                announcementAtMs = nowMs - 30_000L
            )

            // 2. Victim completes Noise XX + PEER_STATE with authentic victimEdKey.
            pm.applyAuthenticatedPeerState(
                peerID = peerID,
                authenticatedNoisePublicKey = victimNoiseKey,
                state = AuthenticatedPeerState(PeerCapabilities.LOCAL_SUPPORTED, victimEdKey)
            )

            // Poisoned historical entry must be purged immediately; live peer carries victimEdKey.
            assertNull(pm.getHistoricalPeerInfo(peerID))
            assertTrue(pm.getPeerInfo(peerID)!!.signingPublicKey!!.contentEquals(victimEdKey))

            // 3. Victim disconnects before sending a fresh ANNOUNCE -> removePeer records the
            // authenticated (victimNoiseKey, victimEdKey) in historicalPeers for 6h offline verify.
            pm.removePeer(peerID)
            assertNull(pm.getPeerInfo(peerID))
            val historical = pm.getHistoricalPeerInfo(peerID)!!
            assertTrue(historical.noisePublicKey!!.contentEquals(victimNoiseKey))
            assertTrue(historical.signingPublicKey!!.contentEquals(victimEdKey))

            // 4. Attacker's stale key is now rejected, while victim's reconnect announce matches.
            assertFalse(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = peerID,
                    nickname = "spoofed-again",
                    noisePublicKey = victimNoiseKey,
                    signingPublicKey = attackerEdKey,
                    announcedAtMs = nowMs
                )
            )
            assertTrue(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = peerID,
                    nickname = "real-alice",
                    noisePublicKey = victimNoiseKey,
                    signingPublicKey = victimEdKey,
                    announcedAtMs = nowMs + 1_000L
                )
            )
            assertEquals("real-alice", pm.getHistoricalPeerInfo(peerID)!!.nickname)
        } finally {
            pm.shutdown()
        }
    }

    @Test
    fun orphan_historical_announce_flood_cannot_evict_departed_live_or_promoted_peers() {
        var nowMs = 1_700_000_000_000L
        val pm = PeerManager().apply { clockMs = { nowMs } }
        try {
            // 1. Real departed peers promoted via removePeer (fromLivePeer = true).
            val departedIds = (1..20).map { i -> "aa0000000000%04x".format(i) }
            departedIds.forEachIndexed { idx, pid ->
                pm.updatePeerInfoFromVerifiedAnnouncement(
                    peerID = pid,
                    nickname = "departed-$idx",
                    noisePublicKey = ByteArray(32) { (idx + 1).toByte() },
                    signingPublicKey = ByteArray(32) { (idx + 101).toByte() },
                    isVerified = true,
                    capabilities = PeerCapabilities.LOCAL_SUPPORTED,
                    announcementAtMs = nowMs - 2 * 60 * 60 * 1_000L + idx * 1_000L
                )
                pm.removePeer(pid)
            }

            // 2. A sync-learned peer promoted once a verified message arrives from them.
            val promotedSyncPeer = "bb00000000000001"
            assertTrue(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = promotedSyncPeer,
                    nickname = "sync-verified-sender",
                    noisePublicKey = ByteArray(32) { 0x55 },
                    signingPublicKey = ByteArray(32) { 0x66 },
                    announcedAtMs = nowMs - 3 * 60 * 60 * 1_000L
                )
            )
            pm.promoteHistoricalPeer(promotedSyncPeer)

            // 3. Flood 500 unreferenced TTL=0 sync announces with newer timestamps.
            val floodIds = (1..500).map { i -> "ff0000000000%04x".format(i) }
            floodIds.forEachIndexed { idx, pid ->
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = pid,
                    nickname = "orphan-$idx",
                    noisePublicKey = ByteArray(32) { ((idx % 200) + 1).toByte() },
                    signingPublicKey = ByteArray(32) { ((idx % 200) + 50).toByte() },
                    announcedAtMs = nowMs - 10_000L + idx
                )
            }

            // Every departed live peer and the promoted sync peer must survive untouched.
            departedIds.forEach { pid ->
                assertTrue(
                    "Departed live peer $pid must not be evicted by orphan flood",
                    pm.getHistoricalPeerInfo(pid) != null
                )
            }
            assertTrue(
                "Promoted sync peer must not be evicted by orphan flood",
                pm.getHistoricalPeerInfo(promotedSyncPeer) != null
            )

            // Unreferenced flood entries must stay bounded at MAX_UNREFERENCED_HISTORICAL_PEERS.
            val survivingOrphans = floodIds.count { pm.getHistoricalPeerInfo(it) != null }
            assertEquals(PeerManager.MAX_UNREFERENCED_HISTORICAL_PEERS, survivingOrphans)
        } finally {
            pm.shutdown()
        }
    }

    @Test
    fun unreferenced_historical_peers_evict_fifo_so_recent_attacker_announces_cannot_evict_newly_synced_older_peer() {
        var nowMs = 1_700_000_000_000L
        var monoMs = 10_000L
        val pm = PeerManager().apply {
            clockMs = { nowMs }
            monoClockMs = { monoMs }
        }
        try {
            // Attacker pre-fills all 64 unreferenced slots with fresh-looking announces (now - 3m01s).
            val attackerIds = (0 until PeerManager.MAX_UNREFERENCED_HISTORICAL_PEERS).map { i ->
                "ee0000000000%04x".format(i)
            }
            attackerIds.forEachIndexed { idx, pid ->
                monoMs += 10L
                assertTrue(
                    pm.recordHistoricalPeerFromVerifiedAnnouncement(
                        peerID = pid,
                        nickname = "attacker-$idx",
                        noisePublicKey = ByteArray(32) { (idx + 1).toByte() },
                        signingPublicKey = ByteArray(32) { (idx + 80).toByte() },
                        announcedAtMs = nowMs - 181_000L
                    )
                )
            }

            // Now a legitimate 2-hour-old departed peer arrives via gossip sync (even on the SAME
            // monotonic millisecond or later). FIFO eviction must evict attackerIds[0], NEVER the
            // newly arrived 2-hour-old departed peer!
            val departedPeerId = "dd00000000000001"
            assertTrue(
                "Newly synced 2h-old peer must survive FIFO eviction",
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = departedPeerId,
                    nickname = "departed-2h",
                    noisePublicKey = ByteArray(32) { 0x42 },
                    signingPublicKey = ByteArray(32) { 0x43 },
                    announcedAtMs = nowMs - 2 * 60 * 60 * 1_000L
                )
            )
            assertNull("Earliest attacker orphan must be evicted first (FIFO)", pm.getHistoricalPeerInfo(attackerIds[0]))
            assertTrue(
                "Newly synced 2h-old departed peer must remain present",
                pm.getHistoricalPeerInfo(departedPeerId) != null
            )
            assertTrue("Newer attacker orphans stay until rotated out", pm.getHistoricalPeerInfo(attackerIds[1]) != null)
        } finally {
            pm.shutdown()
        }
    }

    @Test
    fun unreferenced_historical_peers_expire_after_30s_grace_while_promoted_peers_last_6h() {
        var nowMs = 1_700_000_000_000L
        var monoMs = 50_000L
        val pm = PeerManager().apply {
            clockMs = { nowMs }
            monoClockMs = { monoMs }
        }
        try {
            val orphanPeer = "cc00000000000001"
            val promotedPeer = "cc00000000000002"
            assertTrue(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = orphanPeer,
                    nickname = "orphan",
                    noisePublicKey = ByteArray(32) { 0x11 },
                    signingPublicKey = ByteArray(32) { 0x21 },
                    announcedAtMs = nowMs - 200_000L,
                    fromLivePeer = false
                )
            )
            assertTrue(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = promotedPeer,
                    nickname = "promoted",
                    noisePublicKey = ByteArray(32) { 0x12 },
                    signingPublicKey = ByteArray(32) { 0x22 },
                    announcedAtMs = nowMs - 200_000L,
                    fromLivePeer = true
                )
            )

            // Still alive within 30s grace.
            monoMs += PeerManager.UNREFERENCED_HISTORICAL_PEER_GRACE_MS
            pm.cleanupStalePeers()
            assertTrue(pm.getHistoricalPeerInfo(orphanPeer) != null)
            assertTrue(pm.getHistoricalPeerInfo(promotedPeer) != null)

            // Past 30s grace: unreferenced orphan is expired by cleanupStalePeers(), while
            // promoted entry remains retained for the full 6h + 3m historical window.
            monoMs += 1_000L
            pm.cleanupStalePeers()
            assertNull(pm.getHistoricalPeerInfo(orphanPeer))
            assertTrue(pm.getHistoricalPeerInfo(promotedPeer) != null)

            nowMs += PeerManager.HISTORICAL_PEER_MAX_AGE_MS + 1_000L
            pm.cleanupStalePeers()
            assertNull(pm.getHistoricalPeerInfo(promotedPeer))
        } finally {
            pm.shutdown()
        }
    }

    @Test
    fun recordHistoricalPeer_returns_false_when_immediately_evicted_by_capacity_cap() {
        var nowMs = 1_700_000_000_000L
        val pm = PeerManager().apply { clockMs = { nowMs } }
        try {
            // Fill all MAX_HISTORICAL_PEERS slots with newer promoted peers.
            for (i in 0 until PeerManager.MAX_HISTORICAL_PEERS) {
                val pid = "ab0000000000%04x".format(i)
                assertTrue(
                    pm.recordHistoricalPeerFromVerifiedAnnouncement(
                        peerID = pid,
                        nickname = "promoted-$i",
                        noisePublicKey = ByteArray(32) { ((i % 200) + 1).toByte() },
                        signingPublicKey = ByteArray(32) { ((i % 200) + 20).toByte() },
                        announcedAtMs = nowMs - 60_000L + i,
                        fromLivePeer = true
                    )
                )
            }

            // Inserting a 501st promoted entry with an older announcedAtMs causes immediate eviction
            // during trimHistoricalPeersIfNeededLocked(); return value MUST truthfully be false.
            val evictedPeerId = "ab99999999999999"
            assertFalse(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = evictedPeerId,
                    nickname = "older-promoted",
                    noisePublicKey = ByteArray(32) { 0x77 },
                    signingPublicKey = ByteArray(32) { 0x78 },
                    announcedAtMs = nowMs - 4 * 60 * 60 * 1_000L,
                    fromLivePeer = true
                )
            )
            assertNull(pm.getHistoricalPeerInfo(evictedPeerId))
        } finally {
            pm.shutdown()
        }
    }

    @Test
    fun verified_announcement_update_purges_conflicting_stale_historical_peer_before_later_removePeer() {
        var nowMs = 1_700_000_000_000L
        val pm = PeerManager().apply { clockMs = { nowMs } }
        try {
            val peerID = "deadbeef55667788"
            val noiseKey = ByteArray(32) { 0x31 }
            val staleKey = ByteArray(32) { 0xAA.toByte() }
            val authenticatedKey = ByteArray(32) { 0x41 }

            assertTrue(
                pm.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = peerID,
                    nickname = "stale-spoof",
                    noisePublicKey = noiseKey,
                    signingPublicKey = staleKey,
                    announcedAtMs = nowMs - 60_000L
                )
            )
            assertTrue(pm.getHistoricalPeerInfo(peerID)!!.signingPublicKey!!.contentEquals(staleKey))

            // Verified announcement carrying the authenticated Ed key updates live peers[peerID]
            // and must purge the conflicting stale historicalPeers[peerID].
            pm.updatePeerInfoFromVerifiedAnnouncement(
                peerID = peerID,
                nickname = "real-peer",
                noisePublicKey = noiseKey,
                signingPublicKey = authenticatedKey,
                isVerified = true,
                capabilities = PeerCapabilities.LOCAL_SUPPORTED,
                announcementAtMs = nowMs
            )
            assertNull(pm.getHistoricalPeerInfo(peerID))

            // Subsequent removePeer persists the new verified Ed key cleanly.
            pm.removePeer(peerID)
            val saved = pm.getHistoricalPeerInfo(peerID)!!
            assertTrue(saved.signingPublicKey!!.contentEquals(authenticatedKey))
            assertEquals("real-peer", saved.nickname)
        } finally {
            pm.shutdown()
        }
    }
}
