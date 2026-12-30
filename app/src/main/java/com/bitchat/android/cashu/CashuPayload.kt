package com.bitchat.android.cashu

import org.json.JSONArray
import org.json.JSONObject

/*
 * What a payment to a receiver without internet carries (NUT-XX): the `att` option of its request
 * and the NUT-18 payload with evidence, which travels sealed to the request key in a nearby `TOKEN`.
 * See docs/cashu-attestation.md. Keep in step with the iOS client.
 */

private fun JSONObject.text(name: String): String? = if (has(name) && !isNull(name)) getString(name) else null

/** NUT-XX `att` option of a payment request. */
data class CashuAttOption(
    /** Receiver's single-use secp256k1 key, compressed hex: challenge and encryption key. */
    val k: String,
    /** Evidence formats the receiver can verify right now, by preference. */
    val f: List<String>,
    /** The most the receiver counts on evidence alone. */
    val mx: Long? = null,
    /** Unix seconds after which the key is gone. bitchat receivers never set it: both sides time the exchange themselves. */
    val exp: Long? = null
)

data class CashuProof(val amount: Long, val id: String, val secret: String, val C: String, val dleq: Dleq? = null) {
    data class Dleq(val e: String, val s: String, val r: String)
}

/** NUT-18 payment payload, plus NUT-XX evidence when the payer attests. */
data class CashuPayload(val id: String?, val mint: String, val proofs: List<CashuProof>, val att: CashuEvidence? = null, val unit: String = "sat") {
    fun encode(): ByteArray {
        val array = JSONArray()
        for (proof in proofs) {
            val entry = JSONObject().put("amount", proof.amount).put("id", proof.id).put("secret", proof.secret).put("C", proof.C)
            proof.dleq?.let { entry.put("dleq", JSONObject().put("e", it.e).put("s", it.s).put("r", it.r)) }
            array.put(entry)
        }
        val json = JSONObject().put("mint", mint).put("unit", unit).put("proofs", array)
        id?.let { json.put("id", it) }
        att?.let { json.put("att", it.json()) }
        return json.toString().toByteArray()
    }

    companion object {
        /** Throws on anything that is not a payload. */
        fun decode(data: ByteArray): CashuPayload {
            val json = JSONObject(String(data))
            val raw = json.getJSONArray("proofs")
            return CashuPayload(
                id = json.text("id"),
                mint = json.getString("mint"),
                proofs = List(raw.length()) { index ->
                    val item = raw.getJSONObject(index)
                    val dleq = item.optJSONObject("dleq")?.let { CashuProof.Dleq(it.getString("e"), it.getString("s"), it.getString("r")) }
                    CashuProof(item.getLong("amount"), item.getString("id"), item.getString("secret"), item.getString("C"), dleq)
                },
                // Evidence this build cannot read (a later format) must not cost the payer the ecash.
                att = json.optJSONObject("att")?.let { runCatching { CashuEvidence.parse(it) }.getOrNull() },
                unit = json.getString("unit")
            )
        }
    }
}
