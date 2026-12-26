package com.bitchat.android.features.video

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Decodes released live video units and shows each picture when its moment is due.
 *
 * Units arrive ahead of time; the decoder holds every decoded picture until [dueAtMs] says its
 * turn has come and only then hands it on. That hold is the whole pacing: a TextureView shows
 * a picture the moment it gets one and ignores any display time asked for, so nothing after
 * this point can be relied on to space pictures out.
 *
 * When a UI [Surface] (e.g. a TextureView) is attached, MediaCodec renders frames directly to the
 * GPU with zero CPU YUV->RGB conversion. When no Surface is attached, it converts Bitmaps only if
 * a Bitmap observer is subscribed, and otherwise samples luma directly from the Y plane in
 * <0.1 ms so high-rate streams never stall behind software pixel loops.
 */
internal class LiveVideoDecoder(
    private val onFrame: (Bitmap?) -> Unit,
    private val onLumaSample: ((Double) -> Unit)? = null,
    private val needsBitmap: () -> Boolean = { true },
    /** When the picture stamped `ptsMs` is due, on the [nowMs] clock; null shows it at once. */
    private val dueAtMs: (Long) -> Long? = { null },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    /** Diagnostics: (ptsMs, nanoTime the frame was handed on, nanoTime it was due or 0). */
    private val onPresented: ((Long, Long, Long) -> Unit)? = null
) {
    companion object {
        private const val TAG = "LiveVideoDecoder"
        private const val QUEUE_CAPACITY = 192
        private const val POOL_SIZE = 3
        /** A due time further away than this is a clock gone wrong, not a picture to wait for. */
        private const val MAX_HOLD_MS = 3_000L
    }

    private class QueuedUnit(val ptsMs: Long, val keyframe: Boolean, val data: ByteArray)

    private val queue = LinkedBlockingQueue<QueuedUnit>(QUEUE_CAPACITY)
    private val stopped = AtomicBoolean(false)
    private val finishing = AtomicBoolean(false)
    private val resync = AtomicBoolean(false)
    private val decodedFrames = AtomicInteger()
    private val surfaceRef = AtomicReference<Surface?>(null)
    private val surfaceChanged = AtomicBoolean(false)
    @Volatile private var width = 0
    @Volatile private var height = 0
    @Volatile private var videoCodec = LiveVideoCodec.H264_ANNEX_B
    private val worker = Thread(::loop, "bitchat-video-decode").also(Thread::start)

    val framesDecoded: Int get() = decodedFrames.get()

    fun configure(config: LiveVideoConfig) {
        width = config.width
        height = config.height
        videoCodec = config.videoCodec
    }

    fun attachSurface(surface: Surface?) {
        val valid = surface?.takeIf { it.isValid }
        if (surfaceRef.getAndSet(valid) !== valid) {
            surfaceChanged.set(true)
        }
    }

    fun detachSurface(surface: Surface) {
        if (surfaceRef.compareAndSet(surface, null)) {
            surfaceChanged.set(true)
        }
    }

    fun submit(unit: LiveVideoOutput.Video) {
        if (stopped.get()) return
        if (!queue.offer(QueuedUnit(unit.ptsMs, unit.keyframe, unit.data))) {
            // Falling behind: drop the backlog and resume from the next keyframe.
            queue.clear()
            resync.set(true)
            if (unit.keyframe) queue.offer(QueuedUnit(unit.ptsMs, true, unit.data))
        }
    }

    /** After units were withheld (app in background), restart cleanly at the next keyframe. */
    fun resyncAtKeyframe() {
        queue.clear()
        resync.set(true)
    }

    fun finishAfterDrain() = finishing.set(true)

    /** Signals drain completion and waits briefly so buffered MediaCodec frames flush cleanly. */
    fun finishAndJoin(timeoutMs: Long = 600L) {
        finishing.set(true)
        if (Thread.currentThread() !== worker) {
            runCatching { worker.join(timeoutMs) }
        }
    }

    fun stop() {
        stopped.set(true)
        worker.interrupt()
    }

    private fun loop() = DecodeLoop().run()

    /** What only the worker touches: the codec, how it is set up, and the bitmaps it reuses. */
    private inner class DecodeLoop {
        private var codec: MediaCodec? = null
        private var configuredSize = 0 to 0
        private var configuredCodec: LiveVideoCodec? = null
        private var configuredSurface: Surface? = null
        private var needKeyframe = true
        private val pool = arrayOfNulls<Bitmap>(POOL_SIZE)
        private var poolIndex = 0
        private var pixels: IntArray? = null
        private val info = MediaCodec.BufferInfo()

        fun run() {
            try {
                while (!stopped.get()) {
                    handleSurfaceChange()
                    val unit = queue.poll(15L, TimeUnit.MILLISECONDS)
                    if (unit != null) {
                        decode(unit)
                    } else if (finishing.get() && queue.isEmpty()) {
                        codec?.let(::flushBufferedFrames)
                        break
                    } else {
                        codec?.let { drainOutput(it) }
                    }
                }
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Exception) {
                Log.w(TAG, "Live video decode stopped: ${error.message}")
            } finally {
                release()
            }
        }

        private fun decode(unit: QueuedUnit) {
            if (resync.getAndSet(false)) needKeyframe = true
            if (needKeyframe && !unit.keyframe) return
            if (unit.keyframe) {
                if (!prepareCodec(unit)) return
                needKeyframe = false
            }
            val decoder = codec ?: return
            try {
                submitAndDrain(decoder, unit)
            } catch (error: MediaCodec.CodecException) {
                Log.w(TAG, "Decoder error; waiting for next keyframe: ${error.diagnosticInfo}")
                release()
                needKeyframe = true
            } catch (error: IllegalStateException) {
                Log.w(TAG, "Decoder state error; waiting for next keyframe: ${error.message}")
                release()
                needKeyframe = true
            }
        }

        /** Sets the codec up anew if the picture size, its format or the surface changed. False if it cannot be. */
        private fun prepareCodec(unit: QueuedUnit): Boolean {
            val size = width to height
            val kind = videoCodec
            val desiredSurface = surfaceRef.get()?.takeIf { it.isValid }
            if (codec == null || size != configuredSize || kind != configuredCodec ||
                desiredSurface !== configuredSurface
            ) {
                release()
                val csd = LiveVideoBitstream.parameterSets(kind, unit.data) ?: return false
                if (width <= 0 || height <= 0) return false
                codec = configureCodec(kind, csd, desiredSurface)
                configuredSize = size
                configuredCodec = kind
            }
            return true
        }

        private fun configureCodec(kind: LiveVideoCodec, csd: List<ByteArray>, targetSurface: Surface?): MediaCodec {
            val surface = targetSurface?.takeIf { it.isValid }
            val mime = LiveVideoBitstream.mime(kind)
            fun format(extras: Boolean) = MediaFormat.createVideoFormat(mime, width, height).apply {
                csd.forEachIndexed { index, bytes -> setByteBuffer("csd-$index", ByteBuffer.wrap(bytes)) }
                if (surface == null) {
                    // Request flexible YUV when decoding without a Surface so getOutputImage works
                    // consistently across hardware decoders (e.g. Tensor/Exynos).
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                    )
                }
                if (extras) {
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                }
            }
            val decoder = MediaCodec.createDecoderByType(mime)
            val configured = runCatching {
                decoder.configure(format(extras = true), surface, null, 0)
            }.recoverCatching {
                decoder.reset()
                decoder.configure(format(extras = false), surface, null, 0)
            }
            if (configured.isFailure) {
                decoder.release()
                throw configured.exceptionOrNull()!!
            }
            decoder.start()
            configuredSurface = surface
            return decoder
        }

        private fun submitAndDrain(decoder: MediaCodec, unit: QueuedUnit) {
            var queued = false
            var attempts = 0
            while (!queued && attempts++ < 20 && !stopped.get()) {
                val index = decoder.dequeueInputBuffer(10_000L)
                if (index >= 0) {
                    decoder.getInputBuffer(index)?.apply {
                        clear()
                        put(unit.data)
                    }
                    decoder.queueInputBuffer(index, 0, unit.data.size, unit.ptsMs * 1_000L, 0)
                    queued = true
                } else {
                    drainOutput(decoder)
                }
            }
            drainOutput(decoder)
        }

        /** Flushes any frames still buffered inside MediaCodec before exiting. */
        private fun flushBufferedFrames(decoder: MediaCodec) {
            runCatching {
                val inIdx = decoder.dequeueInputBuffer(50_000L)
                if (inIdx >= 0) {
                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                val flushDeadline = System.nanoTime() + 400_000_000L
                while (System.nanoTime() < flushDeadline && !stopped.get()) {
                    if (drainOutput(decoder, waitUs = 10_000L)) break
                }
            }
        }

        private fun drainOutput(decoder: MediaCodec, waitUs: Long = 0L): Boolean {
            while (true) {
                val index = decoder.dequeueOutputBuffer(info, waitUs)
                when {
                    index >= 0 -> {
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (info.size > 0 || !eos) {
                            present(index, info.presentationTimeUs)
                        } else {
                            decoder.releaseOutputBuffer(index, false)
                        }
                        if (eos) return true
                    }
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                    else -> Unit
                }
            }
        }

        private fun present(index: Int, ptsUs: Long) {
            val decoder = codec ?: return
            val ptsMs = ptsUs / 1_000L
            if (configuredSurface != null) {
                // Zero-copy GPU presentation, handed over at the moment it should be seen.
                val dueNs = holdUntilDue(ptsMs)
                runCatching {
                    decoder.releaseOutputBuffer(index, true)
                }.onFailure {
                    runCatching { decoder.releaseOutputBuffer(index, false) }
                }
                decodedFrames.incrementAndGet()
                onPresented?.invoke(ptsMs, System.nanoTime(), dueNs)
                onFrame(null)
                return
            }
            val image = runCatching { decoder.getOutputImage(index) }.getOrNull()
            if (image != null) {
                val frameNum = decodedFrames.incrementAndGet()
                if (!needsBitmap()) {
                    // Headless / off-screen path: sample Y-plane luma directly (<0.05 ms), no RGB loop.
                    if (frameNum % 8 == 1) {
                        onLumaSample?.invoke(runCatching { YuvToBitmap.meanLumaFromImage(image) }.getOrDefault(0.0))
                    }
                    image.close()
                    decoder.releaseOutputBuffer(index, false)
                    onPresented?.invoke(ptsMs, System.nanoTime(), 0L)
                    onFrame(null)
                    return
                }
                val (bitmap, buffer) = YuvToBitmap.convert(image, pool[poolIndex], pixels)
                image.close()
                pool[poolIndex] = bitmap
                pixels = buffer
                poolIndex = (poolIndex + 1) % POOL_SIZE
                decoder.releaseOutputBuffer(index, false)
                val dueNs = holdUntilDue(ptsMs)
                if (frameNum % 8 == 1) {
                    onLumaSample?.invoke(runCatching { YuvToBitmap.meanLuma(bitmap) }.getOrDefault(0.0))
                }
                onPresented?.invoke(ptsMs, System.nanoTime(), dueNs)
                onFrame(bitmap)
            } else {
                decoder.releaseOutputBuffer(index, false)
            }
        }

        /** Holds the calling thread until the picture stamped [ptsMs] is due; returns that time in nanoTime. */
        private fun holdUntilDue(ptsMs: Long): Long {
            val due = dueAtMs(ptsMs) ?: return 0L
            val wait = due - nowMs()
            if (wait > 0) Thread.sleep(wait.coerceAtMost(MAX_HOLD_MS))
            return System.nanoTime() + (due - nowMs()).coerceAtLeast(0L) * 1_000_000L
        }

        private fun handleSurfaceChange() {
            if (!surfaceChanged.getAndSet(false)) return
            val desired = surfaceRef.get()?.takeIf { it.isValid }
            val decoder = codec ?: return
            if (desired === configuredSurface) return
            if (desired != null && configuredSurface != null) {
                // Hot-swap between two valid Surfaces without dropping to keyframe.
                val swapped = runCatching { decoder.setOutputSurface(desired) }.isSuccess
                if (swapped) {
                    configuredSurface = desired
                    return
                }
            }
            // Transitioning between Surface and bytebuffer (or swap failed): reconfigure at next keyframe.
            release()
            needKeyframe = true
        }

        private fun release() {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            codec = null
            configuredSurface = null
        }
    }
}
