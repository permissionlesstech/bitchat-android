package com.bitchat.android.cashu

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.bouncycastle.asn1.ASN1Boolean
import org.bouncycastle.asn1.ASN1Enumerated
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1Set
import org.bouncycastle.asn1.ASN1TaggedObject
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertPathValidator
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.util.Date
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * NUT-XX evidence: a format identifier plus that format's members. Hardware attestation is
 * evidence of app/device integrity, not proof of coin deletion.
 * See docs/cashu-attestation.md for platform differences and offline limits.
 */
data class CashuEvidence(
    val f: String,
    val certs: List<ByteArray>,
    /** apple-appattest only: enrollment authenticator data, and the assertion made for this payment with its signature. */
    val authData: ByteArray? = null,
    val sigAuthData: ByteArray? = null,
    val sig: ByteArray? = null
) {
    fun json(): JSONObject = JSONObject().put("f", f).put("certs", JSONArray(certs.map(::b64))).apply {
        authData?.let { put("authData", b64(it)) }
        sigAuthData?.let { put("sigAuthData", b64(it)) }
        sig?.let { put("sig", b64(it)) }
    }

    companion object {
        const val ANDROID = "android-rkp"
        const val APPLE = "apple-appattest"
        private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
        private fun unb64(text: String) = Base64.decode(text, Base64.DEFAULT)

        fun parse(json: JSONObject): CashuEvidence {
            val certs = json.getJSONArray("certs")
            return CashuEvidence(
                json.getString("f"),
                List(certs.length()) { unb64(certs.getString(it)) },
                json.optString("authData").takeIf { it.isNotEmpty() }?.let(::unb64),
                json.optString("sigAuthData").takeIf { it.isNotEmpty() }?.let(::unb64),
                json.optString("sig").takeIf { it.isNotEmpty() }?.let(::unb64)
            )
        }
    }
}

class CashuAttestationException(message: String) : Exception(message)

object CashuAttestationVerifier {
    data class Policy(
        /** SHA-256 of the root's SubjectPublicKeyInfo: only Google's remote-provisioning root. */
        val androidRoots: Set<String> = setOf("3ee44512a1af2beb39c889490c60ea3f82e43f5d5a5532f5ab9419f676cd07ec"),
        /** Apple App Attestation Root CA, DER. The payer does not send it; the receiver appends its own copy. */
        val appleRoot: ByteArray = pinnedAppleRoot,
        val iosAppIds: Set<String> = setOf("L3N5LHJD5Y.chat.bitchat"),
        val androidSignerDigests: Set<String> = setOf("3b03fa66a5451321100792f5b55a7b4966d5c8dc10c6daa40aa95ea489531bca"),
        val grapheneKeys: Set<String> = CashuTrust.grapheneKeys,
        val minAndroidVersion: Long = 43,
        val minAppleVersion: Long = 2,
        /** Test devices only: accepts development App Attest keys, any app signer and any build number. See [CashuTrust.policy]. */
        val development: Boolean = false
    )
    private val pinnedAppleRoot: ByteArray = Base64.decode(
        "MIICITCCAaegAwIBAgIQC/O+DvHN0uD7jG5yH2IXmDAKBggqhkjOPQQDAzBSMSYwJAYDVQQDDB1BcHBsZSBBcHAgQXR0ZXN0YXRpb24gUm9vdCBDQTETMBEGA1UECgwKQXBwbGUgSW5jLjETMBEGA1UECAwKQ2FsaWZvcm5pYTAeFw0yMDAzMTgxODMyNTNaFw00NTAzMTUwMDAwMDBaMFIxJjAkBgNVBAMMHUFwcGxlIEFwcCBBdHRlc3RhdGlvbiBSb290IENBMRMwEQYDVQQKDApBcHBsZSBJbmMuMRMwEQYDVQQIDApDYWxpZm9ybmlhMHYwEAYHKoZIzj0CAQYFK4EEACIDYgAERTHhmLW07ATaFQIEVwTtT4dyctdhNbJhFs/Ii2FdCgAHGbpphY3+d8qjuDngIN3WVhQUBHAoMeQ/cLiP1sOUtgjqK9auYen1mMEvRq9Sk3Jm5X8U62H+xTD3FE9TgS41o0IwQDAPBgNVHRMBAf8EBTADAQH/MB0GA1UdDgQWBBSskRBTM72+aEH/pwyp5frq5eWKoTAOBgNVHQ8BAf8EBAMCAQYwCgYIKoZIzj0EAwMDaAAwZQIwQgFGnByvsiVbpTKwSga0kP0e8EeDS4+sQmTvb7vn53O5+FRXgeLhpJ06ysC5PrOyAjEAp5U4xDgEgllF7En3VcE3iexZZtKeYnpqtijVoyFraWVIyd/dganmrduC1bmTBGwD",
        Base64.DEFAULT
    )
    private const val OID_APPLE_NONCE = "1.2.840.113635.100.8.2"
    private const val OID_ANDROID_KEY_DESCRIPTION = "1.3.6.1.4.1.11129.2.1.17"
    /** Present on attestation-key certificates issued by remote key provisioning. */
    private const val OID_ANDROID_PROVISIONING_INFO = "1.3.6.1.4.1.11129.2.1.30"

