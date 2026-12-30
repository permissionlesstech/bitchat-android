package com.bitchat.android.wifiaware

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A synchronized wrapper around a raw Socket that implements a framed protocol:
 * [4 bytes length][N bytes payload]
 *
 * Outbound writes enqueue non-blockingly into a bounded FIFO queue (counting both queued and
 * in-flight frames) drained by a lazy daemon writer thread, with a shared write-timeout watchdog.
 */
class SyncedSocket internal constructor(
    val rawSocket: Socket,
    readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxPendingFrames: Int,
    private val maxPendingBytes: Int = DEFAULT_MAX_PENDING_BYTES,
    private val watchdog: ScheduledExecutorService = writeWatchdog
) {
    constructor(rawSocket: Socket, readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS) :
        this(rawSocket, readTimeoutMs, DEFAULT_MAX_PENDING_FRAMES, DEFAULT_MAX_PENDING_BYTES, writeWatchdog)
    private val queueLock = ReentrantLock()
    private val notEmpty = queueLock.newCondition()
    private val readLock = ReentrantLock()
    private val outboundQueue = ArrayDeque<ByteArray>()

    private var pendingBytes = 0
    private val backlog = MutableStateFlow(0)
    private var writerStarted = false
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
        private val nextWriterId = AtomicLong(0L)

        private val writeWatchdog: ScheduledExecutorService by lazy {
            ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "SyncedSocket-WriteWatchdog").apply { isDaemon = true }
            }.apply { removeOnCancelPolicy = true }
        }
    }

    init {
        require(maxPendingFrames > 0) { "maxPendingFrames must be positive" }
        require(maxPendingBytes >= Int.SIZE_BYTES) { "maxPendingBytes must be at least ${Int.SIZE_BYTES}" }
        // A read timeout converts dead/half-open connections into a SocketTimeoutException
        // (an IOException) so read() returns null and the peer is cleaned up.
        try { rawSocket.soTimeout = readTimeoutMs } catch (_: Exception) {}
        inputStream = DataInputStream(rawSocket.getInputStream())
        outputStream = rawSocket.getOutputStream()
    }

    /** Enqueues a framed message without blocking on TCP I/O; returns false when queue capacity rejects it. */
    fun write(data: ByteArray): Boolean {
        var shouldStartWriter = false
        val accepted = queueLock.withLock {
            if (closed) throw writeFailure ?: IOException("Socket is closed")
            if (backlog.value >= maxPendingFrames || data.size > maxPendingBytes - pendingBytes - Int.SIZE_BYTES) return@withLock false
            val frame = if (data.isEmpty()) KEEPALIVE_FRAME
            else ByteBuffer.allocate(Int.SIZE_BYTES + data.size).putInt(data.size).put(data).array()
            outboundQueue.addLast(frame)
            pendingBytes += frame.size
            backlog.value += 1
            shouldStartWriter = !writerStarted
            writerStarted = true
            notEmpty.signal()
            true
        }
        if (shouldStartWriter && !closed) {
            try {
                Thread(::runWriterLoop, "SyncedSocket-Writer-${nextWriterId.incrementAndGet()}").apply { isDaemon = true }.start()
            } catch (t: Throwable) {
                val error = IOException("Failed to start socket writer thread", t)
                failWriter(error)
                throw error
            }
        }
        return accepted
    }

    /** Returns queued plus currently in-flight frames, or 0 once closed. */
    fun pendingFrameCount(): Int = backlog.value

    /** Suspends until pending frames fall below [maxBacklog], or returns immediately once closed. */
    suspend fun awaitSendRoom(maxBacklog: Int) {
        if (maxBacklog <= 0 || closed || backlog.value < maxBacklog) return
        backlog.first { closed || it < maxBacklog }
    }

    private fun runWriterLoop() {
        try {
            while (true) {
                val frame = queueLock.withLock {
                    while (!closed && outboundQueue.isEmpty()) {
                        try { notEmpty.await() } catch (_: InterruptedException) { if (closed) return }
                    }
                    if (closed) return
                    outboundQueue.pollFirst() ?: return
                }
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
        } catch (t: Throwable) {
            failWriter(IOException("Socket writer failed", t))
        }
    }

    private fun closeQueueLocked(failure: IOException?): Boolean {
        if (closed) return false
        writeFailure = failure
        closed = true
        outboundQueue.clear()
        pendingBytes = 0
        backlog.value = 0
        notEmpty.signalAll()
        return true
    }

    private fun failWriter(error: IOException) {
        if (!queueLock.withLock { closeQueueLocked(error) }) return
        try { rawSocket.setSoLinger(true, 0) } catch (_: Exception) {}
        try { rawSocket.close() } catch (_: Exception) {}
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
        queueLock.withLock { closeQueueLocked(failure = null) }
        try { rawSocket.close() } catch (_: Exception) {}
    }

    fun isClosed() = closed || rawSocket.isClosed
    fun isConnected() = rawSocket.isConnected
    val inetAddress get() = rawSocket.inetAddress
}
