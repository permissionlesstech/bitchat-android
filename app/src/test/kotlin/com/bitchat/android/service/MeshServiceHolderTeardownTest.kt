package com.bitchat.android.service

import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.identity.scope.IdentityTeardown
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.sync.GossipSyncManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

class MeshServiceHolderTeardownTest {
    @Test
    fun `holder teardown clears the shared gossip manager and the attached mesh`() {
        val teardown = IdentityTeardown()
        val holder = testMeshServiceHolder(teardown)
        val gossip: GossipSyncManager = mock()
        holder.setGossipManager(gossip) { it }
        holder.attach(mock<BluetoothMeshService>())
        assertNotNull(holder.sharedGossipSyncManager)

        assertEquals(emptyList<String>(), teardown.runAll())

        assertNull(holder.sharedGossipSyncManager)
        verify(gossip).stop()
    }

    @Test
    fun `an ended holder stops what it holds and builds nothing for a late reader`() {
        val teardown = IdentityTeardown()
        val holder = testMeshServiceHolder(teardown)
        val mesh = mock<BluetoothMeshService> { on { isReusable() } doReturn false }
        holder.attach(mesh)

        assertEquals(emptyList<String>(), teardown.runAll())

        verify(mesh).stopServices()
        // The factories in this holder throw, so a build would fail this test.
        assertSame(mesh, holder.getOrCreate(mock()))
    }

    @Test
    fun `an ended holder with no mesh refuses rather than builds one`() {
        val teardown = IdentityTeardown()
        val holder = testMeshServiceHolder(teardown)
        teardown.runAll()

        val failure = assertThrows(IllegalStateException::class.java) { holder.getUnifiedOrCreate(mock()) }

        assertEquals("the identity has ended", failure.message)
    }

    @Test
    fun `a holder whose identity is being wiped hands out the mesh it holds and builds none`() {
        val identity = testIdentityHolder()
        var builds = 0
        val holder = testMeshServiceHolder(identityHolder = identity, newBluetooth = {
            builds++
            mock()
        })
        val stopped = mock<BluetoothMeshService> { on { isReusable() } doReturn false }
        holder.attach(stopped)
        identity.beginEnding()

        assertSame(stopped, holder.getOrCreate(mock()))
        assertEquals(0, builds)

        // A wipe that was called off leaves an identity that builds again.
        identity.cancelEnding()
        assertNotSame(stopped, holder.getOrCreate(mock()))
        assertEquals(1, builds)
    }

    @Test
    fun `a holder with no mesh refuses rather than builds one while its identity is being wiped`() {
        val identity = testIdentityHolder()
        val holder = testMeshServiceHolder(identityHolder = identity, newBluetooth = { mock() })
        identity.beginEnding()

        val failure = assertThrows(IllegalStateException::class.java) { holder.getUnifiedOrCreate(mock()) }

        assertEquals("the identity is being wiped", failure.message)
    }

    @Test
    fun `a panic's wipe waits for a mesh being built rather than starting under it`() {
        val teardown = IdentityTeardown()
        val buildStarted = CountDownLatch(1)
        val buildInFlight = AtomicBoolean(false)
        val wipeStartedDuringBuild = AtomicBoolean(false)
        val panic = FutureTask {
            SecureIdentityStateManager.excludingOtherThreads {
                wipeStartedDuringBuild.set(buildInFlight.get())
                teardown.runAll()
            }
        }
        val panicThread = Thread(panic).apply { isDaemon = true }
        val built = mock<BluetoothMeshService>()
        val holder = testMeshServiceHolder(teardown, newBluetooth = {
            buildInFlight.set(true)
            buildStarted.countDown()
            // The panic now waits either for the storage or, inside it, for this holder's lock.
            awaitWaiting(panicThread)
            buildInFlight.set(false)
            built
        })
        val building = FutureTask { holder.getOrCreate(mock()) }
        Thread(building).apply { isDaemon = true }.start()
        assertTrue(buildStarted.await(10, TimeUnit.SECONDS))

        panicThread.start()

        assertSame(built, building.get(10, TimeUnit.SECONDS))
        assertEquals(emptyList<String>(), panic.get(10, TimeUnit.SECONDS))
        // A build opens the identity's storage. Had the wipe been inside the storage by then, the
        // build would wait for the wipe and the wipe's teardown for the holder: neither would end.
        assertFalse(wipeStartedDuringBuild.get())
        verify(built).stopServices()
    }

    private fun awaitWaiting(thread: Thread) {
        val waiting = setOf(Thread.State.BLOCKED, Thread.State.WAITING, Thread.State.TIMED_WAITING)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (thread.state !in waiting) {
            check(System.nanoTime() < deadline) { "the panic never reached a lock" }
            Thread.onSpinWait()
        }
    }
}
