package com.bitchat.android.wifiaware

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A synchronized wrapper around a raw Socket that implements a framed protocol:
 * [4 bytes length][N bytes payload]
 *
 * Outbound writes enqueue non-blockingly into a bounded FIFO channel (counting both queued and
 * in-flight frames) drained by a structured `Dispatchers.IO` coroutine, with a shared write-timeout watchdog.
 */
class SyncedSocket internal constructor(
    val rawSocket: Socket,
    readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxPendingFrames: Int,
    private val maxPendingBytes: Int = DEFAULT_MAX_PENDING_BYTES,
    private val watchdog: ScheduledExecutorService = writeWatchdog,
    parentJob: Job? = null
) {
    constructor(
        rawSocket: Socket,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
        parentJob: Job? = null
    ) : this(rawSocket, readTimeoutMs, DEFAULT_MAX_PENDING_FRAMES, DEFAULT_MAX_PENDING_BYTES, writeWatchdog, parentJob)

    private val queueLock = ReentrantLock()
    private val readLock = ReentrantLock()
    private val outboundQueue = Channel<ByteArray>(Channel.UNLIMITED)
    private val writerJob = SupervisorJob(parentJob)
    private val writerScope = CoroutineScope(writerJob + Dispatchers.IO)

    private var pendingBytes = 0
    private val backlog = MutableStateFlow(0)
    private var draining = false
    @Volatile private var closed = false
    private var writeFailure: IOException? = null

    private val inputStream: DataInputStream
    private val outputStream: OutputStream

    companion object {
        private const val TAG = "SyncedSocket"
        // Critical-background peers send at most every 30s. Tolerate three missed frames so a
        // faster local profile cannot drop a healthy, slower remote peer merely for being idle.
        const val DEFAULT_READ_TIMEOUT_MS = 90_000
        const val DEFAULT_WRITE_TIMEOUT_MS = 10_000L
        const val DEFAULT_MAX_PENDING_FRAMES = 256
        const val DEFAULT_MAX_PENDING_BYTES = 512 * 1024
        private val KEEPALIVE_FRAME = byteArrayOf(0, 0, 0, 0)

        private val writeWatchdog: ScheduledExecutorService by lazy {
            ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "SyncedSocket-WriteWatchdog").apply { isDaemon = true }
            }.apply { removeOnCancelPolicy = true }
        }
    }

    init {
        try {
            require(maxPendingFrames > 0) { "maxPendingFrames must be positive" }
            require(maxPendingBytes >= Int.SIZE_BYTES) { "maxPendingBytes must be at least ${Int.SIZE_BYTES}" }
            // A read timeout converts dead/half-open connections into a SocketTimeoutException
            // (an IOException) so read() returns null and the peer is cleaned up.
            try { rawSocket.soTimeout = readTimeoutMs } catch (_: Exception) {}
            inputStream = DataInputStream(rawSocket.getInputStream())
            outputStream = rawSocket.getOutputStream()
        } catch (t: Throwable) {
            writerJob.cancel()
            throw t
        }
        if (parentJob != null) {
            writerScope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!closed) close()
                }
            }
        }
        if (!closed && writerJob.isActive) {
            writerScope.launch { runWriterLoop() }
        }
    }

    /** Enqueues a framed message without blocking on TCP I/O; returns false when draining or full. */
    fun write(data: ByteArray): Boolean = queueLock.withLock {
        if (closed || !writerJob.isActive) throw writeFailure ?: IOException("Socket is closed")
        if (draining) return@withLock false
        if (backlog.value >= maxPendingFrames || data.size > maxPendingBytes - pendingBytes - Int.SIZE_BYTES) return@withLock false
        val frame = if (data.isEmpty()) KEEPALIVE_FRAME
        else ByteBuffer.allocate(Int.SIZE_BYTES + data.size).putInt(data.size).put(data).array()
        if (!outboundQueue.trySend(frame).isSuccess) throw writeFailure ?: IOException("Socket is closed")
        pendingBytes += frame.size
        backlog.value += 1
        true
    }

    /** Seals outbound admission so already-queued frames can drain without accepting new writes. */
    fun finishWrites() {
        queueLock.withLock {
            if (closed || draining) return
            draining = true
            outboundQueue.close()
        }
    }

    /** Returns queued plus currently in-flight frames, or 0 once closed. */
    fun pendingFrameCount(): Int = backlog.value

    /** Suspends until pending frames fall below [maxBacklog], or returns immediately once closed. */
    suspend fun awaitSendRoom(maxBacklog: Int) {
        if (maxBacklog <= 0 || closed || backlog.value < maxBacklog) return
        backlog.first { closed || it < maxBacklog }
    }

    private suspend fun runWriterLoop() {
        try {
            for (frame in outboundQueue) {
                if (closed || !writerJob.isActive) return
                val settled = AtomicBoolean(false)
                val timeoutTask = watchdog.schedule({
                    if (settled.compareAndSet(false, true)) {
                        failWriter(SocketTimeoutException("Socket write timed out after ${DEFAULT_WRITE_TIMEOUT_MS}ms"))
                    }
                }, DEFAULT_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                try {
                    Log.v(TAG, "Writing frame of size: ${frame.size - Int.SIZE_BYTES}")
                    outputStream.write(frame)
                    outputStream.flush()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    val error = t as? IOException ?: IOException("Socket writer failed", t)
                    if (settled.compareAndSet(false, true)) failWriter(error)
                    return
                } finally {
                    settled.set(true)
                    timeoutTask.cancel(false)
                    queueLock.withLock {
                        if (!closed) {
                            pendingBytes -= frame.size
                            backlog.value -= 1
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            if (!closed) close()
            throw e
        } catch (t: Throwable) {
            failWriter(IOException("Socket writer failed", t))
        }
    }

    private fun closeQueueLocked(failure: IOException?): Boolean {
        if (closed) return false
        writeFailure = failure
        draining = true
        closed = true
        outboundQueue.cancel()
        pendingBytes = 0
        backlog.value = 0
        return true
    }

    private fun failWriter(error: IOException) {
        if (!queueLock.withLock { closeQueueLocked(error) }) return
        try { rawSocket.setSoLinger(true, 0) } catch (_: Exception) {}
        try { rawSocket.close() } catch (_: Exception) {}
        writerJob.cancel()
    }

    /**
     * Reads a framed message from the socket.
     * Blocks until a full frame is available.
     * Returns null if socket is closed or EOF.
     * Returns empty byte array for keep-alive (0 length frame).
     */
    fun read(): ByteArray? {
        readLock.withLock {
            try {
                // Read length prefix
                val length = try {
                    inputStream.readInt()
                } catch (e: java.io.EOFException) {
                    return null
                }
                Log.v(TAG, "Reading frame of size: $length")
                
                if (length < 0) throw IOException("Negative frame length: $length")
                if (length > 64 * 1024) throw IOException("Frame length exceeds 64KB limit: $length")
                
                if (length == 0) {
                    return ByteArray(0)
                }

                val buf = ByteArray(length)
                inputStream.readFully(buf)
                return buf
            } catch (e: IOException) {
                Log.e(TAG, "Socket read failed: ${e.message}")
                // Socket closed or error
                return null
            }
        }
    }
    
    /** Gracefully closes the socket without forcing TCP RST so kernel-buffered tail frames can drain. */
    fun close() {
        if (!queueLock.withLock { closeQueueLocked(failure = null) }) return
        try { rawSocket.close() } catch (_: Exception) {}
        writerJob.cancel()
    }

    fun isClosed() = closed || !writerJob.isActive || rawSocket.isClosed
    fun isConnected() = rawSocket.isConnected
    val inetAddress get() = rawSocket.inetAddress
}
