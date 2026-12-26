package com.bitchat.android.cashu

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64

/** Shared NUT-XX vectors: the same file is checked by CashuAttestationTests.swift. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CashuAttestationTest {
    private val fixture = JSONObject(javaClass.getResourceAsStream("/contracts/cashu-attestation-v3.json")!!.bufferedReader().readText())
    private val now get() = fixture.getLong("now")
    private val k get() = CashuDleq.unhex(fixture.getString("k"))
    private val secrets get() = strings(fixture.getJSONArray("secrets"))
    private fun strings(array: JSONArray) = List(array.length()) { array.getString(it) }
    private fun policy(development: Boolean = false) = CashuAttestationVerifier.Policy(
        androidRoots = setOf(fixture.getString("rootSpki")), appleRoot = Base64.getDecoder().decode(fixture.getString("root")),
        iosAppIds = setOf(fixture.getString("iosAppID")), androidSignerDigests = setOf(fixture.getString("androidSigner")),
        grapheneKeys = setOf(fixture.getString("grapheneKey")),
        development = development
    )
    private fun case(index: Int) = fixture.getJSONArray("cases").getJSONObject(index)
    private fun stock() = CashuEvidence.parse(case(0).getJSONObject("att"))
    private fun verify(evidence: CashuEvidence, k: ByteArray = this.k, secrets: List<String> = this.secrets,
                       revocations: CashuRevocations? = CashuRevocations(now, emptySet()), development: Boolean = false) =
        CashuAttestationVerifier.verify(evidence, k, secrets, revocations, now, policy(development))

    @Test fun sharedAndroidAndAppleVectors() {
        for (i in 0 until fixture.getJSONArray("cases").length()) {
            val evidence = CashuEvidence.parse(case(i).getJSONObject("att"))
            val result = runCatching { verify(evidence, development = case(i).getBoolean("development")) }
            assertEquals("${case(i).getString("name")}: ${result.exceptionOrNull()}", case(i).getBoolean("valid"), result.isSuccess)
            // Evidence survives its own wire encoding.
            assertEquals(result.isSuccess, runCatching { verify(CashuEvidence.parse(JSONObject(evidence.json().toString())), development = case(i).getBoolean("development")) }.isSuccess)
        }
        // The relaxed policy exists for test devices only and is off by default.
        assertFalse(CashuAttestationVerifier.Policy().development)
        // It takes a build below the first release with this code: a branch build has the number of the release before.
        val older = (0 until fixture.getJSONArray("cases").length()).map(::case).first { it.getString("name") == "outdated_app" }
        verify(CashuEvidence.parse(older.getJSONObject("att")), development = true)
        assertEquals(setOf("3ee44512a1af2beb39c889490c60ea3f82e43f5d5a5532f5ab9419f676cd07ec"), CashuAttestationVerifier.Policy().androidRoots)
        // The built-in Apple root is the real one.
        assertEquals("1cb9823ba28ba6ad2d33a006941de2ae4f513ef1d4e831b9f7e0fa7b6242c932",
            CashuDleq.hex(java.security.MessageDigest.getInstance("SHA-256").digest(CashuAttestationVerifier.Policy().appleRoot)))
    }

    @Test fun digestsMatchTheNutVectorsAndBindKeyAndProofs() {
        assertEquals(fixture.getString("D"), CashuDleq.hex(CashuAttestationVerifier.paymentDigest(k, secrets)))
        assertEquals(fixture.getString("A"), CashuDleq.hex(CashuAttestationVerifier.enrollmentChallenge))
        // Evidence covers exactly these proofs, in this order, for this request key.
        val stock = stock()
        // Android evidence is the certificate chain alone.
        assertNull(stock.sig)
        assertFalse(stock.json().has("sig"))
        assertTrue(runCatching { verify(stock, secrets = secrets.reversed()) }.isFailure)
        assertTrue(runCatching { verify(stock, secrets = secrets.take(1)) }.isFailure)
        assertTrue(runCatching { verify(stock, k = CashuEnvelope.publicKey(ByteArray(32) { 7 })) }.isFailure)
        assertTrue(runCatching { verify(stock.copy(f = "android-key")) }.isFailure)
    }

    @Test fun missingStaleFutureAndRevokedSecurityDataFailClosed() {
        val stock = stock()
        assertTrue(runCatching { verify(stock, revocations = null) }.isFailure)
        assertTrue(runCatching { verify(stock, revocations = CashuRevocations(now - CashuTrust.MAX_OFFLINE_MS - 1, emptySet())) }.isFailure)
        assertTrue(runCatching { verify(stock, revocations = CashuRevocations(now + 300_001, emptySet())) }.isFailure)
        val leaf = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(stock.certs[0])) as X509Certificate
        assertTrue(runCatching { verify(stock, revocations = CashuRevocations(now, setOf(leaf.serialNumber.toString(16)))) }.isFailure)
        // A payer checking its own evidence uses its list whatever its age: the receiver's list decides.
        val stale = CashuRevocations(now - CashuTrust.MAX_OFFLINE_MS - 1, emptySet())
        verify(stock, revocations = stale.copy(fetchedAt = now))
        assertTrue(runCatching { verify(stock, revocations = stale.copy(fetchedAt = now, serials = setOf(leaf.serialNumber.toString(16)))) }.isFailure)
        assertTrue(runCatching { CashuRevocations.parse("{}", now) }.isFailure)
        assertTrue(runCatching { CashuRevocations.parse("{\"entries\":{\"01\":{\"status\":\"UNKNOWN\"}}}", now) }.isFailure)
    }

    @Test fun envelopeMatchesTheSharedVectorAndCarriesAVerifiablePayment() {
        val envelope = fixture.getJSONObject("envelope")
        val e = CashuDleq.unhex(envelope.getString("e"))
        val secret = CashuDleq.unhex(fixture.getString("kSecret"))
        val E = CashuDleq.unhex(envelope.getString("E"))
        val plaintext = envelope.getString("plaintext").toByteArray()
        // NIP-44's own example: secrets 1 and 2 share this conversation key.
        assertEquals("c41c775356fd92eadc63ff5a0dc1da211b268cbea22316767095b2871ea1412d", CashuDleq.hex(CashuEnvelope.conversationKey(secret, E)))
        val sealed = CashuEnvelope.seal(plaintext, k, e, CashuDleq.unhex(envelope.getString("nonce")))
        assertEquals(envelope.getString("E"), sealed.E)
        assertEquals(envelope.getString("c"), sealed.c)
        val opened = CashuEnvelope.open(envelope.getString("c"), E, secret)
        assertArrayEquals(plaintext, opened)
        // What comes out is a NUT-18 payload whose evidence verifies against its own proofs.
        val payload = CashuPayload.decode(opened)
        assertEquals(secrets, payload.proofs.map { it.secret })
        assertEquals("https://mint.example", payload.mint)
        verify(payload.att!!, secrets = payload.proofs.map { it.secret })
        assertEquals(payload, CashuPayload.decode(payload.encode()).copy(att = payload.att))
        // Evidence in a format this build cannot read is dropped, not fatal: the ecash is still taken.
        val later = JSONObject(String(opened)).put("att", JSONObject().put("f", "later-format").put("proof", "x")).toString().toByteArray()
        assertNull(CashuPayload.decode(later).att)
        // A flipped bit, another key and a truncated payload are all refused.
        val raw = Base64.getDecoder().decode(envelope.getString("c")).also { it[40] = (it[40].toInt() xor 1).toByte() }
        assertTrue(runCatching { CashuEnvelope.open(Base64.getEncoder().encodeToString(raw), E, secret) }.isFailure)
        assertTrue(runCatching { CashuEnvelope.open(envelope.getString("c"), E, e) }.isFailure)
        assertTrue(runCatching { CashuEnvelope.open(envelope.getString("c").take(40), E, secret) }.isFailure)
        val random = CashuEnvelope.seal("x".toByteArray(), k)
        assertArrayEquals("x".toByteArray(), CashuEnvelope.open(random.c, CashuDleq.unhex(random.E), secret))
        assertEquals(listOf(32, 32, 64, 96, 128, 256, 320, 448, 640, 1024, 65_536),
            listOf(1, 32, 33, 65, 100, 250, 320, 400, 515, 900, 65_535).map(CashuEnvelope::paddedLength))
    }
}
