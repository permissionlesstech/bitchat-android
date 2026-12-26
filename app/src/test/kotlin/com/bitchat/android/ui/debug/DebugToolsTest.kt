package com.bitchat.android.ui.debug

import com.bitchat.android.diagnostics.DebugMessage
import com.bitchat.android.diagnostics.DebugScanResult
import com.bitchat.android.diagnostics.DebugSettingsManager.MeshVisualEvent
import com.bitchat.android.net.TorLogLine
import com.bitchat.android.services.meshgraph.MeshGraphService.GraphEdge
import com.bitchat.android.services.meshgraph.MeshGraphService.GraphNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugToolsTest {

    // MARK: - Traffic

    @Test
    fun `packets counted before the screen opened are not drawn as a burst`() {
        val sampler = RateSampler(window = 4)
        assertTrue(sampler.sample(mapOf("a" to 500L)).isEmpty())
        assertEquals(mapOf("a" to listOf(0, 0, 0, 3)), sampler.sample(mapOf("a" to 503L)))
    }

    @Test
    fun `the chart falls back to zero and drops the key once traffic stops`() {
        val sampler = RateSampler(window = 3)
        sampler.sample(emptyMap())
        val totals = mapOf("a" to 2L)

        assertEquals(listOf(0, 0, 2), sampler.sample(totals)["a"])
        assertEquals(listOf(0, 2, 0), sampler.sample(totals)["a"])
        assertEquals(listOf(2, 0, 0), sampler.sample(totals)["a"])
        assertTrue(sampler.sample(totals).isEmpty())
    }

    @Test
    fun `every packet appears in exactly one sample`() {
        val sampler = RateSampler(window = 10)
        listOf(0L, 1L, 1L, 6L, 7L, 20L).forEach { sampler.sample(mapOf("a" to it)) }
        assertEquals(20, sampler.series.getValue("a").sum())
    }

    @Test
    fun `reset drops stale history and re-baselines so resumed traffic is not a spike`() {
        val sampler = RateSampler(window = 4)
        sampler.sample(mapOf("a" to 10L))
        assertEquals(listOf(0, 0, 0, 5), sampler.sample(mapOf("a" to 15L))["a"])

        sampler.reset()
        assertTrue(sampler.series.isEmpty())
        assertTrue(sampler.sample(mapOf("a" to 500L)).isEmpty())
        assertEquals(listOf(0, 0, 0, 2), sampler.sample(mapOf("a" to 502L))["a"])
    }

    // MARK: - Topology

    private fun graph(vararg ids: String, edges: List<GraphEdge> = emptyList()) = MeshGraphState().apply {
        setSize(320f, 300f)
        setTopology(ids.map { GraphNode(it, null) }, edges)
    }

    private fun MeshGraphState.stepsUntilRest(limit: Int = 5_000): Int =
        generateSequence(0) { it + 1 }.take(limit).firstOrNull { !step() } ?: limit

    @Test
    fun `the layout comes to rest, so an idle graph costs no frames`() {
        val state = graph("a", "b", "c", "d", edges = listOf(GraphEdge("a", "b", true), GraphEdge("b", "c", true)))
        assertTrue(state.stepsUntilRest() < 1_000)
        assertFalse(state.step())
    }

    @Test
    fun `a packet animates its node and then the graph rests again`() {
        val state = graph("a", "b")
        state.stepsUntilRest()

        state.onEvent(MeshVisualEvent.PacketActivity("a"))
        assertTrue(state.step())
        assertTrue(state.stepsUntilRest() < 100)
    }

    @Test
    fun `a crowded mesh stays inside the card`() {
        val ids = (0 until 40).map { "peer$it" }.toTypedArray()
        val state = graph(*ids)
        state.stepsUntilRest()

        ids.forEach { id ->
            val position = state.positionOf(id)!!
            assertTrue("$id at $position", position.x in 0f..320f && position.y in 0f..300f)
        }
    }

    @Test
    fun `only a touch on a node is claimed, so the page scrolls everywhere else`() {
        val state = graph("a")
        state.stepsUntilRest()
        val node = state.positionOf("a")!!

        assertEquals("a", state.nodeAt(node.x + 10f, node.y))
        assertNull(state.nodeAt(node.x + 100f, node.y))
    }

    @Test
    fun `the same mesh always settles into the same picture`() {
        val edges = listOf(GraphEdge("a", "b", true), GraphEdge("a", "c", true))
        val first = graph("a", "b", "c", edges = edges).apply { stepsUntilRest() }
        val second = graph("a", "b", "c", edges = edges).apply { stepsUntilRest() }
        listOf("a", "b", "c").forEach { assertEquals(first.positionOf(it), second.positionOf(it)) }
    }

    @Test
    fun `transport icons mark only our own direct links`() {
        val direct = setOf("b")
        assertTrue(isDirectLink(GraphEdge("a", "b", true), direct, localPeerID = "a"))
        assertTrue(isDirectLink(GraphEdge("b", "a", true), direct, localPeerID = "a"))
        assertFalse(isDirectLink(GraphEdge("b", "c", true), direct, localPeerID = "a"))
    }

    @Test
    fun `a peer that joins or leaves fades, and then the graph rests again`() {
        fun nodes(vararg ids: String) = ids.map { GraphNode(it, null) }
        val link = GraphEdge("a", "b", true)
        val state = graph("a", "b", edges = listOf(link))
        assertEquals("a new graph is simply there", 1f, state.presenceOf("b"))
        state.stepsUntilRest()

        state.setTopology(nodes("a", "b", "c"), listOf(link))
        assertEquals(0f, state.presenceOf("c"))
        assertTrue(state.step())
        assertTrue(state.presenceOf("c")!! in 0.01f..0.5f)
        assertTrue(state.stepsUntilRest() < 1_000)
        assertEquals(1f, state.presenceOf("c"))

        val before = state.positionOf("b")
        state.setTopology(nodes("a", "c"), emptyList())
        state.step()
        assertTrue(state.presenceOf("b")!! in 0.5f..0.99f)
        assertEquals("it fades where it stood", before, state.positionOf("b"))
        assertNull("it can no longer be dragged", state.nodeAt(before!!.x, before.y)?.takeIf { it == "b" })
        assertTrue(state.stepsUntilRest() < 1_000)
        assertNull(state.presenceOf("b"))
        assertFalse(state.step())
    }

    @Test
    fun `with animations off a peer is there or gone after one frame`() {
        val state = graph("a", "b")
        state.setTopology(listOf(GraphNode("a", null), GraphNode("c", null)), emptyList())
        state.step(fade = 1f)
        assertNull(state.presenceOf("b"))
        assertEquals(1f, state.presenceOf("c"))
    }

    // MARK: - Lists and controls

    @Test
    fun `scan results keep their place when a device advertises again`() {
        fun result(address: String, peerID: String? = null) = DebugScanResult(null, address, -60, peerID)
        val before = listOf(result("02:01"), result("02:02"), result("02:03", peerID = "p"))
        val after = listOf(before[1], before[2], before[0])

        assertEquals(listOf("02:03", "02:01", "02:02"), before.inStableOrder().map { it.deviceAddress })
        assertEquals(
            before.inStableOrder().map { it.deviceAddress },
            after.inStableOrder().map { it.deviceAddress }
        )
    }

    @Test
    fun `scan results deduplicate by address keeping the newest entry`() {
        val older = DebugScanResult("old", "02:01", -80, null)
        val newer = DebugScanResult("new", "02:01", -55, "peer1")

        val ordered = listOf(older, newer).inStableOrder()
        assertEquals(1, ordered.size)
        assertEquals(newer, ordered.single())
    }

    @Test
    fun `sliders snap to the nearest step and stay in range`() {
        assertEquals(8, snapToStep(7.6f, 1..32, step = 1))
        assertEquals(400, snapToStep(403f, 128..1024, step = 16))
        assertEquals(500, snapToStep(497f, 10..1000, step = 10))
        assertEquals(1024, snapToStep(2_000f, 128..1024, step = 16))
    }

    @Test
    fun `log lines are newest first with unique ids`() {
        val mesh = List(3) { DebugMessage.PeerEvent("event $it") }.toMeshLogLines()
        assertEquals(listOf("event 2", "event 1", "event 0"), mesh.map { it.text })
        assertEquals(3, mesh.map { it.id }.toSet().size)

        val tor = listOf(TorLogLine(0, 1, "ok"), TorLogLine(1, 2, "ERROR: failed")).toTorLogLines()
        assertEquals(listOf(true, false), tor.map { it.isError })
    }
}