    private fun sha256(data: ByteArray) = CashuDleq.sha256(data)

    /** NUT-XX `A`: the client data hash an App Attest key is attested with. */
    val enrollmentChallenge: ByteArray get() = sha256("cashu-att-enroll-v1".toByteArray())

    /** NUT-XX `D`: commits to the receiver's request key [k] (33-byte compressed point) and to the proofs paid, in payload order. */
    fun paymentDigest(k: ByteArray, secrets: List<String>): ByteArray {
        require(k.size == 33 && secrets.isNotEmpty())
        return sha256("cashu-att-pay-v1".toByteArray() + k + secrets.fold(ByteArray(0)) { all, secret -> all + sha256(secret.toByteArray()) })
    }

    /** Throws unless [evidence] is valid for this request key and exactly these proofs. Keeps no state. */
    fun verify(evidence: CashuEvidence, k: ByteArray, secrets: List<String>,
               revocations: CashuRevocations?, now: Long = System.currentTimeMillis(), policy: Policy = Policy()) {
        val digest = paymentDigest(k, secrets)
        when (evidence.f) {
            CashuEvidence.APPLE -> {
                val key = verifyApple(evidence, now, policy)
                val authData = evidence.sigAuthData ?: fail("malformed assertion")
                val assertion = CashuAppleAuth.parse(authData, false)
                if (!assertion.rpId.contentEquals(evidence.authData!!.copyOfRange(0, 32))) fail("unknown app")
                if (!policy.development) assertion.checkRelease(policy.minAppleVersion)
                // Not tracked across payments: a replayed assertion signs a digest whose `k` is used up.
                if (assertion.counter <= 0) fail("invalid assertion counter")
                // App Attest signs the nonce as an ECDSA message (SHA256withECDSA).
                val valid = runCatching {
                    Signature.getInstance("SHA256withECDSA").run { initVerify(key); update(sha256(authData + digest)); verify(evidence.sig) }
                }.getOrDefault(false)
                if (!valid) fail("payment is not signed by the attested device")
            }
            CashuEvidence.ANDROID -> verifyAndroid(evidence, digest, revocations, now, policy)
            else -> fail("unknown evidence format")
        }
    }

    private fun fail(message: String): Nothing = throw CashuAttestationException(message)

    private fun number(value: BigInteger): Long {
        if (value.signum() < 0 || value.bitLength() > 63) fail("invalid attestation integer")
        return value.toLong()
    }

    private fun isKnownApp(rpIdHash: ByteArray, policy: Policy) = policy.iosAppIds.any { sha256(it.toByteArray()).contentEquals(rpIdHash) }

