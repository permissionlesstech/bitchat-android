package com.bitchat.android.testhook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.services.AppStateStore
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Date
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Seeds a synthetic conversation for UI review (debug builds only).
 *
 * Every name, peer ID, picture and sound here is generated: nothing comes from a real device,
 * person or place. It exists so screenshots of the chat surface can show each message kind
 * (text, mention, reply, photo, voice note, file, system line, delivery states) without a mesh.
 */
internal object DemoChatSeeder {

    private const val NOVA = "a1b2c3d4e5f60718"
    private const val KESTREL = "0f1e2d3c4b5a6978"
    private const val PIXEL = "9988776655443322"

    fun seed(context: Context, includePrivate: Boolean): Int {
        val dir = File(context.cacheDir, "demo-chat").apply { mkdirs() }
        val pines = writeBitmap(File(dir, "demo-pines.jpg"), 1200, 900, dusk = false)
        val trail = writeBitmap(File(dir, "demo-trail.jpg"), 960, 1200, dusk = true)
        val voiceA = writeTone(File(dir, "demo-voice-a.wav"), seconds = 6, seed = 3)
        val voiceB = writeTone(File(dir, "demo-voice-b.wav"), seconds = 4, seed = 8)
        val pdf = File(dir, "route-notes.pdf").apply { writeText("%PDF-1.4\n% synthetic demo file\n") }

        // The chat screen recognises its own rows by the saved nickname.
        val me = com.bitchat.android.ui.DataManager(context).loadNickname()
        val base = System.currentTimeMillis() - 20 * 60_000L
        var minute = 0
        fun at() = Date(base + (minute++) * 60_000L)
        var n = 0
        fun id() = "DEMO-${System.nanoTime()}-${n++}"

        val public = listOf(
            BitchatMessage(id = id(), sender = "system", content = "kestrel joined the mesh", timestamp = at()),
            BitchatMessage(id = id(), sender = "nova", senderPeerID = NOVA, timestamp = at(),
                content = "anyone near the north gate? signal is weird out here"),
            BitchatMessage(id = id(), sender = "nova", senderPeerID = NOVA, timestamp = at(),
                content = "found a shady spot by the old pines 🌲"),
            BitchatMessage(id = id(), sender = "nova", senderPeerID = NOVA, timestamp = at(),
                type = BitchatMessageType.Image, content = pines.absolutePath),
            BitchatMessage(id = id(), sender = me, timestamp = at(), content = "on my way, 5 min"),
            BitchatMessage(id = id(), sender = "kestrel", senderPeerID = KESTREL, timestamp = at(),
                content = "save me a seat @nova, bringing the stove", mentions = listOf("nova")),
            BitchatMessage(id = id(), sender = "kestrel", senderPeerID = KESTREL, timestamp = at(),
                type = BitchatMessageType.Audio, content = voiceA.absolutePath),
            BitchatMessage(id = id(), sender = "pixel", senderPeerID = PIXEL, timestamp = at(),
                type = BitchatMessageType.File, content = pdf.absolutePath),
            BitchatMessage(id = id(), sender = "pixel", senderPeerID = PIXEL, timestamp = at(),
                content = "forecast says clear until 3 → https://example.org/forecast"),
            BitchatMessage(id = id(), sender = me, timestamp = at(),
                type = BitchatMessageType.Image, content = trail.absolutePath),
            BitchatMessage(id = id(), sender = me, timestamp = at(),
                type = BitchatMessageType.Audio, content = voiceB.absolutePath),
            BitchatMessage(id = id(), sender = "nova", senderPeerID = NOVA, timestamp = at(),
                content = "see you there. the light is unreal right now"),
        )
        public.forEach(AppStateStore::addPublicMessage)

        if (includePrivate) {
            val dm = listOf(
                BitchatMessage(id = id(), sender = "nova", senderPeerID = NOVA, isPrivate = true,
                    recipientNickname = me, timestamp = at(), content = "did you bring the spare battery?"),
                BitchatMessage(id = id(), sender = me, isPrivate = true, recipientNickname = "nova",
                    timestamp = at(), content = "yes, fully charged",
                    deliveryStatus = DeliveryStatus.Read("nova", Date())),
                BitchatMessage(id = id(), sender = me, isPrivate = true, recipientNickname = "nova",
                    timestamp = at(), content = "meet at the trailhead sign?",
                    deliveryStatus = DeliveryStatus.Delivered("nova", Date())),
                BitchatMessage(id = id(), sender = me, isPrivate = true, recipientNickname = "nova",
                    timestamp = at(), content = "leaving the car park now",
                    deliveryStatus = DeliveryStatus.Failed("no route")),
            )
            dm.forEach { AppStateStore.addPrivateMessage(NOVA, it, forceRead = true) }
        }
        return public.size
    }

