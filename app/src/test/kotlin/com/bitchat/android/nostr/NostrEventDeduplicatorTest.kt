package com.bitchat.android.nostr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class NostrEventDeduplicatorTest {
    @Test
    fun `isDuplicate flags a repeated event id`() {
        val deduplicator = NostrEventDeduplicator(maxCapacity = 10)

        assertEquals(false, deduplicator.isDuplicate("event-1"))
        assertEquals(true, deduplicator.isDuplicate("event-1"))
    }

    @Test
    fun `capacity evicts the least recently used event id`() {
        val deduplicator = NostrEventDeduplicator(maxCapacity = 2)

        deduplicator.isDuplicate("a")
        deduplicator.isDuplicate("b")
        deduplicator.isDuplicate("c") // evicts "a"

        assertTrue(deduplicator.contains("b"))
        assertTrue(deduplicator.contains("c"))
        assertEquals(false, deduplicator.contains("a"))
    }

    /**
     * totalChecks used to be incremented outside the lruLock that guards every other
     * mutation in this class, so concurrent callers could race on the read-modify-write
     * and lose increments. Every other counter (duplicateCount, evictionCount) was
     * already incremented under the lock, which is why only this one drifted.
     */
    @Test
    fun `totalChecks counts every call exactly once under concurrent access`() {
        val deduplicator = NostrEventDeduplicator(maxCapacity = 10_000)
        val threadCount = 8
        val checksPerThread = 2_000
        val executor = Executors.newFixedThreadPool(threadCount)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threadCount)

        repeat(threadCount) { threadIndex ->
            executor.submit {
                start.await()
                repeat(checksPerThread) { callIndex ->
                    deduplicator.isDuplicate("thread-$threadIndex-event-$callIndex")
                }
                done.countDown()
            }
        }

        start.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        executor.shutdown()

        assertEquals(
            (threadCount * checksPerThread).toLong(),
            deduplicator.getStats().totalChecks
        )
    }

    @Test
    fun `processEvent rejects forged copy without poisoning cache and drops repeats of verified id`() {
        val deduplicator = NostrEventDeduplicator(maxCapacity = 10)
        val identity = NostrIdentity.generate()
        val genuine = NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = 1_700_000_000,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = listOf(listOf("g", "u4pruy")),
            content = "authentic-message"
        ).sign(identity.privateKeyHex)
        val forged = genuine.copy(sig = "00".repeat(64))
        assertEquals(genuine.id, forged.id)
        assertFalse(forged.isValidSignature())

        val processed = mutableListOf<NostrEvent>()
        assertFalse(deduplicator.processEvent(forged) { processed += it })
        assertTrue(processed.isEmpty())
        assertFalse(deduplicator.contains(genuine.id))
        assertEquals(1L, deduplicator.getStats().totalChecks)
        assertEquals(0L, deduplicator.getStats().duplicateCount)

        assertTrue(deduplicator.processEvent(genuine) { processed += it })
        assertEquals(listOf(genuine), processed)
        assertTrue(deduplicator.contains(genuine.id))
        assertEquals(2L, deduplicator.getStats().totalChecks)
        assertEquals(0L, deduplicator.getStats().duplicateCount)

        assertFalse(
            deduplicator.processEvent(
                genuine,
                verify = { throw AssertionError("verify must not run for admitted ID") }
            ) { processed += it }
        )
        assertFalse(
            deduplicator.processEvent(
                forged,
                verify = { throw AssertionError("verify must not run for admitted ID") }
            ) { processed += it }
        )
        assertEquals(1, processed.size)
        assertEquals(4L, deduplicator.getStats().totalChecks)
        assertEquals(2L, deduplicator.getStats().duplicateCount)
    }

    @Test
    fun `processEvent drops in-flight event when clear runs during verification and handles concurrent duplicates once`() {
        val deduplicator = NostrEventDeduplicator(maxCapacity = 10)
        val identity = NostrIdentity.generate()
        fun signed(at: Int, content: String) = NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = at,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = emptyList(),
            content = content
        ).sign(identity.privateKeyHex)

        val executor = Executors.newFixedThreadPool(2)
        try {
            val preClearEvent = signed(1_700_000_000, "pre-clear")
            val enteredVerify = CountDownLatch(1)
            val clearDone = CountDownLatch(1)
            val clearedProcessed = AtomicInteger(0)
            val preClearFuture = executor.submit<Boolean> {
                deduplicator.processEvent(
                    preClearEvent,
                    verify = {
                        enteredVerify.countDown()
                        assertTrue(clearDone.await(5, TimeUnit.SECONDS))
                        true
                    }
                ) { clearedProcessed.incrementAndGet() }
            }
            assertTrue(enteredVerify.await(5, TimeUnit.SECONDS))
            deduplicator.clear()
            clearDone.countDown()

            assertFalse(preClearFuture.get(5, TimeUnit.SECONDS))
            assertEquals(0, clearedProcessed.get())
            assertFalse(deduplicator.contains(preClearEvent.id))
            assertEquals(0L, deduplicator.getStats().totalChecks)

            val raceEvent = signed(1_700_000_001, "concurrent-valid")
            val bothVerifying = CountDownLatch(2)
            val releaseVerify = CountDownLatch(1)
            val raceProcessed = AtomicInteger(0)
            val futures = List(2) {
                executor.submit<Boolean> {
                    deduplicator.processEvent(
                        raceEvent,
                        verify = {
                            bothVerifying.countDown()
                            assertTrue(releaseVerify.await(5, TimeUnit.SECONDS))
                            it.isValidSignature()
                        }
                    ) { raceProcessed.incrementAndGet() }
                }
            }
            assertTrue(bothVerifying.await(5, TimeUnit.SECONDS))
            releaseVerify.countDown()

            assertEquals(1, futures.count { it.get(5, TimeUnit.SECONDS) })
            assertEquals(1, raceProcessed.get())
            assertEquals(2L, deduplicator.getStats().totalChecks)
            assertEquals(1L, deduplicator.getStats().duplicateCount)

            val gen = deduplicator.clearGeneration()
            assertFalse(deduplicator.remove(raceEvent.id, gen + 1))
            assertTrue(deduplicator.contains(raceEvent.id))
            assertTrue(deduplicator.remove(raceEvent.id, gen))
            assertFalse(deduplicator.contains(raceEvent.id))
        } finally {
            executor.shutdownNow()
        }
    }
}