    /** [androidRoots] null: an Apple chain, whose last certificate is this device's own pinned root. */
    private fun verifyChain(ders: List<ByteArray>, androidRoots: Set<String>?, now: Long): List<X509Certificate> {
        val apple = androidRoots == null
        if (ders.size !in 2..8 || ders.any { it.size > 16_384 }) fail("malformed attestation")
        val factory = CertificateFactory.getInstance("X.509")
        val chain = ders.map { der ->
            val input = ByteArrayInputStream(der)
            (factory.generateCertificate(input) as X509Certificate).also { if (input.available() != 0) fail("trailing certificate data") }
        }
        // Android roots are pinned by public key, as Google publishes them.
        if (androidRoots != null && CashuDleq.hex(sha256(
                org.bouncycastle.asn1.x509.Certificate.getInstance(chain.last().encoded).subjectPublicKeyInfo.getEncoded("DER"))) !in androidRoots) fail("untrusted root")
        if (chain.map { CashuDleq.hex(sha256(it.encoded)) }.toSet().size != chain.size) fail("repeated certificate")
        // Apple credential certificates are short-lived: bound enrollment age independently.
        val validationTime = if (apple) {
            val issued = chain.first().notBefore.time
            if (issued > now + 300_000 || now - issued > CashuTrust.MAX_OFFLINE_MS) fail("Apple enrollment expired; open wallet online")
            chain.drop(1).forEach { it.checkValidity(Date(now)) }
            maxOf(issued, minOf(now, chain.first().notAfter.time - 1))
        } else now
        val params = PKIXParameters(setOf(TrustAnchor(chain.last(), null))).apply {
            isRevocationEnabled = false // Google status list is checked separately, including while offline.
            date = Date(validationTime)
        }
        chain.last().checkValidity(Date(now))
        CertPathValidator.getInstance("PKIX").validate(factory.generateCertPath(chain.dropLast(1)), params)
        val key = chain.first().publicKey as? ECPublicKey ?: fail("invalid payment key")
        if (key.params.curve.field.fieldSize != 256) fail("invalid payment key")
        return chain
    }

    private fun verifyApple(att: CashuEvidence, now: Long, policy: Policy): PublicKey {
        val chain = verifyChain(att.certs + policy.appleRoot, null, now)
        if (chain.drop(1).any { it.getExtensionValue(OID_APPLE_NONCE) != null }) fail("ambiguous Apple attestation")
        val leaf = chain[0]
        val authData = att.authData ?: fail("malformed attestation")
        val auth = CashuAppleAuth.parse(authData, true, policy.development)
        val outer = leaf.getExtensionValue(OID_APPLE_NONCE) ?: fail("missing nonce")
        val sequence = ASN1Sequence.getInstance(ASN1OctetString.getInstance(outer).octets)
        if (sequence.size() != 1) fail("malformed nonce")
        val tagged = ASN1TaggedObject.getInstance(sequence.getObjectAt(0))
        if (tagged.tagNo != 1 || !ASN1OctetString.getInstance(tagged.explicitBaseObject).octets.contentEquals(sha256(authData + enrollmentChallenge))) fail("wrong enrollment challenge")
        if (!policy.development) {
            if (!isKnownApp(auth.rpId, policy)) fail("unknown app")
            auth.checkRelease(policy.minAppleVersion)
        }
        val point = (leaf.publicKey as ECPublicKey).w
        val publicKey = byteArrayOf(4) + fixed(point.affineX.toByteArray()) + fixed(point.affineY.toByteArray())
        if (!auth.credential!!.contentEquals(sha256(publicKey))) fail("wrong credential")
        return leaf.publicKey
    }

    private fun fixed(value: ByteArray): ByteArray =
        if (value.size >= 32) value.copyOfRange(value.size - 32, value.size) else ByteArray(32 - value.size) + value