    private fun writeBitmap(file: File, w: Int, h: Int, dusk: Boolean): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val sky = Paint().apply {
            shader = if (dusk) {
                LinearGradient(0f, 0f, 0f, h * 0.8f, intArrayOf(0xFF1D1846.toInt(), 0xFFB4507A.toInt(), 0xFFFFB26B.toInt()), null, Shader.TileMode.CLAMP)
            } else {
                LinearGradient(0f, 0f, 0f, h * 0.7f, 0xFF7FB9E6.toInt(), 0xFFF3DFB5.toInt(), Shader.TileMode.CLAMP)
            }
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), sky)
        if (dusk) c.drawCircle(w * 0.65f, h * 0.62f, w * 0.14f, Paint().apply { color = 0xFFFFE2A8.toInt(); isAntiAlias = true })
        val layers = if (dusk) intArrayOf(0xFF6C2F57.toInt(), 0xFF3B1B3C.toInt(), 0xFF1C0F22.toInt())
        else intArrayOf(0xFF8AA3B8.toInt(), 0xFF5F7D86.toInt(), 0xFF24463A.toInt())
        layers.forEachIndexed { i, color ->
            val top = h * (0.55f + i * 0.12f)
            val p = Path().apply {
                moveTo(0f, top)
                var x = 0f
                while (x <= w) {
                    lineTo(x, top - abs(sin((x / w) * PI * (2 + i) + i)).toFloat() * h * 0.08f)
                    x += w / 24f
                }
                lineTo(w.toFloat(), h.toFloat()); lineTo(0f, h.toFloat()); close()
            }
            c.drawPath(p, Paint().apply { this.color = color; isAntiAlias = true })
        }
        if (!dusk) {
            val tree = Paint().apply { color = 0xFF13281F.toInt(); isAntiAlias = true }
            for (i in 0 until 6) {
                val x = w * (0.08f + i * 0.17f)
                val base = h * 0.98f
                val th = h * (0.38f + (i % 3) * 0.06f)
                for (tier in 0 until 3) {
                    val top = base - th + tier * th * 0.24f
                    val bw = th * 0.42f * (0.55f + tier * 0.22f)
                    c.drawPath(Path().apply { moveTo(x, top); lineTo(x - bw, top + th * 0.42f); lineTo(x + bw, top + th * 0.42f); close() }, tree)
                }
            }
        }
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        bmp.recycle()
        return file
    }

    /** A soft, syllable-like tone so the waveform has shape. 16 kHz mono PCM WAV. */
    private fun writeTone(file: File, seconds: Int, seed: Int): File {
        val rate = 16_000
        val samples = rate * seconds
        val pcm = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val t = i.toDouble() / rate
            val envelope = abs(sin(t * PI * (1.7 + seed * 0.13))) * (0.5 + 0.5 * sin(t * 0.9 + seed))
            val v = sin(2 * PI * (180 + 40 * sin(t * 3)) * t) * envelope * 0.6
            pcm.putShort((v * Short.MAX_VALUE).toInt().toShort())
        }
        val data = pcm.array()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.size)
        }
        FileOutputStream(file).use { it.write(header.array()); it.write(data) }
        return file
    }
}
