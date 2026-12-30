package com.bitchat.android.cashu

import android.app.Application
import com.bitchat.android.cashu.CashuNearbyWire.Kind
import com.bitchat.android.cashu.CashuNearbyWire.Message
import com.bitchat.android.cashu.CashuNearbyWire.Request
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The fixture both clients read: bytes as the Cashu wallet app writes them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CashuNearbyWireTest {
    private val fixture = JSONObject(javaClass.getResourceAsStream("/contracts/cashu-nearby-v1.json")!!.bufferedReader().readText())
    private fun each(name: String, check: (JSONObject) -> Unit) {
        val entries = fixture.getJSONArray(name)
        assert(entries.length() > 0)
        for (i in 0 until entries.length()) check(entries.getJSONObject(i))
    }
    private fun strings(array: JSONArray?) = List(array?.length() ?: 0) { array!!.getString(it) }
    private fun JSONObject.text(name: String) = if (has(name)) getString(name) else null
    private fun JSONObject.number(name: String) = if (has(name)) getLong(name) else null
    private fun kind(entry: JSONObject) = Kind.valueOf(entry.getString("type").uppercase())

    @Test fun requestsAreWrittenAndReadAsTheWalletAppDoes() {
        each("requests") { entry ->
            val f = entry.getJSONObject("fields")
            val request = Request(
                id = f.getString("id"), amount = f.number("amount"), unit = f.text("unit"),
                singleUse = if (f.has("singleUse")) f.getBoolean("singleUse") else null,
                mints = strings(f.optJSONArray("mints")), description = f.text("description"),
                noiseKey = f.getString("noiseKey"), signingKey = f.getString("signingKey"),
                att = f.optJSONObject("att")?.let { CashuAttOption(it.getString("key"), strings(it.getJSONArray("formats")), it.number("max")) }
            )
            assertEquals(entry.getString("name"), entry.getString("creq"), CashuNearbyWire.encodeRequest(request))
            assertEquals(entry.getString("name"), request, CashuNearbyWire.decodeRequest(entry.getString("creq")))
        }
        each("requestsTolerated") { entry ->
            val request = CashuNearbyWire.decodeRequest(entry.getString("creq"))!!
            assertEquals(entry.getString("id"), request.id)
            assertEquals(entry.getLong("amount"), request.amount)
            assertNotNull(request.noiseKey)
            // What `att` says besides its known members changes nothing.
            assertEquals(CashuAttOption("02" + "ab".repeat(32), listOf(CashuEvidence.ANDROID), 1023, request.att?.exp), request.att)
        }
        each("requestRejects") { assertNull(it.getString("name"), CashuNearbyWire.decodeRequest(it.getString("creq"))) }
        each("requestsWithoutTransport") { entry ->
            assertNull(entry.getString("name"), CashuNearbyWire.decodeRequest(entry.getString("creq"))!!.noiseKey)
        }
    }

    @Test fun messagesAreWrittenAndReadAsTheWalletAppDoes() {
        each("messages") { entry ->
            val f = entry.getJSONObject("fields")
            val kind = kind(entry)
            val message = Message(
                kind = kind, id = f.getString("id"), text = f.text("creq") ?: f.text("token"), expires = f.number("expires"),
                direct = f.optBoolean("direct"),
                status = when (f.text("status")) {
                    "accepted", "started" -> 1
                    "rejected", "matched" -> 2
                    "stopped" -> 3
                    "pending" -> CashuNearbyWire.PENDING
                    "unconfirmed" -> CashuNearbyWire.UNCONFIRMED
                    else -> 0
                },
                amount = f.number("amount"), reason = f.number("reason")?.toInt(), sas = f.text("sas"),
                key = f.text("key"), payload = f.text("payload")
            )
            val bytes = entry.getString("hex").dataFromHexString()!!
            assertEquals(entry.getString("name"), message, CashuNearbyWire.decode(kind, bytes))
            // A reason this version does not know is read as 0 and never written back.
            if (!entry.getString("name").contains("newer peer")) {
                assertEquals(entry.getString("name"), entry.getString("hex"), CashuNearbyWire.encode(message).hexEncodedString())
            }
        }
        each("messageRejects") { entry ->
            assertNull(entry.getString("name"), CashuNearbyWire.decode(kind(entry), entry.getString("hex").dataFromHexString()!!))
        }
        // What cannot be sent is not encoded.
        assertTrue(runCatching { CashuNearbyWire.encode(Message(Kind.SELECT, "a", sas = "00".repeat(31))) }.isFailure)
        assertTrue(runCatching { CashuNearbyWire.encode(Message(Kind.VERIFY, "a", status = CashuNearbyWire.MATCHED, sas = "00".repeat(32))) }.isFailure)
    }

    @Test fun emojisMatchTheWalletApp() {
        val emoji = fixture.getJSONObject("emoji")
        val list = emoji.getJSONArray("list")
        assertEquals(256, list.length())
        assertEquals(List(256) { list.getJSONObject(it).let { e -> e.getString("e") to e.getString("l") } }, CASHU_NEARBY_EMOJIS)
        val vectors = emoji.getJSONArray("vectors")
        for (i in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(i)
            val hash = vector.getString("handshakeHash").dataFromHexString()!!
            val id = vector.getString("id")
            val payerNonce = vector.getString("payerNonce")
            assertEquals(vector.getString("commit"), CashuNearbyWire.commitment(hash, id, payerNonce))
            assertEquals(
                strings(vector.getJSONArray("labels")),
                CashuNearbyWire.emojis(hash, id, payerNonce, vector.getString("receiverNonce")).map { it.second }
            )
        }
    }
}
