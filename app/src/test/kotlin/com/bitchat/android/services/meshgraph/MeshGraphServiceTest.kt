package com.bitchat.android.services.meshgraph

import org.junit.Assert.*
import org.junit.Test
import org.junit.Before

class MeshGraphServiceTest {

    private lateinit var service: MeshGraphService

    @Before
    fun setUp() {
        // Use the test-only API to reset the singleton state safely
        MeshGraphService.resetForTesting()
        service = MeshGraphService.getInstance()
    }

    @Test
    fun testUpdateFromAnnouncement_AddsNeighbors() {
        val origin = "PeerA"
        val neighbors = listOf("PeerB", "PeerC")
        val timestamp = 100UL

        service.updateFromAnnouncement(origin, "Alice", neighbors, timestamp)

        val snapshot = service.graphState.value
        // Verify nodes
        assertTrue(snapshot.nodes.any { it.peerID == "PeerA" })
        assertTrue(snapshot.nodes.any { it.peerID == "PeerB" })
        assertTrue(snapshot.nodes.any { it.peerID == "PeerC" })

        // Verify edges (unconfirmed because B and C haven't announced A)
        // A -> B
        val edgeAB = snapshot.edges.find { (it.a == "PeerA" && it.b == "PeerB") || (it.a == "PeerB" && it.b == "PeerA") }
        assertNotNull(edgeAB)
        assertFalse(edgeAB!!.isConfirmed)
        assertEquals("PeerA", edgeAB.confirmedBy)

        // A -> C
        val edgeAC = snapshot.edges.find { (it.a == "PeerA" && it.b == "PeerC") || (it.a == "PeerC" && it.b == "PeerA") }
        assertNotNull(edgeAC)
        assertFalse(edgeAC!!.isConfirmed)
        assertEquals("PeerA", edgeAC.confirmedBy)
    }

    @Test
    fun testUpdateFromAnnouncement_NewerTimestampReplacesNeighbors() {
        val origin = "PeerA"
        
        // Initial state: A -> {B, C}
        service.updateFromAnnouncement(origin, "Alice", listOf("PeerB", "PeerC"), 100UL)
        
        // Update: A -> {B, D} (newer timestamp)
        service.updateFromAnnouncement(origin, "Alice", listOf("PeerB", "PeerD"), 200UL)

        val snapshot = service.graphState.value
        
        // Verify Edge A-B exists
        assertNotNull(snapshot.edges.find { (it.a == "PeerA" && it.b == "PeerB") || (it.a == "PeerB" && it.b == "PeerA") })
        
        // Verify Edge A-D exists
        assertNotNull(snapshot.edges.find { (it.a == "PeerA" && it.b == "PeerD") || (it.a == "PeerD" && it.b == "PeerA") })
        
        // Verify Edge A-C does NOT exist
        assertNull(snapshot.edges.find { (it.a == "PeerA" && it.b == "PeerC") || (it.a == "PeerC" && it.b == "PeerA") })
    }

    @Test
    fun testUpdateFromAnnouncement_OlderTimestampIsIgnored() {
        val origin = "PeerA"
        
        // Initial state: A -> {B, C} at ts=200
        service.updateFromAnnouncement(origin, "Alice", listOf("PeerB", "PeerC"), 200UL)
        
        // Old Update: A -> {D} at ts=100
        service.updateFromAnnouncement(origin, "Alice", listOf("PeerD"), 100UL)

        val snapshot = service.graphState.value
        
        // Should still be {B, C}
        assertNotNull(snapshot.edges.find { (it.a == "PeerA" && it.b == "PeerB") || (it.a == "PeerB" && it.b == "PeerA") })
        assertNotNull(snapshot.edges.find { (it.a == "PeerA" && it.b == "PeerC") || (it.a == "PeerC" && it.b == "PeerA") })
        assertNull(snapshot.edges.find { (it.a == "PeerA" && it.b == "PeerD") || (it.a == "PeerD" && it.b == "PeerA") })
    }

    @Test
    fun testUpdateFromAnnouncement_NullNeighborsClearsList_TheFix() {
        val origin = "PeerA"
        
        // Initial state: A -> {B, C} at ts=100
        service.updateFromAnnouncement(origin, "Alice", listOf("PeerB", "PeerC"), 100UL)
        
        // Update with NULL neighbors (omitted TLV) at ts=200
        service.updateFromAnnouncement(origin, "Alice", null, 200UL)

        val snapshot = service.graphState.value
        
        // All edges from A should be gone
        val edgesFromA = snapshot.edges.filter { it.a == "PeerA" || it.b == "PeerA" }
        assertTrue("Edges from PeerA should be empty after null update", edgesFromA.isEmpty())
        
        // Nodes B and C might still exist if they were added to the node list, but connected edges are gone.
        // Actually, publishSnapshot collects nodes from nicknames and announcements.
        // Since we provided nicknames for PeerA, it should be there.
        // PeerB and PeerC were only in announcements. Since A's announcement is cleared, and B/C never announced, 
        // they might disappear from the node list if 'nicknames' doesn't contain them.
        // Let's check edges primarily as that's what routing cares about.
    }
    
    @Test
    fun testUpdateFromAnnouncement_NullNeighborsWithOlderTimestampIsIgnored() {
        val origin = "PeerA"
        
        // Initial state: A -> {B, C} at ts=200
        service.updateFromAnnouncement(origin, "Alice", listOf("PeerB", "PeerC"), 200UL)
        
        // Old Update with NULL neighbors at ts=100
        service.updateFromAnnouncement(origin, "Alice", null, 100UL)

        val snapshot = service.graphState.value
        
        // Should still be {B, C} because the null update was older
        assertFalse(snapshot.edges.isEmpty())
        assertNotNull(snapshot.edges.find { (it.a == "PeerA" && it.b == "PeerB") || (it.a == "PeerB" && it.b == "PeerA") })
    }

