package com.bitchat.android.wifiaware

import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*
import java.io.*
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class SyncedSocketContractTest {
    @Test
    fun `write emits big-endian length payload and empty keepalive frames`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val flushed = CountDownLatch(3)
        val output = ByteArrayOutputStream()
        val raw = socket(output = output(output, onWrite = { if (it == 1) { started.countDown(); release.await(2, TimeUnit.SECONDS) } }, onFlush = flushed::countDown))
        val synced = SyncedSocket(raw, readTimeoutMs = 1_234)
        try {
            assertTrue(synced.write(byteArrayOf(9)))
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val payload = byteArrayOf(1, 2, 3)
            assertTrue(synced.write(payload))
            payload.fill(0)
            assertTrue(synced.write(ByteArray(0)))
            release.countDown()
            assertTrue("Writer did not flush all frames", flushed.await(2, TimeUnit.SECONDS))
            assertArrayEquals(byteArrayOf(0, 0, 0, 1, 9, 0, 0, 0, 3, 1, 2, 3, 0, 0, 0, 0), output.toByteArray())
            verify(raw).soTimeout = 1_234
        } finally {
            release.countDown()
            synced.close()
        }
    }

    @Test
    fun `readFully reconstructs one-byte partial reads and keepalives`() {
        val wire = framed(byteArrayOf(1, 2, 3, 4)) + framed(ByteArray(0))
        val partial = object : FilterInputStream(ByteArrayInputStream(wire)) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(1, length))
        }
        val synced = SyncedSocket(socket(partial, ByteArrayOutputStream()))

        assertArrayEquals(byteArrayOf(1, 2, 3, 4), synced.read())
        assertArrayEquals(ByteArray(0), synced.read())
        assertNull(synced.read())
    }

    @Test
    fun `EOF truncated invalid and oversized frames fail closed`() {
        val cases = listOf(
            ByteArray(0),
            byteArrayOf(0, 0),
            byteArrayOf(0, 0, 0, 4, 1, 2),
            intPrefix(-1),
            intPrefix(65_537)
        )

        cases.forEach { wire ->
            val synced = SyncedSocket(
                socket(ByteArrayInputStream(wire), ByteArrayOutputStream())
            )
            assertNull(synced.read())
        }
    }

    @Test
    fun `writer IOException and runtime errors fail closed and abort socket`() {
        listOf(IOException("scripted write failure"), IllegalStateException("unexpected write error")).forEach { thrown ->
            val aborted = CountDownLatch(1)
            val raw = socket(output = output(onWrite = { throw thrown }), onClose = aborted::countDown)
            val synced = SyncedSocket(raw)
            assertTrue(synced.write(byteArrayOf(1)))
            assertTrue("Writer failure did not abort socket", aborted.await(2, TimeUnit.SECONDS))
            assertTrue(synced.isClosed())
            assertEquals(0, synced.pendingFrameCount())
            inOrder(raw).apply { verify(raw).setSoLinger(true, 0); verify(raw).close() }
            assertThrows(IOException::class.java) { synced.write(byteArrayOf(2)) }
        }
    }

    @Test
    fun `concurrent writers produce complete non-interleaved frames`() {
        val flushed = CountDownLatch(16)
        val output = ByteArrayOutputStream()
        val synced = SyncedSocket(socket(output = output(output, onFlush = flushed::countDown)))
        try {
            val payloads = (0 until 16).map { index ->
                ByteArray(index + 1) { index.toByte() }
            }
            val failures = Collections.synchronizedList(mutableListOf<Throwable>())
            val threads = payloads.map { payload ->
                Thread {
                    runCatching { assertTrue(synced.write(payload)) }
                        .exceptionOrNull()
                        ?.let(failures::add)
                }.also(Thread::start)
            }
            threads.forEach { thread ->
                thread.join(2_000)
                assertFalse("Writer thread did not complete", thread.isAlive)
            }
            assertTrue(failures.isEmpty())
            assertTrue("Writer did not flush all frames", flushed.await(2, TimeUnit.SECONDS))

            val input = DataInputStream(ByteArrayInputStream(output.toByteArray()))
            val decoded = mutableListOf<ByteArray>()
            while (input.available() > 0) {
                val length = input.readInt()
                decoded += ByteArray(length).also(input::readFully)
            }
            assertEquals(payloads.size, decoded.size)
            assertEquals(
                payloads.map(ByteArray::toList).toSet(),
                decoded.map(ByteArray::toList).toSet()
            )
        } finally {
            synced.close()
        }
    }

    @Test
    fun `caps include in-flight frame and drop excess or oversized frames without closing`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val synced = SyncedSocket(
            rawSocket = socket(output = output(onWrite = { if (it == 1) { started.countDown(); release.await(2, TimeUnit.SECONDS) } })),
            maxPendingFrames = 3,
            maxPendingBytes = 24
        )
        try {
            assertFalse("Oversized single frame must drop on empty queue", synced.write(ByteArray(21)))
            assertEquals(0, synced.pendingFrameCount())
            assertTrue(synced.write(byteArrayOf(0))) // 5 B in-flight; 1/3 frames
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertTrue(synced.write(ByteArray(6))) // 10 B queued; 2/3 frames, 15/24 B
            assertFalse("Byte cap must include in-flight bytes", synced.write(ByteArray(6))) // +10 > 24
            assertTrue(synced.write(ByteArray(0))) // 4 B queued; 3/3 frames, 19/24 B
            assertEquals(3, synced.pendingFrameCount())
            assertFalse("Frame cap must include in-flight frame", synced.write(ByteArray(0))) // 19 + 4 <= 24
            assertFalse(synced.isClosed())
        } finally {
            release.countDown()
            synced.close()
        }
    }

    @Test
    fun `stalled write times out aborts socket and cancels completed write timeouts`() {
        val secondStarted = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val scheduled = CopyOnWriteArrayList<Pair<Runnable, ScheduledFuture<*>>>()
        val watchdog = mock<ScheduledExecutorService> {
            on { schedule(any<Runnable>(), eq(SyncedSocket.DEFAULT_WRITE_TIMEOUT_MS), eq(TimeUnit.MILLISECONDS)) } doAnswer {
                mock<ScheduledFuture<*>>().also { future -> scheduled += it.getArgument<Runnable>(0) to future }
            }
        }
        val raw = socket(output = output(onWrite = { if (it == 2) { secondStarted.countDown(); releaseSecond.await(2, TimeUnit.SECONDS) } }))
        val synced = SyncedSocket(raw, maxPendingFrames = SyncedSocket.DEFAULT_MAX_PENDING_FRAMES, watchdog = watchdog)
        try {
            assertTrue(synced.write(byteArrayOf(1)))
            runBlocking { withTimeout(2_000) { synced.awaitSendRoom(1) } }
            val (firstTimeout, firstFuture) = scheduled[0]
            verify(firstFuture).cancel(false)
            firstTimeout.run()
            assertFalse("Completed write timeout must not close idle socket", synced.isClosed())
            verify(raw, never()).close()

            assertTrue(synced.write(byteArrayOf(2)))
            assertTrue(secondStarted.await(2, TimeUnit.SECONDS))
            scheduled[1].first.run()
            assertTrue(synced.isClosed())
            assertEquals(0, synced.pendingFrameCount())
            inOrder(raw).apply { verify(raw).setSoLinger(true, 0); verify(raw).close() }
            assertThrows(SocketTimeoutException::class.java) { synced.write(byteArrayOf(3)) }
        } finally {
            releaseSecond.countDown()
            synced.close()
        }
    }

    @Test
    fun `close and raw socket status are exposed`() {
        val raw = socket(output = ByteArrayOutputStream())
        whenever(raw.isClosed).thenReturn(false)
        whenever(raw.isConnected).thenReturn(true)
        val synced = SyncedSocket(raw)

        assertFalse(synced.isClosed())
        assertTrue(synced.isConnected())
        synced.close()
        verify(raw).close()
        verify(raw, never()).setSoLinger(true, 0)
        assertTrue(synced.isClosed())
        assertEquals("Socket is closed", assertThrows(IOException::class.java) { synced.write(byteArrayOf(1)) }.message)
    }

    @Test
    fun `cancelling parent job closes blocked socket and completes structured lifetime`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val parentJob = Job()
        val raw = socket(output = output(onWrite = { started.countDown(); release.await(2, TimeUnit.SECONDS) }), onClose = { closed.countDown(); release.countDown() })
        val synced = SyncedSocket(raw, parentJob = parentJob)
        assertTrue(synced.write(byteArrayOf(1)) && started.await(2, TimeUnit.SECONDS))

        runBlocking { withTimeout(2_000) { parentJob.cancelAndJoin() } }
        assertTrue("Parent cancellation did not close raw socket", closed.await(2, TimeUnit.SECONDS))
        assertTrue(synced.isClosed())
        assertEquals(0, synced.pendingFrameCount())
        verify(raw, never()).setSoLinger(true, 0)
        assertThrows(IOException::class.java) { synced.write(byteArrayOf(2)) }

        val deadRaw = socket(output = ByteArrayOutputStream())
        val deadSynced = SyncedSocket(deadRaw, parentJob = Job().apply { cancel() })
        assertTrue(deadSynced.isClosed())
        verify(deadRaw).close()
        assertThrows(IOException::class.java) { deadSynced.write(byteArrayOf(1)) }

        val activeParent = Job()
        SyncedSocket(socket(output = ByteArrayOutputStream()), parentJob = activeParent).close()
        runBlocking { withTimeout(2_000) { activeParent.children.toList().forEach { it.join() } } }
        assertTrue("close() must detach writer job from parent", activeParent.children.none())
    }

    @Test
    fun `finishWrites rejects new writes without closing while draining queued frames`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val flushed = CountDownLatch(2)
        val output = ByteArrayOutputStream()
        val synced = SyncedSocket(socket(output = output(output, { if (it == 1) { started.countDown(); release.await(2, TimeUnit.SECONDS) } }, flushed::countDown)))
        try {
            assertTrue(synced.write(byteArrayOf(1)) && started.await(2, TimeUnit.SECONDS) && synced.write(byteArrayOf(2)))
            synced.finishWrites()
            assertFalse(synced.write(byteArrayOf(3)))
            assertFalse(synced.isClosed())

            release.countDown()
            assertTrue("Draining frames did not flush", flushed.await(2, TimeUnit.SECONDS))
            runBlocking { withTimeout(2_000) { synced.awaitSendRoom(1) } }
            assertArrayEquals(framed(byteArrayOf(1)) + framed(byteArrayOf(2)), output.toByteArray())
            assertFalse(synced.write(byteArrayOf(4)))
            assertFalse(synced.isClosed())
        } finally {
            release.countDown()
            synced.close()
        }
    }

    private fun output(
        sink: ByteArrayOutputStream? = null,
        onWrite: ((Int) -> Unit)? = null,
        onFlush: (() -> Unit)? = null
    ): OutputStream = object : OutputStream() {
        private var writes = 0
        override fun write(value: Int) = Unit
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            onWrite?.invoke(++writes)
            sink?.write(buffer, offset, length)
        }
        override fun flush() { sink?.flush(); onFlush?.invoke() }
    }

    private fun socket(
        input: InputStream = ByteArrayInputStream(byteArrayOf()),
        output: OutputStream,
        onClose: (() -> Unit)? = null
    ): Socket = mock {
        on { getInputStream() } doReturn input
        on { getOutputStream() } doReturn output
        if (onClose != null) on { close() } doAnswer { onClose() }
    }

    private fun framed(payload: ByteArray): ByteArray =
        ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use { data ->
                data.writeInt(payload.size)
                data.write(payload)
            }
        }.toByteArray()

    private fun intPrefix(value: Int): ByteArray =
        ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use { it.writeInt(value) }
        }.toByteArray()
}