    /** The certificate of a key generated for this payment is the evidence: its attestation challenge is the digest. */
    private fun verifyAndroid(att: CashuEvidence, digest: ByteArray, revocations: CashuRevocations?, now: Long, policy: Policy) {
        val chain = verifyChain(att.certs, policy.androidRoots, now)
        // Trust only the hardware-issued occurrence nearest the root. No child keys are accepted.
        if (chain.indexOfLast { it.getExtensionValue(OID_ANDROID_KEY_DESCRIPTION) != null } != 0) fail("extended attestation chain")
        // Factory-provisioned attestation keys are shared by many devices and have leaked; only remotely provisioned ones count.
        if (chain[1].getExtensionValue(OID_ANDROID_PROVISIONING_INFO) == null) fail("attestation key was not remotely provisioned")
        (revocations ?: fail("open wallet online to refresh attestation security data")).check(chain, now)
        val leaf = chain[0]
        try {
            // KeyDescription ::= SEQUENCE { version, securityLevel, kmVersion, kmSecurityLevel,
            //   challenge, uniqueId, softwareEnforced, hardwareEnforced }
            val extension = leaf.getExtensionValue(OID_ANDROID_KEY_DESCRIPTION) ?: fail("malformed attestation")
            val description = ASN1Sequence.getInstance(ASN1OctetString.getInstance(extension).octets)
            if (description.size() != 8) fail("malformed key description")
            if (!ASN1OctetString.getInstance(description.getObjectAt(4)).octets.contentEquals(digest)) {
                fail("attestation belongs to a different payment")
            }
            // attestationApplicationId [709]: SEQUENCE { SET OF { name, version }, SET OF signerDigest }
            val appId = tagged(description.getObjectAt(6), 709) ?: fail("sender is not running a recognized bitchat build")
            val parts = ASN1Sequence.getInstance(ASN1OctetString.getInstance(appId).octets)
            val appPackages = ASN1Set.getInstance(parts.getObjectAt(0))
            if (appPackages.size() != 1 || number(org.bouncycastle.asn1.ASN1Integer.getInstance(ASN1Sequence.getInstance(appPackages.getObjectAt(0)).getObjectAt(1)).value).let { !policy.development && it < policy.minAndroidVersion }) fail("outdated app")
            val packages = ASN1Set.getInstance(parts.getObjectAt(0)).map {
                String(ASN1OctetString.getInstance(ASN1Sequence.getInstance(it).getObjectAt(0)).octets)
            }
            val signers = ASN1Set.getInstance(parts.getObjectAt(1)).map { CashuDleq.hex(ASN1OctetString.getInstance(it).octets) }
            if (packages != listOf("com.bitchat.droid") || signers.isEmpty() || (!policy.development && !policy.androidSignerDigests.containsAll(signers))) {
                fail("sender is not running a recognized bitchat build")
            }
            val securityLevel = number(ASN1Enumerated.getInstance(description.getObjectAt(1)).value)
            val keyLevel = number(ASN1Enumerated.getInstance(description.getObjectAt(3)).value)
            val hardware = description.getObjectAt(7)
            val root = tagged(hardware, 704)?.let(ASN1Sequence::getInstance) ?: fail("missing root of trust")
            if (root.size() != 4 || securityLevel !in 1..2 || keyLevel !in 1..2 || !ASN1Boolean.getInstance(root.getObjectAt(1)).isTrue) fail("untrusted device")
            val bootState = number(ASN1Enumerated.getInstance(root.getObjectAt(2)).value)
            val bootKey = ASN1OctetString.getInstance(root.getObjectAt(0)).octets
            if (bootState != 0L && !(bootState == 1L && CashuDleq.hex(bootKey) in policy.grapheneKeys)) fail("unrecognized operating system")
            fun integer(tag: Int): Long = tagged(hardware, tag)?.let { number(org.bouncycastle.asn1.ASN1Integer.getInstance(it).value) } ?: fail("missing platform security level")
            if (integer(702) != 0L) fail("payment key was not generated in secure hardware")
            if (integer(705) < 130000) fail("Android 13 or newer required")
            CashuTrust.checkPatch(integer(706), false, now)
            CashuTrust.checkPatch(integer(718), true, now)
            CashuTrust.checkPatch(integer(719), true, now)
        } catch (e: CashuAttestationException) {
            throw e
        } catch (e: Exception) {
            fail("malformed attestation")
        }
    }

    /** Content of the `[tag] EXPLICIT` entry in an AuthorizationList. */
    private fun tagged(list: Any, tag: Int): ASN1Primitive? =
        ASN1Sequence.getInstance(list).map { ASN1TaggedObject.getInstance(it) }
            .filter { it.tagNo == tag }.also { if (it.size > 1) fail("duplicate authorization") }
            .singleOrNull()?.explicitBaseObject?.toASN1Primitive()
}

/** Fresh hardware keys; offline creation requires available platform attestation certificates. */
object CashuDeviceAttestor {
    private const val PREFIX = "bitchat_cashu_attest_"

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** The certificate chain of a fresh hardware key attested to [digest]. The key signs nothing and is deleted again. */
    fun evidence(digest: ByteArray): CashuEvidence {
        val alias = PREFIX + CashuDleq.hex(digest).take(16)
        val store = keyStore()
        try {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setAttestationChallenge(digest)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
            return CashuEvidence(CashuEvidence.ANDROID, store.getCertificateChain(alias).map { it.encoded })
        } finally {
            runCatching { store.deleteEntry(alias) }
        }
    }

    /** Drops every attested key (panic wipe / identity reset). */
    fun wipe() {
        runCatching {
            val store = keyStore()
            store.aliases().toList().filter { it.startsWith(PREFIX) }.forEach(store::deleteEntry)
        }
    }
}