    @Test
    fun removePeer_RemovesInboundAndOutboundGraphReferences() {
        service.updateFromAnnouncement("PeerA", "Alice", listOf("PeerB"), 100UL)
        service.updateFromAnnouncement("PeerB", "Bob", listOf("PeerA", "PeerC"), 100UL)
        service.updateFromAnnouncement("PeerC", "Carol", listOf("PeerB"), 100UL)

        service.removePeer("PeerB")

        val snapshot = service.graphState.value
        assertFalse(snapshot.nodes.any { it.peerID == "PeerB" })
        assertFalse(snapshot.edges.any { it.a == "PeerB" || it.b == "PeerB" })
        assertTrue(snapshot.nodes.any { it.peerID == "PeerA" })
        assertTrue(snapshot.nodes.any { it.peerID == "PeerC" })
    }

    @Test
    fun freshnessAndConfirmedNeighborRespectMonotonicClock() {
        var nowMs = 5_000L
        MeshGraphService.resetForTesting { nowMs }
        val timedService = MeshGraphService.getInstance()

        timedService.updateFromAnnouncement("PeerA", "Alice", listOf("PeerB"), 100UL)
        timedService.updateFromAnnouncement("PeerB", "Bob", listOf("PeerA"), 100UL)

        assertTrue(timedService.isFreshAnnouncement("PeerA"))
        assertTrue(timedService.isFreshConfirmedNeighbor("PeerA", "PeerB"))

        // Exactly at the freshness boundary is still fresh
        nowMs += MeshGraphService.DEFAULT_EDGE_MAX_AGE_MS
        assertTrue(timedService.isFreshAnnouncement("PeerA"))
        assertTrue(timedService.isFreshConfirmedNeighbor("PeerA", "PeerB"))

        // 1ms past expiry invalidates freshness and confirmed-edge status
        nowMs += 1L
        assertFalse(timedService.isFreshAnnouncement("PeerA"))
        assertFalse(timedService.isFreshConfirmedNeighbor("PeerA", "PeerB"))

        // Refreshing only PeerA is not enough until PeerB is also fresh
        timedService.updateFromAnnouncement("PeerA", "Alice", listOf("PeerB"), 200UL)
        assertTrue(timedService.isFreshAnnouncement("PeerA"))
        assertFalse(timedService.isFreshConfirmedNeighbor("PeerA", "PeerB"))

        timedService.updateFromAnnouncement("PeerB", "Bob", listOf("PeerA"), 200UL)
        assertTrue(timedService.isFreshConfirmedNeighbor("PeerA", "PeerB"))
    }

    @Test
    fun removeDirectEdge_ClearsOnlyTargetEdge() {
        service.updateFromAnnouncement("PeerA", "Alice", listOf("PeerB", "PeerC"), 100UL)
        service.updateFromAnnouncement("PeerB", "Bob", listOf("PeerA", "PeerC"), 100UL)
        service.updateFromAnnouncement("PeerC", "Carol", listOf("PeerA", "PeerB"), 100UL)

        assertTrue(service.isFreshConfirmedNeighbor("PeerA", "PeerB"))
        assertTrue(service.isFreshConfirmedNeighbor("PeerA", "PeerC"))

        service.removeDirectEdge("PeerA", "PeerB")

        assertFalse(service.isFreshConfirmedNeighbor("PeerA", "PeerB"))
        assertTrue(service.isFreshConfirmedNeighbor("PeerA", "PeerC"))
        assertTrue(service.isFreshConfirmedNeighbor("PeerB", "PeerC"))
    }

    @Test
    fun updateFromAnnouncement_EvictsOldestPeerAboveCapacity() {
        var nowMs = 1_000L
        MeshGraphService.resetForTesting { nowMs }
        val boundedService = MeshGraphService.getInstance()

        val totalPeers = MeshGraphService.MAX_TRACKED_PEERS + 5
        for (i in 0 until totalPeers) {
            nowMs += 10L
            boundedService.updateFromAnnouncement("peer-%04d".format(i), null, emptyList(), (i + 1).toULong())
        }

        // Oldest 5 peers were evicted while newest remain fresh
        for (i in 0 until 5) {
            assertFalse(boundedService.isFreshAnnouncement("peer-%04d".format(i)))
        }
        assertTrue(boundedService.isFreshAnnouncement("peer-%04d".format(totalPeers - 1)))
        assertEquals(MeshGraphService.MAX_TRACKED_PEERS, boundedService.graphState.value.nodes.size)
    }

    @Test
    fun updateFromAnnouncement_CapacityEvictionNeverEvictsPinnedLocalPeer() {
        var nowMs = 1_000L
        MeshGraphService.resetForTesting { nowMs }
        val boundedService = MeshGraphService.getInstance()

        val localPeer = "0000000000000001"
        boundedService.setLocalPeerID(localPeer)
        boundedService.updateFromAnnouncement(localPeer, "Me", emptyList(), 1UL)

        val floodCount = MeshGraphService.MAX_TRACKED_PEERS + 10
        for (i in 0 until floodCount) {
            nowMs += 10L
            boundedService.updateFromAnnouncement("flood-%04d".format(i), null, emptyList(), (i + 2).toULong())
        }

        assertTrue("Pinned local peer must survive announce flood eviction", boundedService.isFreshAnnouncement(localPeer))
        assertFalse("Oldest non-local flood peer should be evicted", boundedService.isFreshAnnouncement("flood-0000"))
        assertEquals(MeshGraphService.MAX_TRACKED_PEERS, boundedService.graphState.value.nodes.size)
    }
}
