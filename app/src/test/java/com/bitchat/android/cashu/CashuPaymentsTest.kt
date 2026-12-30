package com.bitchat.android.cashu

import android.app.Application
import android.content.Context
import com.bitchat.android.R
import com.bitchat.android.cashu.CashuNearbyWire.Kind
import com.bitchat.android.cashu.CashuNearbyWire.Message
import com.bitchat.android.cashu.CashuPayments.Step
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.util.hexEncodedString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Both sides of a nearby payment against a made-up mesh and wallet: synthetic keys, no funds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CashuPaymentsTest {
    private class FakeMoney(context: Context) : CashuPayments.Money(context) {
        val mint = "https://mint.example"
        var gate: CompletableDeferred<Unit>? = null
        var refuses = false
        val received = mutableListOf<String>()
        val sent = mutableListOf<String>()
        val owed = mutableMapOf<String, String>()
        /** Whether the mint answers, offline sending is on, and what this device can take without the mint. */
        var online = true
        var optin = false
        var cached = listOf(mint)
        var room = 1023L
        /** What the wallet says about a payment with evidence: not valid money, or kept as counted or not. */
        var invalid = false
        var attested = true
        var noEvidence = false
        /** What the mint does with kept ecash once it answers. */
        var mintRefuses = false
        val kept = mutableListOf<String>()
        /** Sats that left the wallet. */
        val debited = mutableListOf<Long>()
        val claimed = mutableSetOf<String>()
        override fun mints() = listOf(mint)
        override suspend fun reachable(mint: String) = online
        override suspend fun balances() = mapOf(mint to 1000L)
        override suspend fun create(amount: Long, mint: String, peer: String) = "token-$amount".also { debited += amount }
        override fun offlineSending() = optin
        override suspend fun offlineMints() = cached
        override suspend fun headroom() = room
        /** Whether this device has a network, a current revocation list, and gets one when it asks. */
        val network = MutableStateFlow(true)
        var listed = true
        var renews = true
        var tries = 0
        override fun online() = network
        override fun forgetFailedProbes() = Unit
        override suspend fun waiting() = kept.isNotEmpty()
        override suspend fun renewRevocations() = listed || renews.also { listed = it }
        override suspend fun formats() = listOfNotNull(CashuEvidence.ANDROID.takeIf { listed }, CashuEvidence.APPLE)
        override suspend fun seal(amount: Long, mints: List<String>, peer: String, id: String, k: ByteArray): CashuEnvelope.Sealed {
            if (noEvidence) throw CashuAttestationException("no key attestation")
            return CashuEnvelope.seal(payload(amount, mints.first()).encode(), k).also { debited += amount }
        }
        override suspend fun accept(payload: CashuPayload, id: String, from: String, option: CashuAttOption, asked: List<String>): CashuWallet.Accepted {
            if (invalid || payload.mint !in asked) throw CashuWallet.WalletException("not valid money")
            kept += id
            return CashuWallet.Accepted(payload.proofs.sumOf { it.amount }, attested, null)
        }
        override suspend fun fee(payload: CashuPayload) = 1L
        // The same as the real ones, without another thread.
        override suspend fun unseal(payload: String, from: String?, secret: ByteArray) =
            runCatching { CashuPayload.decode(CashuEnvelope.open(payload, CashuDleq.unhex(from!!), secret)) }.getOrNull()
        override suspend fun publicKey(secret: ByteArray) = CashuDleq.hex(CashuEnvelope.publicKey(secret))
        override suspend fun settle(): CashuWallet.Settled {
            tries++
            if (!online) return CashuWallet.Settled(0, emptySet(), emptySet(), "a mint did not answer")
            val ids = kept.toSet()
            kept.clear()
            return if (mintRefuses) CashuWallet.Settled(0, emptySet(), ids) else CashuWallet.Settled(ids.size.toLong(), ids, emptySet())
        }
        override suspend fun refused() = emptyList<CashuWallet.Pending>()
        fun payload(amount: Long, mint: String = this.mint) = CashuPayload("p", mint, listOf(CashuProof(amount, "00ab", "secret-$amount", "02cd")))
        /** `token-<sats>` is ecash of [mint], `token-other-<sats>` of another mint, anything else unreadable. */
        override suspend fun read(token: String): CashuWallet.TokenInfo? = token.takeIf { it.startsWith("token-") }?.let {
            CashuWallet.TokenInfo(if ("other" in it) "https://other.example" else mint, it.substringAfterLast('-').toLong(), true)
        }
        override suspend fun receive(token: String, from: String?): Long {
            gate?.await()
            check(!refuses && online)
            received += token
            return token.substringAfterLast('-').toLong() - 1
        }
        override suspend fun sent(token: String, mint: String) { sent += token }
        override fun owed() = owed.toMap()
        override suspend fun gone(token: String, mint: String) = token in claimed
        override suspend fun owe(token: String, mint: String?) { if (mint == null) owed.remove(token) else owed[token] = mint }
    }

    // Unit tests run without the app's resources: a sentence reads as its resource name and arguments.
    private val words = R.string::class.java.fields.associate { it.getInt(null) to it.name }
    private val context = mock<Context>().also { context ->
        whenever(context.getString(any(), anyVararg<Any>())).thenAnswer { call -> words[call.getArgument(0)] + call.arguments.drop(1).joinToString("") { " $it" } }
    }
    private val scheduler = TestCoroutineScheduler()
    private val money = FakeMoney(context)
    private val notes = mutableListOf<String>()
    private val sent = mutableListOf<Pair<NoisePayloadType, Message>>()
    private val broadcasts = mutableListOf<Pair<Boolean, Message>>()

    private val alice = "aaaaaaaaaaaaaaaa"
    private val aliceNoise = ByteArray(32) { 3 }
    private val aliceSigning = ByteArray(32) { 4 }
    private val session = AuthenticatedNoiseSession(aliceNoise, ByteArray(32) { 5 })
    private val bob = "bbbbbbbbbbbbbbbb"
    private val bobSession = AuthenticatedNoiseSession(ByteArray(32) { 6 }, ByteArray(32) { 7 })
    /** The session with alice as the mesh has it now. */
    private var current = session
    private val payerNonce = "11".repeat(32)
    private val receiverNonce = "22".repeat(32)

    private fun kind(type: NoisePayloadType) = when (type) {
        NoisePayloadType.CASHU_OFFER -> Kind.OFFER
        NoisePayloadType.CASHU_TOKEN -> Kind.TOKEN
        NoisePayloadType.CASHU_RECEIPT -> Kind.RECEIPT
        NoisePayloadType.CASHU_SELECT -> Kind.SELECT
        else -> Kind.VERIFY
    }

    private val mesh = mock<MeshService>().also { mesh ->
        whenever(mesh.getStaticNoisePublicKey()).thenReturn(ByteArray(32) { 1 })
        whenever(mesh.getSigningPublicKey()).thenReturn(ByteArray(32) { 2 })
        whenever(mesh.getPeerNicknames()).thenReturn(mapOf(alice to "alice", bob to "bob"))
        whenever(mesh.getPeerInfo(alice)).thenReturn(PeerInfo(alice, "alice", true, true, aliceNoise, aliceSigning, true, 0L, PeerCapabilities.CASHU_NEARBY))
        whenever(mesh.getPeerInfo(bob)).thenReturn(PeerInfo(bob, "bob", true, true, null, null, true, 0L, PeerCapabilities.CASHU_NEARBY))
        whenever(mesh.getNoiseSession(alice)).thenAnswer { current }
        doAnswer { sent += it.getArgument<NoisePayloadType>(1).let { type -> type to CashuNearbyWire.decode(kind(type), it.getArgument(2))!! }; Unit }
            .whenever(mesh).sendCashu(any(), any(), any())
        doAnswer { broadcasts += it.getArgument<Boolean>(0).let { cancel -> cancel to CashuNearbyWire.decode(if (cancel) Kind.CANCEL else Kind.REQUEST, it.getArgument(1))!! }; Unit }
            .whenever(mesh).broadcastCashu(any(), any())
    }

    private val engine = CashuPayments(
        context, CoroutineScope(StandardTestDispatcher(scheduler) + SupervisorJob()), { mesh }, { notes += it }, money, { true }
    )

    private fun arrives(type: NoisePayloadType, message: Message, from: String = alice, on: AuthenticatedNoiseSession = session) {
        engine.onMessage(from, type, CashuNearbyWire.encode(message), on)
        scheduler.runCurrent()
    }

    private fun token(id: String, token: String, from: String = alice, on: AuthenticatedNoiseSession = session) =
        arrives(NoisePayloadType.CASHU_TOKEN, Message(Kind.TOKEN, id, token), from, on)

    /** A payer's `SELECT` with its commitment; returns the nonce the offer answered with. */
    private fun select(id: String, from: String = alice, on: AuthenticatedNoiseSession = session): String {
        arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, id, sas = CashuNearbyWire.commitment(on.sessionToken, id, payerNonce)), from, on)
        return sent.last { it.first == NoisePayloadType.CASHU_OFFER }.second.sas!!
    }

    /** `started` reveals [nonce]. */
    private fun check(id: String, status: Int, from: String = alice, on: AuthenticatedNoiseSession = session, nonce: String? = payerNonce) =
        arrives(NoisePayloadType.CASHU_VERIFY, Message(Kind.VERIFY, id, status = status, sas = nonce.takeIf { status == CashuNearbyWire.STARTED }), from, on)

    /** The receipts sent since the last call: each goes out three times. */
    private fun receipts(): List<Message> {
        scheduler.advanceTimeBy(1_000)
        val all = sent.filter { it.first == NoisePayloadType.CASHU_RECEIPT }.map { it.second }
        sent.clear()
        assertEquals(0, all.size % 3)
        return all.distinct()
    }

    private fun rejected(id: String, reason: Int) = listOf(Message(Kind.RECEIPT, id, status = CashuNearbyWire.REJECTED, reason = reason))

    private fun ask(amount: Long?): String {
        engine.ask(amount)
        scheduler.runCurrent()
        return engine.asking.value!!.id
    }

    @Test fun aTokenIsSwappedOnceAndAnsweredTheSameWayAgain() {
        val id = ask(100)
        assertTrue(engine.asking.value!!.visible)
        val request = CashuNearbyWire.decodeRequest(broadcasts.single().second.text!!)!!
        assertEquals(CashuNearbyWire.Request(id, 100, "sat", true, listOf(money.mint), null, ByteArray(32) { 1 }.hexEncodedString(), ByteArray(32) { 2 }.hexEncodedString()), request)

        token(id, "token-other-100")
        assertEquals(rejected(id, CashuNearbyWire.TERMS), receipts())
        token(id, "token-99")
        assertEquals(rejected(id, CashuNearbyWire.TERMS), receipts())
        assertTrue(engine.asking.value!!.failed)

        val accepted = listOf(Message(Kind.RECEIPT, id, status = CashuNearbyWire.ACCEPTED, amount = 99))
        token(id, "token-100")
        assertEquals(accepted, receipts())
        assertEquals(99L, engine.asking.value!!.received)
        assertEquals(listOf(Message(Kind.CANCEL, id)), broadcasts.filter { it.first }.map { it.second }.distinct())
        assertEquals(3, broadcasts.count { it.first })

        token(id, "token-100")
        assertEquals(accepted, receipts())
        assertEquals(listOf("token-100"), money.received)
        // The request closed with the payment.
        token(id, "token-200")
        assertEquals(rejected(id, CashuNearbyWire.NOT_OPEN), receipts())
        // Nothing is asked for any more.
        val before = broadcasts.size
        scheduler.advanceTimeBy(10_000)
        assertEquals(before, broadcasts.size)
    }

    @Test fun aWalletAppsSessionIsDroppedOnceItsPaymentIsOverAndAPeersIsKept() {
        val id = ask(100)
        token(id, "token-99")
        scheduler.advanceTimeBy(2_000)
        verify(mesh, org.mockito.kotlin.never()).resetNoiseSession(alice)
        // The wallet app announces no bitchat capability.
        whenever(mesh.getPeerInfo(alice)).thenReturn(PeerInfo(alice, "alice", true, true, aliceNoise, aliceSigning, true, 0L))
        token(id, "token-99")
        scheduler.advanceTimeBy(2_000)
        verify(mesh).resetNoiseSession(alice)
    }

    @Test fun oneTokenIsSettledAtATime() {
        val id = ask(null)
        money.gate = CompletableDeferred()
        token(id, "token-10")
        assertTrue(engine.asking.value!!.settling)
        token(id, "token-10")
        assertEquals(emptyList<Message>(), receipts())
        token(id, "token-20")
        assertEquals(rejected(id, CashuNearbyWire.BUSY), receipts())
        token(id, "not a token")
        assertEquals(rejected(id, CashuNearbyWire.UNREADABLE), receipts())
        token("another request", "token-10")
        assertEquals(rejected("another request", CashuNearbyWire.NOT_OPEN), receipts())
        money.gate!!.complete(Unit)
        scheduler.runCurrent()
        assertEquals(listOf(Message(Kind.RECEIPT, id, status = CashuNearbyWire.ACCEPTED, amount = 9)), receipts())
    }

    @Test fun aMintThatDoesNotRedeemIsAnsweredNotClaimed() {
        val id = ask(null)
        money.refuses = true
        token(id, "token-10")
        assertEquals(rejected(id, CashuNearbyWire.NOT_CLAIMED), receipts())
        assertTrue(engine.asking.value!!.failed)
        assertTrue(engine.asking.value!!.visible)
    }

    @Test fun theReceiverFollowsThePayersEmojiCheck() {
        val id = ask(null)
        // Not for a request that is not open, and not before a commitment.
        check("another request", CashuNearbyWire.STARTED)
        check(id, CashuNearbyWire.STARTED)
        assertNull(engine.asking.value!!.emojis)

        val emojis = CashuNearbyWire.emojis(session.sessionToken, id, payerNonce, select(id))
        val bobs = CashuNearbyWire.emojis(bobSession.sessionToken, id, payerNonce, select(id, bob, bobSession))
        // Only the nonce that was committed to opens the check.
        check(id, CashuNearbyWire.STARTED, nonce = null)
        check(id, CashuNearbyWire.STARTED, nonce = receiverNonce)
        assertNull(engine.asking.value!!.emojis)
        check(id, CashuNearbyWire.STARTED)
        assertEquals(emojis, engine.asking.value!!.emojis)
        assertEquals("alice", engine.asking.value!!.payer)
        // One payer at a time.
        check(id, CashuNearbyWire.STARTED, bob, bobSession)
        assertEquals("alice", engine.asking.value!!.payer)
        // Every `started` gives the check another 10 s.
        scheduler.advanceTimeBy(9_000)
        check(id, CashuNearbyWire.STARTED)
        scheduler.advanceTimeBy(9_000)
        assertEquals(emojis, engine.asking.value!!.emojis)
        check(id, CashuNearbyWire.MATCHED, bob, bobSession)
        assertTrue(!engine.asking.value!!.matched)
        check(id, CashuNearbyWire.MATCHED)
        assertTrue(engine.asking.value!!.matched)
        assertNull(engine.asking.value!!.emojis)
        // A late `started` from the payer that matched changes nothing.
        check(id, CashuNearbyWire.STARTED)
        assertNull(engine.asking.value!!.emojis)

        check(id, CashuNearbyWire.STARTED, bob, bobSession)
        assertEquals(bobs, engine.asking.value!!.emojis)
        check(id, CashuNearbyWire.STOPPED, bob, bobSession)
        assertNull(engine.asking.value!!.emojis)
        // The session goes only once the payer's repeats have passed.
        verify(mesh, org.mockito.kotlin.never()).resetNoiseSession(bob)
        scheduler.advanceTimeBy(1_100)
        verify(mesh).resetNoiseSession(bob)

        check(id, CashuNearbyWire.STARTED, bob, bobSession)
        scheduler.advanceTimeBy(10_001)
        assertNull(engine.asking.value!!.emojis)
        assertNull(engine.asking.value!!.payer)

        // "They don't match" here: the payer hears it three times and that session is never checked again.
        check(id, CashuNearbyWire.STARTED)
        sent.clear()
        engine.mismatch()
        scheduler.advanceTimeBy(1_100)
        assertEquals(List(3) { NoisePayloadType.CASHU_VERIFY to Message(Kind.VERIFY, id, status = CashuNearbyWire.STOPPED) }, sent)
        verify(mesh).resetNoiseSession(alice)
        check(id, CashuNearbyWire.STARTED)
        assertNull(engine.asking.value!!.emojis)
    }

    @Test fun aSessionTakesOneCommitmentAndAnswersItWithOneNonce() {
        val id = ask(null)
        arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, id))
        assertNull(sent.single().second.sas)
        assertEquals("alice", engine.asking.value!!.payer)
        // That `SELECT` came without a commitment, so one that follows on its session gets no answer.
        arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, id, sas = "00".repeat(32)))
        assertEquals(1, sent.size)
        // A new session: the commitment is answered with a nonce, the same one every time it is repeated.
        val next = AuthenticatedNoiseSession(aliceNoise, ByteArray(32) { 8 })
        val nonce = select(id, on = next)
        assertEquals(64, nonce.length)
        assertEquals(nonce, select(id, on = next))
        assertEquals(3, sent.size)
    }

    @Test fun aPayerThatMatchedAndLeftOrWentQuietFreesTheScreen() {
        val id = ask(null)
        select(id)
        select(id, bob, bobSession)
        check(id, CashuNearbyWire.STARTED)
        check(id, CashuNearbyWire.MATCHED)
        assertTrue(engine.asking.value!!.matched)
        // It leaves the amount step.
        check(id, CashuNearbyWire.STOPPED)
        assertTrue(!engine.asking.value!!.matched)
        assertNull(engine.asking.value!!.payer)
        // It matches and is never heard of again.
        scheduler.advanceTimeBy(1_100)
        check(id, CashuNearbyWire.STARTED, bob, bobSession)
        check(id, CashuNearbyWire.MATCHED, bob, bobSession)
        assertEquals("bob", engine.asking.value!!.payer)
        scheduler.advanceTimeBy(60_001)
        assertTrue(!engine.asking.value!!.matched)
        assertNull(engine.asking.value!!.payer)
    }

    @Test fun aDirectSelectGetsARequestOfItsOwn() {
        arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, "d1", direct = true))
        val offer = sent.single().also { assertEquals(NoisePayloadType.CASHU_OFFER, it.first) }.second
        sent.clear()
        val request = CashuNearbyWire.decodeRequest(offer.text!!)!!
        assertEquals("d1", offer.id)
        assertEquals("d1", request.id)
        assertNull(request.amount)
        assertEquals(listOf(money.mint), request.mints)
        // Nothing was broadcast for it.
        assertTrue(broadcasts.isEmpty())

        // Only the key that asked may pay it, and a SELECT without `direct` needs an open request.
        token("d1", "token-30", bob, bobSession)
        assertEquals(rejected("d1", CashuNearbyWire.NOT_OPEN), receipts())
        arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, "d1"))
        assertEquals(rejected("d1", CashuNearbyWire.NOT_OPEN), receipts())
        arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, "d1", direct = true), bob, bobSession)
        assertEquals(rejected("d1", CashuNearbyWire.NOT_OPEN), receipts())

        token("d1", "token-30")
        assertEquals(listOf(Message(Kind.RECEIPT, "d1", status = CashuNearbyWire.ACCEPTED, amount = 29)), receipts())
        assertEquals(listOf("✓ wallet_nearby_received 29 alice"), notes)
        // Used once.
        token("d1", "token-31")
        assertEquals(rejected("d1", CashuNearbyWire.NOT_OPEN), receipts())
    }

    private fun request(id: String, noise: ByteArray = aliceNoise, signing: ByteArray = aliceSigning, att: CashuAttOption? = null) = CashuNearbyWire.encodeRequest(
        CashuNearbyWire.Request(id, null, "sat", true, listOf(money.mint), null, noise.hexEncodedString(), signing.hexEncodedString(), att)
    )

    private fun offer(request: String, on: AuthenticatedNoiseSession = session, nonce: String? = receiverNonce) =
        arrives(NoisePayloadType.CASHU_OFFER, Message(Kind.OFFER, "r1", request, sas = nonce), on = on)

    private fun sent(type: NoisePayloadType) = sent.filter { it.first == type }.map { it.second }

    private fun step() = engine.paying.value?.step

    /** Alice asks, this device picks her from the list and says the emojis match. [att]: she has no internet. */
    private fun checkAlice(att: CashuAttOption? = null) {
        engine.onBroadcast(alice, false, CashuNearbyWire.encode(Message(Kind.REQUEST, "r1", request("r1", att = att))))
        scheduler.runCurrent()
        engine.select("r1")
        scheduler.runCurrent()
        offer(request("r1", att = att))
        engine.confirm()
        scheduler.runCurrent()
    }

    /** The same, and it sends 40 sat. */
    private fun payAlice(att: CashuAttOption? = null, amount: Long = 40) {
        checkAlice(att)
        engine.send(amount)
        scheduler.runCurrent()
        if (att == null) {
            assertEquals(Step.SENDING, step())
            assertTrue(NoisePayloadType.CASHU_TOKEN to Message(Kind.TOKEN, "r1", "token-40") in sent)
        }
    }

    private fun receipt(status: Int, amount: Long? = null, reason: Int? = null) =
        arrives(NoisePayloadType.CASHU_RECEIPT, Message(Kind.RECEIPT, "r1", status = status, amount = amount, reason = reason))

    @Test fun thePayerTakesOnlyAnOfferBoundToThePeerAndItsSession() {
        engine.onBroadcast(alice, false, CashuNearbyWire.encode(Message(Kind.REQUEST, "r1", request("r1"))))
        // A request under a key its sender did not announce is not listed.
        engine.onBroadcast(alice, false, CashuNearbyWire.encode(Message(Kind.REQUEST, "r2", request("r2", noise = ByteArray(32) { 9 }))))
        scheduler.runCurrent()
        assertEquals(listOf(CashuPayments.Offer("r1", alice, "alice", null, 1)), engine.offers.value)

        engine.select("r1")
        scheduler.runCurrent()
        // Choosing a receiver starts over a new session, and the `SELECT` commits to a nonce it keeps to itself.
        org.mockito.kotlin.inOrder(mesh).apply {
            verify(mesh).resetNoiseSession(alice)
            verify(mesh).sendCashu(any(), any(), any())
        }
        val commit = sent.single().also { assertEquals(NoisePayloadType.CASHU_SELECT, it.first) }.second.sas!!
        offer(request("another id"))
        offer(request("r1", noise = ByteArray(32) { 9 }))
        offer(request("r1", signing = ByteArray(32) { 9 }))
        offer(request("r1"), on = bobSession)
        // An emoji check needs the receiver's nonce.
        offer(request("r1"), nonce = null)
        assertEquals(Step.CONNECTING, step())
        // No answer: the same `SELECT` again.
        scheduler.advanceTimeBy(2_001)
        assertEquals(listOf(Message(Kind.SELECT, "r1", sas = commit), Message(Kind.SELECT, "r1", sas = commit)), sent.map { it.second })

        offer(request("r1"))
        assertEquals(Step.CHECK, step())
        // `started` reveals the nonce of the commitment, and the emojis are made of both nonces.
        val started = sent.last().also { assertEquals(NoisePayloadType.CASHU_VERIFY, it.first) }.second
        assertEquals(CashuNearbyWire.STARTED, started.status)
        assertEquals(commit, CashuNearbyWire.commitment(session.sessionToken, "r1", started.sas!!))
        val emojis = CashuNearbyWire.emojis(session.sessionToken, "r1", started.sas!!, receiverNonce)
        assertEquals(emojis, engine.paying.value!!.emojis)
        // The receiver cannot change its nonce on that session.
        offer(request("r1"), nonce = "33".repeat(32))
        scheduler.advanceTimeBy(2_001)
        assertEquals(emojis, engine.paying.value!!.emojis)
        // The receiver says they differ: nothing is sent and the session goes.
        check("r1", CashuNearbyWire.STOPPED)
        assertEquals("stopped:them", engine.paying.value!!.outcome!!.result)
        scheduler.advanceTimeBy(1_100)
        verify(mesh, org.mockito.kotlin.times(2)).resetNoiseSession(alice)
        assertTrue(sent(NoisePayloadType.CASHU_TOKEN).isEmpty())
    }

    @Test fun aNewHandshakeDuringTheCheckStartsItOver() {
        engine.onBroadcast(alice, false, CashuNearbyWire.encode(Message(Kind.REQUEST, "r1", request("r1"))))
        scheduler.runCurrent()
        engine.select("r1")
        scheduler.runCurrent()
        offer(request("r1"))
        val first = sent(NoisePayloadType.CASHU_SELECT).single().sas to sent(NoisePayloadType.CASHU_VERIFY).last().sas
        assertTrue(engine.paying.value!!.emojis.isNotEmpty())

        // A new nonce is committed to, and the emojis wait for the new offer: "they match" does nothing until then.
        current = AuthenticatedNoiseSession(aliceNoise, ByteArray(32) { 8 })
        scheduler.advanceTimeBy(2_001)
        val commit = sent(NoisePayloadType.CASHU_SELECT).last().sas!!
        assertTrue(commit != first.first)
        assertTrue(engine.paying.value!!.emojis.isEmpty())
        engine.confirm()
        scheduler.runCurrent()
        assertEquals(Step.CHECK, step())

        offer(request("r1"), on = current, nonce = "33".repeat(32))
        scheduler.advanceTimeBy(2_000)
        val revealed = sent(NoisePayloadType.CASHU_VERIFY).last().sas!!
        assertTrue(revealed != first.second)
        assertEquals(commit, CashuNearbyWire.commitment(current.sessionToken, "r1", revealed))
        assertEquals(CashuNearbyWire.emojis(current.sessionToken, "r1", revealed, "33".repeat(32)), engine.paying.value!!.emojis)
    }

    @Test fun aReceiverThatWentQuietIsAskedAgainBeforeTheTokenLeaves() {
        // Refused: the payment ends there and nothing is made.
        checkAlice()
        scheduler.advanceTimeBy(10_001)
        engine.send(40)
        scheduler.runCurrent()
        receipt(CashuNearbyWire.REJECTED, reason = CashuNearbyWire.NOT_OPEN)
        assertEquals("rejected:01" to 40L, engine.paying.value!!.outcome!!.let { it.result to it.amount })

        // Answered: the same `SELECT` again, and no token before its offer.
        sent.clear()
        checkAlice()
        scheduler.advanceTimeBy(10_001)
        engine.send(40)
        scheduler.runCurrent()
        assertEquals(2, sent(NoisePayloadType.CASHU_SELECT).size)
        assertEquals(1, sent(NoisePayloadType.CASHU_SELECT).distinct().size)
        assertTrue(sent(NoisePayloadType.CASHU_TOKEN).isEmpty())
        // Another nonce on the same session is not an answer.
        offer(request("r1"), nonce = payerNonce)
        scheduler.advanceTimeBy(2_001)
        assertEquals(3, sent(NoisePayloadType.CASHU_SELECT).size)
        assertTrue(sent(NoisePayloadType.CASHU_TOKEN).isEmpty())
        offer(request("r1"))
        scheduler.advanceTimeBy(251)
        assertEquals(listOf(Message(Kind.TOKEN, "r1", "token-40")), sent(NoisePayloadType.CASHU_TOKEN))
        receipt(CashuNearbyWire.ACCEPTED, amount = 39)
        assertEquals("paid", engine.paying.value!!.outcome!!.result)
        assertTrue(money.sent == listOf("token-40"))
    }

    @Test fun leavingStopsAPaymentOnlyBeforeItsTokenIsMade() {
        // While the receiver is asked again nothing has left: the payment ends there.
        checkAlice()
        scheduler.advanceTimeBy(10_001)
        engine.send(40)
        scheduler.runCurrent()
        engine.leave()
        scheduler.runCurrent()
        assertNull(engine.paying.value)
        offer(request("r1"))
        scheduler.advanceTimeBy(12_000)
        assertTrue(sent(NoisePayloadType.CASHU_TOKEN).isEmpty())

        // The token left: the payment runs on.
        payAlice()
        engine.leave()
        scheduler.runCurrent()
        assertEquals(Step.SENDING, step())
    }

    @Test fun aRequestClosedDuringTheCheckEndsThePaymentWithNothingSent() {
        engine.onBroadcast(alice, false, CashuNearbyWire.encode(Message(Kind.REQUEST, "r1", request("r1"))))
        scheduler.runCurrent()
        engine.select("r1")
        scheduler.runCurrent()
        offer(request("r1"))
        assertEquals(Step.CHECK, step())
        engine.onBroadcast(alice, true, CashuNearbyWire.encode(Message(Kind.CANCEL, "r1")))
        scheduler.runCurrent()
        assertEquals("rejected:01", engine.paying.value!!.outcome!!.result)
        assertTrue(money.sent.isEmpty())
    }

    @Test fun anAcceptedReceiptEndsThePayment() {
        payAlice()
        receipt(CashuNearbyWire.ACCEPTED, amount = 39)
        assertEquals(CashuPayments.Outcome("paid", 40, "false", "wallet_nearby_paid 40 alice"), engine.paying.value!!.outcome)
        assertEquals(listOf("token-40"), money.sent)
        // The list is gone when its request is cancelled.
        engine.onBroadcast(alice, true, CashuNearbyWire.encode(Message(Kind.CANCEL, "r1")))
        scheduler.runCurrent()
        assertTrue(engine.offers.value.isEmpty())
    }

    @Test fun aRejectedTokenIsTakenBackNowOrAtTheNextSync() {
        payAlice()
        receipt(CashuNearbyWire.REJECTED, reason = CashuNearbyWire.NOT_CLAIMED)
        engine.paying.value!!.outcome!!.let { assertEquals("rejected:05" to "true", it.result to it.takenBack) }
        assertEquals(listOf("token-40"), money.received)

        money.refuses = true
        payAlice()
        receipt(CashuNearbyWire.REJECTED, reason = CashuNearbyWire.BUSY)
        engine.paying.value!!.outcome!!.let { assertEquals("rejected:02" to "later", it.result to it.takenBack) }
        assertEquals(mapOf("token-40" to money.mint), money.owed)
    }

    @Test fun aPaymentWithoutAReceiptStaysUnconfirmedUntilOneArrives() {
        payAlice()
        scheduler.advanceTimeBy(15_001)
        assertEquals("unconfirmed", engine.paying.value!!.outcome!!.result)
        assertEquals(5, sent.count { it.first == NoisePayloadType.CASHU_TOKEN })
        receipt(CashuNearbyWire.ACCEPTED, amount = 39)
        assertEquals("paid", engine.paying.value!!.outcome!!.result)
    }

    @Test fun aRequestPaidWithoutAnAnswerIsNotPaidTwice() {
        payAlice()
        scheduler.advanceTimeBy(15_001)
        engine.leave()
        engine.onBroadcast(alice, false, CashuNearbyWire.encode(Message(Kind.REQUEST, "r1", request("r1"))))
        scheduler.runCurrent()
        sent.clear()
        engine.select("r1")
        scheduler.advanceTimeBy(5_000)
        assertEquals("wallet_nearby_still_unconfirmed alice", engine.paying.value!!.outcome!!.words)
        assertTrue(sent.isEmpty())
        // The token is back: the request can be paid again.
        engine.takenBack("token-40")
        engine.leave()
        scheduler.runCurrent()
        payAlice()
    }

    @Test fun aLateReceiptSettlesAPaymentThatIsNoLongerOnScreen() {
        payAlice()
        scheduler.advanceTimeBy(15_001)
        engine.leave()
        engine.onBroadcast(alice, false, CashuNearbyWire.encode(Message(Kind.REQUEST, "r2", request("r2"))))
        scheduler.runCurrent()
        engine.select("r2")
        scheduler.runCurrent()
        // Another key cannot answer for the token.
        arrives(NoisePayloadType.CASHU_RECEIPT, Message(Kind.RECEIPT, "r1", status = CashuNearbyWire.REJECTED, reason = CashuNearbyWire.NOT_CLAIMED), on = bobSession)
        assertTrue(money.received.isEmpty())
        receipt(CashuNearbyWire.REJECTED, reason = CashuNearbyWire.NOT_CLAIMED)
        assertEquals(listOf("token-40"), money.received)
        assertEquals(listOf("wallet_nearby_not_claimed alice"), notes)
        assertEquals("r2" to Step.CONNECTING, engine.paying.value!!.let { it.id to it.step })
    }

    @Test fun aRequestOpenedDuringASwapStaysOpen() {
        val first = ask(100)
        money.gate = CompletableDeferred()
        token(first, "token-100")
        val second = ask(200)
        money.gate!!.complete(Unit)
        scheduler.runCurrent()
        assertEquals(listOf(Message(Kind.RECEIPT, first, status = CashuNearbyWire.ACCEPTED, amount = 99)), receipts())
        engine.asking.value!!.let { assertEquals(Triple(second, true, null), Triple(it.id, it.visible, it.received)) }
        assertEquals(listOf("✓ wallet_nearby_received 99 alice"), notes)
        token(second, "token-200")
        assertEquals(listOf(Message(Kind.RECEIPT, second, status = CashuNearbyWire.ACCEPTED, amount = 199)), receipts())
    }

    @Test fun askingForTheSameAmountAgainKeepsTheRequest() {
        val id = ask(100)
        assertEquals(id, ask(100))
        assertTrue(id != ask(200))
    }

    @Test fun aPeerPushesOutOnlyItsOwnDirectRequests() {
        arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, "b", direct = true), bob, bobSession)
        repeat(70) { arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, "d$it", direct = true)) }
        sent.clear()
        token("d0", "token-5")
        assertEquals(rejected("d0", CashuNearbyWire.NOT_OPEN), receipts())
        token("d69", "token-5")
        assertEquals(CashuNearbyWire.ACCEPTED, receipts().single().status)
        token("b", "token-6", bob, bobSession)
        assertEquals(CashuNearbyWire.ACCEPTED, receipts().single().status)
    }

    @Test fun aTokenToTakeBackStaysQueuedUntilItIsBackOrSpent() {
        money.refuses = true
        money.owed["token-1"] = money.mint
        money.owed["token-2"] = money.mint
        money.claimed += "token-2"
        fun sync() {
            CoroutineScope(StandardTestDispatcher(scheduler)).launch { engine.sync() }
            scheduler.runCurrent()
        }
        // Mint list is empty for the real wallet behind sync: only the queue is at work here.
        whenever(context.getSharedPreferences(any(), any())).thenReturn(mock())
        sync()
        assertEquals(setOf("token-1"), money.owed.keys)
        money.refuses = false
        sync()
        assertTrue(money.owed.isEmpty())
        assertEquals(listOf("token-1"), money.received)
    }

    @Test fun aRequestNobodyAnswersIsGivenUpAfterTwelveSeconds() {
        engine.onBroadcast(alice, false, CashuNearbyWire.encode(Message(Kind.REQUEST, "r1", request("r1"))))
        scheduler.runCurrent()
        engine.select("r1")
        scheduler.advanceTimeBy(12_001)
        assertEquals("failed:no connection", engine.paying.value!!.outcome!!.result)
        // SELECT, SELECT again, then new handshakes.
        assertTrue(sent.count { it.first == NoisePayloadType.CASHU_SELECT } >= 2)
        verify(mesh, org.mockito.kotlin.atLeastOnce()).resetNoiseSession(alice)
        // Its list entry went 25 s after the last broadcast.
        scheduler.advanceTimeBy(13_000)
        assertTrue(engine.offers.value.isEmpty())
    }

    // region A receiver without internet (docs/cashu-attestation.md)

    private fun asked() = CashuNearbyWire.decodeRequest(broadcasts.last { !it.first }.second.text!!)!!

    /** A payment with evidence as a payer seals it to the request key [k]. */
    private fun evidence(id: String, k: String, amount: Long = 300, mint: String = money.mint, from: String = alice, on: AuthenticatedNoiseSession = session): Message {
        val sealed = CashuEnvelope.seal(money.payload(amount, mint).encode(), CashuDleq.unhex(k))
        return Message(Kind.TOKEN, id, key = sealed.E, payload = sealed.c).also { arrives(NoisePayloadType.CASHU_TOKEN, it, from, on) }
    }

    private fun receipt(id: String, status: Int, amount: Long) = listOf(Message(Kind.RECEIPT, id, status = status, amount = amount))

    @Test fun withoutAMintTheRequestAsksForEvidenceOrIsHidden() {
        money.online = false
        val id = ask(300)
        assertEquals(1023L, engine.asking.value!!.offline)
        assertTrue(engine.asking.value!!.visible)
        val att = asked().att!!
        assertEquals(listOf(CashuEvidence.ANDROID, CashuEvidence.APPLE) to 1023L, att.f to att.mx)
        assertEquals(listOf(money.mint), asked().mints)
        // The same key for as long as the request is open.
        scheduler.advanceTimeBy(3_500)
        assertEquals(att.k, asked().att!!.k)

        // The limit is used up: nobody is asked any more.
        money.room = 0
        scheduler.advanceTimeBy(3_500)
        scheduler.runCurrent()
        assertEquals("mint", engine.asking.value!!.hidden)
        assertNull(engine.asking.value!!.offline)
        assertTrue(broadcasts.any { it.first })
        // No mint keys on this device: a payment could not be checked.
        money.room = 1023
        money.cached = emptyList()
        scheduler.advanceTimeBy(3_500)
        scheduler.runCurrent()
        assertEquals("mint", engine.asking.value!!.hidden)

        // The mint answers again: the same request, without `att`.
        money.online = true
        scheduler.advanceTimeBy(3_500)
        scheduler.runCurrent()
        assertTrue(engine.asking.value!!.visible)
        assertNull(engine.asking.value!!.offline)
        assertEquals(id, asked().id)
        assertNull(asked().att)
    }

    @Test fun withoutARevocationListTheReceiverSaysThatOnlyIphonesCanPay() {
        money.online = false
        money.listed = false
        money.renews = false
        ask(300)
        assertEquals(listOf(CashuEvidence.APPLE), asked().att!!.f)
        assertTrue(engine.asking.value!!.iphonesOnly)
        // The list arrives while the request is open.
        money.listed = true
        scheduler.advanceTimeBy(3_500)
        scheduler.runCurrent()
        assertEquals(listOf(CashuEvidence.ANDROID, CashuEvidence.APPLE), asked().att!!.f)
        assertTrue(engine.asking.value!!.visible && !engine.asking.value!!.iphonesOnly)
    }

    @Test fun keptEcashSettlesAndTheRevocationListIsRenewedOnceTheNetworkReturns() {
        scheduler.runCurrent()
        money.network.value = false
        money.online = false
        money.listed = false
        val id = ask(300)
        evidence(id, asked().att!!.k)
        val before = money.tries
        // Nothing is tried without a network.
        scheduler.advanceTimeBy(600_000)
        assertEquals(before, money.tries)
        assertEquals(1, money.kept.size)

        // The mint is not in reach at once: tried again on its own.
        money.network.value = true
        scheduler.runCurrent()
        assertEquals(before + 1, money.tries)
        assertTrue(money.listed)
        money.online = true
        scheduler.advanceTimeBy(5_001)
        assertTrue(money.kept.isEmpty())
        assertEquals(before + 2, money.tries)
        // Done: no more tries.
        scheduler.advanceTimeBy(600_000)
        assertEquals(before + 2, money.tries)
    }

    @Test fun aMintThatStaysAwayIsNotAskedForever() {
        scheduler.runCurrent()
        money.online = false
        val id = ask(300)
        evidence(id, asked().att!!.k)
        val before = money.tries
        scheduler.advanceTimeBy(3_600_000)
        assertEquals(before + 6, money.tries)
    }

    @Test fun evidenceIsKeptAsPendingAndClosesTheRequest() {
        money.online = false
        val id = ask(300)
        val token = evidence(id, asked().att!!.k)
        assertEquals(receipt(id, CashuNearbyWire.PENDING, 300), receipts())
        assertEquals(300L to "pending", engine.asking.value!!.let { it.received to it.kept })
        assertEquals(1, money.kept.size)
        // The same payment again gets the same answer and is not kept twice.
        arrives(NoisePayloadType.CASHU_TOKEN, token)
        assertEquals(receipt(id, CashuNearbyWire.PENDING, 300), receipts())
        assertEquals(1, money.kept.size)
        assertEquals(listOf(Message(Kind.CANCEL, id)), broadcasts.filter { it.first }.map { it.second }.distinct())
        // The request closed with the payment.
        evidence(id, asked().att!!.k, 200)
        assertEquals(rejected(id, CashuNearbyWire.NOT_OPEN), receipts())
    }

    @Test fun evidenceTheWalletDoesNotCountIsKeptUnconfirmed() {
        money.online = false
        money.attested = false
        val id = ask(null)
        evidence(id, asked().att!!.k)
        assertEquals(receipt(id, CashuNearbyWire.UNCONFIRMED, 300), receipts())
        assertEquals(300L to "uncounted", engine.asking.value!!.let { it.received to it.kept })
    }

    @Test fun evidenceThatIsNotValidMoneyIsRejected() {
        money.online = false
        val id = ask(null)
        val k = asked().att!!.k
        // Sealed to another key: it cannot be read.
        evidence(id, CashuDleq.hex(CashuEnvelope.publicKey(ByteArray(32) { 9 })))
        assertEquals(rejected(id, CashuNearbyWire.UNREADABLE), receipts())
        // A mint the request did not name.
        evidence(id, k, mint = "https://other.example")
        assertEquals(rejected(id, CashuNearbyWire.TERMS), receipts())
        money.invalid = true
        evidence(id, k)
        assertEquals(rejected(id, CashuNearbyWire.TERMS), receipts())
        assertTrue(money.kept.isEmpty())
        assertTrue(engine.asking.value!!.let { it.failed && it.visible })
    }

    @Test fun aMintThatAnswersAfterAllSwapsTheEvidencePayment() {
        money.online = false
        val id = ask(null)
        val k = asked().att!!.k
        money.online = true
        money.mintRefuses = true
        evidence(id, k, 200)
        assertEquals(rejected(id, CashuNearbyWire.NOT_CLAIMED), receipts())
        money.mintRefuses = false
        evidence(id, k)
        // What arrived after the mint's fee, and nothing waits.
        assertEquals(receipt(id, CashuNearbyWire.ACCEPTED, 299), receipts())
        assertEquals(299L to null, engine.asking.value!!.let { it.received to it.kept })
    }

    @Test fun aPlainTokenWithoutTheMintIsNotClaimed() {
        money.online = false
        val id = ask(null)
        token(id, "token-10")
        assertEquals(rejected(id, CashuNearbyWire.NOT_CLAIMED), receipts())
        assertTrue(engine.asking.value!!.visible)
    }

    @Test fun evidenceIsReadOnlyForARequestThatAskedForIt() {
        val id = ask(null)
        assertNull(asked().att)
        evidence(id, CashuDleq.hex(CashuEnvelope.publicKey(ByteArray(32) { 9 })))
        assertEquals(rejected(id, CashuNearbyWire.UNREADABLE), receipts())
        assertTrue(money.kept.isEmpty())
    }

    @Test fun aDirectSelectWithoutAMintIsAnsweredWithEvidenceTermsOrRefused() {
        money.online = false
        arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, "d1", direct = true))
        val att = CashuNearbyWire.decodeRequest(sent.single().second.text!!)!!.att!!
        sent.clear()
        // Only the key that asked may pay it.
        evidence("d1", att.k, from = bob, on = bobSession)
        assertEquals(rejected("d1", CashuNearbyWire.NOT_OPEN), receipts())
        evidence("d1", att.k, 30)
        assertEquals(receipt("d1", CashuNearbyWire.PENDING, 30), receipts())
        assertEquals(listOf("✓ wallet_nearby_received_pending 30 alice"), notes)

        money.cached = emptyList()
        arrives(NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, "d2", direct = true))
        assertEquals(rejected("d2", CashuNearbyWire.NOT_OPEN), receipts())
    }

    private val offline = CashuAttOption(CashuDleq.hex(CashuEnvelope.publicKey(ByteArray(32) { 8 })), listOf(CashuEvidence.ANDROID, CashuEvidence.APPLE), 500)

    private fun outcome() = engine.paying.value!!.outcome!!

    @Test fun withoutOfflineSendingNothingIsDebited() {
        payAlice(offline)
        assertEquals(CashuPayments.Outcome("refused:optin", 0, "false", "wallet_nearby_offline_off alice"), outcome())
        assertTrue(money.debited.isEmpty())
        assertTrue(sent.none { it.first == NoisePayloadType.CASHU_TOKEN || it.first == NoisePayloadType.CASHU_VERIFY })
        assertTrue(engine.offers.value.single().offline)
    }

    @Test fun moreThanTheReceiverTakesOrEvidenceItCannotCheckIsRefusedBeforeAnyDebit() {
        money.optin = true
        payAlice(offline, amount = 501)
        assertEquals(CashuPayments.Outcome("refused:limit", 501, "false", "wallet_nearby_offline_limit alice 500"), outcome())
        // The receiver's phone is the one that has to do something.
        payAlice(offline.copy(f = listOf(CashuEvidence.APPLE)))
        assertEquals("refused:receiver" to "wallet_nearby_offline_receiver alice", outcome().let { it.result to it.words })
        money.noEvidence = true
        payAlice(offline)
        assertEquals(CashuPayments.Outcome("refused:evidence", 40, "false", "wallet_nearby_offline_evidence alice"), outcome())
        assertTrue(money.debited.isEmpty())
        assertTrue(sent.none { it.first == NoisePayloadType.CASHU_TOKEN })
    }

    @Test fun anEvidencePaymentEndsPendingUncountedOrPaid() {
        money.optin = true
        payAlice(offline)
        // Evidence in place of the token, sealed to the request key.
        val token = sent.last { it.first == NoisePayloadType.CASHU_TOKEN }.second
        assertNull(token.text)
        assertEquals(money.payload(40), CashuPayload.decode(CashuEnvelope.open(token.payload!!, CashuDleq.unhex(token.key!!), ByteArray(32) { 8 })))
        receipt(CashuNearbyWire.PENDING, amount = 40)
        assertEquals(CashuPayments.Outcome("pending", 40, "false", "wallet_nearby_paid_pending 40 alice"), outcome())

        payAlice(offline)
        receipt(CashuNearbyWire.UNCONFIRMED, amount = 40)
        assertEquals(CashuPayments.Outcome("uncounted", 40, "false", "wallet_nearby_paid_uncounted 40 alice"), outcome())

        payAlice(offline)
        receipt(CashuNearbyWire.ACCEPTED, amount = 39)
        assertEquals("paid", outcome().result)
        assertEquals(listOf(40L, 40L, 40L), money.debited)
        // No token was made, so none is marked as claimed.
        assertTrue(money.sent.isEmpty())
    }

    @Test fun anEvidencePaymentIsNeverTakenBack() {
        money.optin = true
        payAlice(offline)
        // A busy receiver may still take a repeat.
        receipt(CashuNearbyWire.REJECTED, reason = CashuNearbyWire.BUSY)
        assertEquals(Step.SENDING, step())
        receipt(CashuNearbyWire.REJECTED, reason = CashuNearbyWire.TERMS)
        assertEquals(CashuPayments.Outcome("rejected:04", 40, "false", "wallet_nearby_offline_refused alice"), outcome())

        // No receipt: repeated from memory for 15 s, then left unconfirmed until one arrives.
        payAlice(offline)
        scheduler.advanceTimeBy(15_001)
        assertEquals(CashuPayments.Outcome("unconfirmed", 40, "false", "wallet_nearby_unconfirmed 40 alice"), outcome())
        val tokens = sent.filter { it.first == NoisePayloadType.CASHU_TOKEN }.map { it.second }.takeLast(5)
        assertEquals(1, tokens.distinct().size)
        receipt(CashuNearbyWire.PENDING, amount = 40)
        assertEquals("pending", outcome().result)
        assertTrue(money.received.isEmpty() && money.owed.isEmpty())
    }

    @Test fun anEvidencePaymentWithoutAnAnswerIsNotMadeAgain() {
        money.optin = true
        payAlice(offline)
        scheduler.advanceTimeBy(15_001)
        checkAlice(offline)
        assertEquals("refused:unconfirmed" to "wallet_nearby_offline_still_unconfirmed alice", outcome().let { it.result to it.words })
        assertEquals(listOf(40L), money.debited)
        // Busy is not an answer: a repeat may have come through before.
        receipt(CashuNearbyWire.REJECTED, reason = CashuNearbyWire.BUSY)
        assertEquals("refused:unconfirmed", outcome().result)
        receipt(CashuNearbyWire.PENDING, amount = 40)
        assertEquals("pending", outcome().result)
    }

    @Test fun aRequestWithoutAttIsPaidWithAPlainTokenInEitherMode() {
        money.optin = true
        payAlice()
        receipt(CashuNearbyWire.ACCEPTED, amount = 39)
        assertEquals("paid", outcome().result)
        assertEquals(listOf("token-40"), money.sent)
    }

    // endregion
}
