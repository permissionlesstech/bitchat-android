package com.bitchat.android.identity.scope

import com.bitchat.android.panic.testPanicMarker
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityHolderTest {

    private val builds = AtomicInteger()
    private val log = CopyOnWriteArrayList<String>()
    private var failedNames: List<String> = emptyList()

    private val builder = Provider<IdentityComponentBuilder> {
        object : IdentityComponentBuilder {
            override fun build(): IdentityComponent {
                builds.incrementAndGet()
                log += "build"
                return object : IdentityComponent {}
            }
        }
    }

    private val ender = IdentityEnder {
        log += "end"
        failedNames
    }

    private val marker = testPanicMarker()

    private fun holder() = IdentityHolder(builder, ender, marker)

    @Test
    fun `nothing is built until current is read`() {
        holder()
        assertEquals(0, builds.get())
    }

    @Test
    fun `current is built once and stays the same`() {
        val holder = holder()
        assertSame(holder.current, holder.current)
        assertEquals(1, builds.get())
    }

    @Test
    fun `concurrent first reads build one identity`() {
        val holder = holder()
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        try {
            val reads = (1..threads).map {
                pool.submit<IdentityComponent> {
                    start.await()
                    holder.current
                }
            }
            start.countDown()
            val seen = reads.map { it.get(10, TimeUnit.SECONDS) }
            assertTrue(seen.all { it === seen.first() })
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, builds.get())
    }

    @Test
    fun `no identity is built while the marker is pending`() {
        val holder = holder()
        marker.set()

        val thrown = assertThrows(IllegalStateException::class.java) { holder.current }

        assertEquals("identity wipe pending", thrown.message)
        assertEquals(0, builds.get())

        marker.clear()
        assertSame(holder.current, holder.current)
    }

    @Test
    fun `end runs the wipe after the identity ended and builds nothing`() {
        val holder = holder()
        holder.current
        marker.set()
        holder.beginEnding()
        log.clear()

        val failed = holder.end { log += "wipe" }

        assertEquals(listOf("end", "wipe"), log.toList())
        assertEquals(emptyList<String>(), failed)
        assertEquals(1, builds.get())
        assertTrue("no identity follows in this process", holder.ending.value)
    }

    @Test
    fun `after end no read builds an identity while the marker is pending`() {
        val holder = holder()
        holder.current
        marker.set()

        holder.end { }

        assertThrows(IllegalStateException::class.java) { holder.current }
        assertThrows(IllegalStateException::class.java) { holder.current }
        assertEquals(1, builds.get())
    }

    @Test
    fun `end before any read ends nothing and still wipes`() {
        val holder = holder()
        marker.set()

        holder.end { log += "wipe" }

        assertEquals(listOf("wipe"), log.toList())
        assertEquals(0, builds.get())
    }

    @Test
    fun `end wipes whatever the teardown did and names what failed`() {
        val holder = holder()
        holder.current
        marker.set()
        failedNames = listOf("relay")
        log.clear()

        assertEquals(listOf("relay"), holder.end { log += "wipe" })
        assertEquals(listOf("end", "wipe"), log.toList())
    }

    @Test
    fun `end wipes even when the teardown throws`() {
        val throwing = IdentityHolder(builder, IdentityEnder { error("synthetic teardown failure") }, marker)
        throwing.current
        marker.set()
        log.clear()

        val failed = throwing.end { log += "wipe" }

        assertEquals(listOf("wipe"), log.toList())
        assertEquals(1, failed.size)
        assertThrows(IllegalStateException::class.java) { throwing.current }
    }

    @Test
    fun `a reader on another thread waits for end and then finds the marker`() {
        val holder = holder()
        holder.current
        marker.set()
        val wipeStarted = CountDownLatch(1)
        val releaseWipe = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val ending = pool.submit {
                holder.end {
                    wipeStarted.countDown()
                    releaseWipe.await(10, TimeUnit.SECONDS)
                }
            }
            assertTrue(wipeStarted.await(10, TimeUnit.SECONDS))
            val reader = Executors.newSingleThreadExecutor()
            try {
                val read = reader.submit<Any> { holder.current }
                assertThrows(TimeoutException::class.java) { read.get(200, TimeUnit.MILLISECONDS) }
                releaseWipe.countDown()
                ending.get(10, TimeUnit.SECONDS)
                val failure = assertThrows(ExecutionException::class.java) { read.get(10, TimeUnit.SECONDS) }
                assertTrue(failure.cause is IllegalStateException)
            } finally {
                reader.shutdownNow()
            }
            assertEquals(1, builds.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `once the marker is cleared after end the next read builds`() {
        val holder = holder()
        holder.current
        marker.set()
        holder.beginEnding()
        holder.end { }

        // Only the next process's startup wipe clears the marker. A device test, which cannot
        // outlive its process, clears it the same way to stand in for that process.
        marker.clear()

        holder.current
        assertEquals(2, builds.get())
        assertFalse(holder.ending.value)
    }

}
