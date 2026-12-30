package com.bitchat.android.cashu

import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import com.bitchat.android.BuildConfig
import com.bitchat.android.R
import com.bitchat.android.cashu.CashuNearbyWire.Kind
import com.bitchat.android.cashu.CashuNearbyWire.Message
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.session.ChatSessionScope
import com.bitchat.android.ui.session.MeshAccess
import com.bitchat.android.util.hexEncodedString
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.security.SecureRandom
import javax.inject.Inject

/**
 * Nearby payments (docs/cashu-nearby.md): this device asks to be paid, pays a request it sees
 * nearby, or pays the person in a private chat (`/pay`). It lives as long as the chat session
 * and works with the wallet screen closed. A receiver without internet is paid with device
 * evidence (docs/cashu-attestation.md). All of its payment state is touched on [scope] only.
 */
@ActivityRetainedScoped
class CashuPayments(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mesh: () -> MeshService,
    /** Shows a system line in the conversation the user is looking at. */
    private val notify: (String) -> Unit,
    private val wallet: Money = Money(context),
    val bluetoothOn: () -> Boolean = {
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled }.getOrNull() == true
    }
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        sessionScope: ChatSessionScope,
        meshAccess: MeshAccess,
        messageManager: MessageManager
    ) : this(
        context,
        sessionScope.scope,
        mesh = { meshAccess.unified },
        notify = { text -> sessionScope.scope.launch(Dispatchers.Main) { messageManager.addSystemMessageToActiveTimeline(text) } }
    )

    /** The wallet as a payment uses it; tests put their own here. */
    open class Money(private val context: Context) {
        open fun mints(): List<String> = CashuWallet.mints(context)
        open suspend fun reachable(mint: String): Boolean = CashuWallet.reachable(mint)
        open suspend fun balances(): Map<String, Long> =
            withContext(Dispatchers.IO) { CashuWallet.summary(context).mints.associate { it.url to it.balance } }
        open suspend fun create(amount: Long, mint: String, peer: String): String =
            withContext(Dispatchers.IO) { CashuWallet.createToken(context, amount, mint, peer) }
        open suspend fun read(token: String): CashuWallet.TokenInfo? = withContext(Dispatchers.IO) { CashuWallet.tokenInfo(token) }
        open suspend fun receive(token: String, from: String?): Long =
            withContext(Dispatchers.IO) { CashuWallet.receiveToken(context, token, from) }
        open suspend fun sent(token: String, mint: String) = withContext(Dispatchers.IO) { CashuWallet.markSent(context, token, mint) }
        open fun owed(): Map<String, String> = CashuWallet.owed(context)
        open suspend fun owe(token: String, mint: String?) = withContext(Dispatchers.IO) { CashuWallet.owe(context, token, mint) }
        /** Whether the mint says [token] was spent, so taking it back can never work. */
        open suspend fun gone(token: String, mint: String): Boolean = withContext(Dispatchers.IO) { CashuWallet.spent(context, token, mint) }


        // Paying and being paid without the mint.

        open fun offlineSending(): Boolean = CashuWallet.offlineSending(context)
        /** The mints whose ecash can be checked without them. Nothing is opened before the wallet was used once. */
        open suspend fun offlineMints(): List<String> =
            withContext(Dispatchers.IO) { if (CashuWallet.exists(context)) CashuWallet.offlineMints(context) else emptyList() }
        open suspend fun headroom(): Long = withContext(Dispatchers.IO) { CashuWallet.headroom(context) }
        /** Evidence that can be verified now: Android's needs a fresh revocation list. */
        open suspend fun formats(): List<String> = withContext(Dispatchers.IO) {
            listOfNotNull(
                CashuEvidence.ANDROID.takeIf { runCatching { CashuRevocations.load(context)!!.check(emptyList(), System.currentTimeMillis()) }.isSuccess },
                CashuEvidence.APPLE
            )
        }

        /** Evidence this device's own verifier accepts: nothing leaves the wallet on evidence a receiver would refuse. */
        private fun attest(k: ByteArray, secrets: List<String>): CashuEvidence {
            val evidence = CashuDeviceAttestor.evidence(CashuAttestationVerifier.paymentDigest(k, secrets))
            val now = System.currentTimeMillis()
            // The receiver's revocation list decides, not this one: use it whatever its age, and pay without it too.
            val revocations = CashuRevocations.load(context)?.copy(fetchedAt = now) ?: CashuRevocations(now, emptySet())
            CashuAttestationVerifier.verify(evidence, k, secrets, revocations, now, CashuTrust.policy(context))
            return evidence
        }

        /**
         * Ecash worth exactly [amount] from one of [mints] with this device's evidence, sealed to the
         * request key [k]. The proofs are gone from the wallet when this returns; a failure leaves them,
         * a [CashuAttestationException] when it is the evidence that could not be made.
         */
        open suspend fun seal(amount: Long, mints: List<String>, peer: String, request: String, k: ByteArray): CashuEnvelope.Sealed =
            withContext(Dispatchers.IO) {
                CashuWallet.send(context, amount, mints, peer) { mint, proofs ->
                    val sealed = try {
                        CashuEnvelope.seal(CashuPayload(request, mint, proofs, attest(k, proofs.map { it.secret })).encode(), k)
                    } catch (e: Exception) {
                        throw CashuAttestationException(e.message ?: "no device evidence")
                    }
                    // Checked before the delete: a payload the wire cannot carry would lose the ecash.
                    val message = CashuNearbyWire.encode(Message(Kind.TOKEN, request, key = sealed.E, payload = sealed.c))
                    if (sealed.c.length > 0xffff || message.size > MAX_MESSAGE) throw CashuWallet.WalletException("this payment is too large to send")
                    sealed
                }
            }

        /** The payment sealed to the request key of [secret] with the payer's key [from]. Null: it cannot be read. */
        open suspend fun unseal(payload: String, from: String?, secret: ByteArray): CashuPayload? = withContext(Dispatchers.IO) {
            runCatching { CashuPayload.decode(CashuEnvelope.open(payload, CashuDleq.unhex(from!!), secret)) }.getOrNull()
        }

        /** The request key of [secret], as the request carries it. */
        open suspend fun publicKey(secret: ByteArray): String = withContext(Dispatchers.IO) { CashuDleq.hex(CashuEnvelope.publicKey(secret)) }

        /** Keeps a payment that came with evidence if it is valid money; throws if it is not. [option]: what its request asked for. */
        open suspend fun accept(payload: CashuPayload, id: String, from: String, option: CashuAttOption, asked: List<String>): CashuWallet.Accepted =
            withContext(Dispatchers.IO) {
                if (payload.unit != "sat") throw CashuWallet.WalletException("malformed ecash")
                val secrets = payload.proofs.map { it.secret }
                val evidence = payload.att
                val accepted = evidence != null && runCatching {
                    if (evidence.f !in option.f) throw CashuAttestationException("evidence format was not asked for")
                    CashuAttestationVerifier.verify(evidence, CashuDleq.unhex(option.k), secrets, CashuRevocations.load(context), System.currentTimeMillis(), CashuTrust.policy(context))
                }.isSuccess
                CashuWallet.accept(context, payload.mint, payload.proofs, id, from, accepted, asked = asked)
            }
        open suspend fun fee(payload: CashuPayload): Long = withContext(Dispatchers.IO) { CashuWallet.settleFee(context, payload.mint, payload.proofs) }
        /** Swaps the ecash that waits for it at every mint in reach. */
        open suspend fun settle(): CashuWallet.Settled = withContext(Dispatchers.IO) {
            val nothing = CashuWallet.Settled(0, emptySet(), emptySet())
            if (!CashuWallet.exists(context)) return@withContext nothing
            runCatching { CashuWallet.settle(context) }.getOrElse { CashuWallet.Settled(0, emptySet(), emptySet(), it.toString()) }
        }
        /** Whether this device has a network, with or without Tor. */
        open fun online(): Flow<Boolean> = ArtiTorManager.getInstance().statusFlow.map { it.networkAvailable }.distinctUntilChanged()
        open fun forgetFailedProbes() = CashuWallet.forgetFailedProbes()
        open suspend fun waiting(): Boolean = withContext(Dispatchers.IO) {
            CashuWallet.exists(context) && runCatching { CashuWallet.waiting(context) }.getOrDefault(false)
        }
        /** Fetches the revocation list once it is a day old. False: it is, and could not be fetched. */
        open suspend fun renewRevocations(): Boolean = withContext(Dispatchers.IO) {
            !CashuWallet.exists(context) || CashuRevocations.load(context)?.isRecent(System.currentTimeMillis()) == true ||
                runCatching { CashuRevocations.refresh(context) }.isSuccess
        }
        /** Kept ecash the mint refused. */
        open suspend fun refused(): List<CashuWallet.Pending> = withContext(Dispatchers.IO) {
            if (CashuWallet.exists(context)) runCatching { CashuWallet.summary(context).doubleSpent }.getOrDefault(emptyList()) else emptyList()
        }
    }

    /** What [catchUp] settled, for a wallet screen that is open. */
    val settledLater = MutableSharedFlow<CashuWallet.Settled>(extraBufferCapacity = 4)
    private var online = true
    private var catchingUp: Job? = null

    /** Catches up at launch and whenever the network returns. Contacts nobody until the wallet has been used once. */
    init {
        CashuPreview.payments = this
        run {
            wallet.online().collect {
                online = it
                if (it) catchUp() else catchingUp?.cancel()
            }
        }
    }

    private fun debug(message: String) {
        if (BuildConfig.DEBUG) Log.i("CASHUDBG", message)
    }

    /** One step of the engine. A failure ends that step, never the app. */
    private fun run(block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debug("nearby error ${e.javaClass.simpleName}")
        }
    }

    /** Something the user did on the wallet screen. Nothing happens while a preview is shown. */
    private fun act(block: suspend () -> Unit) {
        if (CashuPreview.sheet.value == null) run(block)
    }

    /** Three times, 350 ms apart: one lost packet must not lose a receipt, a cancel or a stop. */
    private fun thrice(send: () -> Unit): Job = run { repeat(3) { send(); delay(350) } }

    /**
     * The peer repeats its `stopped`. A session dropped before the repeats pass makes the mesh answer
     * them with a recovery handshake, which collides with the peer's own reset.
     */
    private fun dropSessionAfterRepeats(peer: String) {
        val token = mesh().getNoiseSession(peer)?.sessionToken
        run {
            delay(1_050)
            if (mesh().getNoiseSession(peer)?.sessionToken.contentEquals(token)) mesh().resetNoiseSession(peer)
        }
    }

    /**
     * The wallet app makes a new session for each payment and never answers a handshake. bitchat revalidates
     * a session it kept when the peer returns, and while that runs the wallet's own handshake can go unanswered.
     */
    private fun forget(peer: String) {
        if (mesh().getPeerInfo(peer)?.capabilities?.contains(PeerCapabilities.CASHU_NEARBY) != true) dropSessionAfterRepeats(peer)
    }

    private fun send(peer: String, type: NoisePayloadType, message: Message) = mesh().sendCashu(peer, type, CashuNearbyWire.encode(message))

    private fun name(peer: String) = mesh().getPeerNicknames()[peer] ?: peer

    private fun random(bytes: Int) = ByteArray(bytes).also(SecureRandom()::nextBytes).hexEncodedString()

    private fun randomId() = random(8)

    private fun text(id: Int, vararg arguments: Any) = context.getString(id, *arguments)

    private suspend fun reachableMints(): List<String> = coroutineScope {
        wallet.mints().take(CashuWallet.MAX_REQUEST_MINTS).map { mint -> async { mint.takeIf { wallet.reachable(it) } } }.awaitAll().filterNotNull()
    }

    fun onMessage(peer: String, type: NoisePayloadType, body: ByteArray, session: AuthenticatedNoiseSession) {
        val kind = when (type) {
            NoisePayloadType.CASHU_OFFER -> Kind.OFFER
            NoisePayloadType.CASHU_TOKEN -> Kind.TOKEN
            NoisePayloadType.CASHU_RECEIPT -> Kind.RECEIPT
            NoisePayloadType.CASHU_SELECT -> Kind.SELECT
            NoisePayloadType.CASHU_VERIFY -> Kind.VERIFY
            else -> return
        }
        run {
            if (paying.value?.peer == peer) {
                heard?.cancel()
                heard = scope.launch { delay(10_000) }
            }
            val message = CashuNearbyWire.decode(kind, body) ?: return@run
            when (kind) {
                Kind.SELECT -> selected(peer, session, message)
                Kind.TOKEN -> token(peer, session, message)
                Kind.OFFER -> offered(peer, session, message)
                Kind.RECEIPT -> receipt(peer, session, message)
                else -> if (paying.value?.let { it.peer == peer && it.id == message.id } == true) checkAnswered(peer, message) else verify(peer, session, message)
            }
        }
    }

    // region Being paid

    /** What Receive › Nearby shows. */
    data class Asking(
        val id: String,
        val amount: Long?,
        val visible: Boolean = false,
        /** Why nobody sees the request: "mint" or "bluetooth". */
        val hidden: String? = null,
        /** The payer that selected the request, checks the emojis or pays. */
        val payer: String? = null,
        /** The emojis and their names while the payer checks them. */
        val emojis: List<Pair<String, String>>? = null,
        val matched: Boolean = false,
        val settling: Boolean = false,
        val failed: Boolean = false,
        /** Sats that arrived. The request is closed. */
        val received: Long? = null,
        /** No mint answers and the request asks for evidence: the most it takes. */
        val offline: Long? = null,
        /** With [offline]: this device has no current revocation list, so it cannot check evidence of Android phones. */
        val iphonesOnly: Boolean = false,
        /** How [received] is kept until the mint swaps it: "pending" (counted) or "uncounted". Null: swapped. */
        val kept: String? = null
    )

    /**
     * [key]: the Noise key a request made for `/pay` is bound to; null for the Nearby request.
     * [att], [attMints] and [secret]: set once the request went out with `att`: the option, the
     * mints it named and its key's secret. They stay when a mint answers again, for a payer on its way.
     */
    private class Open(val id: String, val amount: Long?, var mints: List<String>, var request: String, val key: ByteArray?,
                       var att: CashuAttOption? = null, var attMints: List<String> = emptyList(), var secret: ByteArray? = null)

    val asking = MutableStateFlow<Asking?>(null)
    private var open: Open? = null
    private var asker: Job? = null
    private val direct = LinkedHashMap<String, Open>()
    /** Per payer of the open request: the session its `SELECT` came over, the commitment it made there and our nonce for it. */
    private class Payer(val hash: ByteArray, val commit: String?, val nonce: String?)
    private val payers = HashMap<String, Payer>()
    /** The peer checking the emojis, the session it checks them on, and the one that matched. */
    private var checking: String? = null
    private var checkingOn: ByteArray? = null
    private var matched: String? = null
    private var idle: Job? = null
    /** Sessions whose check was stopped here: a `started` still on its way must not reopen it. */
    private val stopped = ArrayDeque<ByteArray>()
    /** Receipts by request id and token hash, so the same token gets the same answer. */
    private val receipts = LinkedHashMap<String, Message>()
    private var settling: String? = null
    /** Tokens being read right now, by the same key: a repeat waits for that answer. */
    private val reading = HashSet<String>()

    private fun request(id: String, amount: Long?, mints: List<String>, att: CashuAttOption? = null): String? {
        val noise = mesh().getStaticNoisePublicKey() ?: return null
        val signing = mesh().getSigningPublicKey() ?: return null
        return CashuNearbyWire.encodeRequest(
            CashuNearbyWire.Request(id, amount, "sat", true, mints, null, noise.hexEncodedString(), signing.hexEncodedString(), att)
        )
    }

    /**
     * What a request asks for while no mint answers: the mints whose ecash this device can check,
     * and the `att` option under [open]'s key. Null: it could not count a payment on evidence alone.
     */
    private suspend fun withoutMint(open: Open): Pair<List<String>, CashuAttOption>? {
        val mints = wallet.offlineMints()
        val formats = wallet.formats()
        val limit = if (mints.isEmpty() || formats.isEmpty()) 0 else wallet.headroom()
        if (limit <= 0) return null
        val secret = open.secret ?: CashuEnvelope.randomBytes(32).also { open.secret = it }
        open.attMints = mints
        return mints to CashuAttOption(open.att?.k ?: wallet.publicKey(secret), formats, limit).also { open.att = it }
    }

    private fun cancel(id: String) = thrice { mesh().broadcastCashu(true, CashuNearbyWire.encode(Message(Kind.CANCEL, id))) }

    /** Asks to be paid [amount] (null: any amount) for as long as Receive › Nearby is open. The same amount again keeps the request. */
    fun ask(amount: Long?) = act {
        if (asking.value?.let { it.id == open?.id && it.amount == amount && it.received == null } == true) return@act
        close()
        val id = randomId()
        val request = Open(id, amount, emptyList(), "", null)
        open = request
        asking.value = Asking(id, amount)
        asker = run {
            while (true) {
                // Asked again on every round, so visibility follows the network. The wallet reuses an answer for 10 s.
                val answering = if (bluetoothOn()) reachableMints() else emptyList()
                val offline = if (bluetoothOn() && answering.isEmpty()) withoutMint(request) else null
                val mints = offline?.first ?: answering
                val limit = offline?.second?.mx
                val iphonesOnly = offline != null && CashuEvidence.ANDROID !in offline.second.f
                val encoded = request(id, amount, mints, offline?.second)
                val hidden = if (!bluetoothOn()) "bluetooth" else if (mints.isEmpty() || encoded == null) "mint" else null
                val was = asking.value ?: break
                if (hidden == null) {
                    request.mints = mints
                    request.request = encoded!!
                    if (!was.visible || (was.offline == null) != (limit == null) || was.iphonesOnly != iphonesOnly) {
                        debug("nearby visible id=$id amount=${amount ?: "any"}" + (limit?.let { " offline=$it" } ?: "") + if (iphonesOnly) " iphones only" else "")
                    }
                    mesh().broadcastCashu(false, CashuNearbyWire.encode(Message(Kind.REQUEST, id, encoded)))
                } else if (was.visible || was.hidden != hidden) {
                    if (was.visible) cancel(id)
                    debug("nearby hidden reason=$hidden")
                }
                asking.update { it?.copy(visible = hidden == null, hidden = hidden, offline = limit.takeIf { hidden == null }, iphonesOnly = iphonesOnly && hidden == null) }
                delay(3_500)
            }
        }
    }

    fun stopAsking() = act { close() }

    private fun close() {
        val was = asking.value ?: return
        asker?.cancel()
        endCheck()
        matched = null
        if (was.visible) cancel(was.id)
        open = null
        payers.clear()
        asking.value = null
        debug("nearby hidden reason=closed")
    }

    /** A payer that connected or matched and went away without a word: back to waiting. A token that still comes is taken. */
    private fun awaitPayer() {
        idle?.cancel()
        idle = run {
            delay(60_000)
            matched = null
            asking.update { if (it != null && !it.settling && it.emojis == null) it.copy(payer = null, matched = false) else it }
        }
    }

    private fun endCheck() {
        idle?.cancel()
        checking = null
        checkingOn = null
    }

    private suspend fun selected(peer: String, session: AuthenticatedNoiseSession, message: Message) {
        debug("nearby select from=$peer direct=${message.direct}")
        val request = if (message.direct) directRequest(message.id, session.remoteStaticKey)
        else open?.takeIf { it.id == message.id && asking.value?.visible == true }
        if (request == null) return answer(peer, Message(Kind.RECEIPT, message.id, status = CashuNearbyWire.REJECTED, reason = CashuNearbyWire.NOT_OPEN))
        var ours: String? = null
        if (!message.direct) {
            val hash = session.sessionToken
            if (payers[peer]?.hash?.contentEquals(hash) != true) {
                // shortcut: past 8 payers all are forgotten at once and select again, evict one by one if a crowd is ever seen.
                if (payers.size >= 8) payers.clear()
                payers[peer] = Payer(hash, message.sas, message.sas?.let { random(32) })
            }
            // A session takes one commitment: the payer cannot swap it after it has seen our nonce.
            ours = (payers[peer]?.takeIf { it.commit == message.sas } ?: return).nonce
        }
        send(peer, NoisePayloadType.CASHU_OFFER, Message(Kind.OFFER, request.id, request.request, sas = ours))
        if (!message.direct && asking.value?.let { it.payer == null && !it.settling } == true) {
            asking.update { it?.copy(payer = name(peer)) }
            awaitPayer()
        }
    }

    /**
     * The request `/pay` asks for: bound to the key that asked, dropped after 120 s, at most 64 open. A
     * peer has at most 4 and pushes out only its own: the ecash of another payer may be on its way to one.
     */
    private suspend fun directRequest(id: String, key: ByteArray): Open? {
        // The payer asks again while it waits: the same request, and only for the key that asked first.
        direct[id]?.let { known -> return known.takeIf { it.key.contentEquals(key) } }
        if (open?.id == id) return null
        val request = Open(id, null, reachableMints(), "", key)
        val offline = if (request.mints.isEmpty()) withoutMint(request) else null
        direct[id]?.let { known -> return known.takeIf { it.key.contentEquals(key) } }
        if (offline != null) request.mints = offline.first
        if (request.mints.isEmpty()) return null
        request.request = request(id, null, request.mints, offline?.second) ?: return null
        val own = direct.filterValues { it.key.contentEquals(key) }.keys
        if (own.size >= 4) direct.remove(own.first()) else if (direct.size >= 64) return null
        direct[id] = request
        run { delay(120_000); direct.remove(id, request) }
        return request
    }

    private fun verify(peer: String, session: AuthenticatedNoiseSession, message: Message) {
        val state = asking.value ?: return
        if (open?.id != message.id || state.settling) return
        when (message.status) {
            CashuNearbyWire.STARTED -> {
                val hash = session.sessionToken
                if (stopped.any { it.contentEquals(hash) }) return
                // One payer at a time; a late `started` from the payer that just matched changes nothing.
                if (checking != peer && (checking != null || matched == peer)) return
                // Only for the nonce the payer committed to on this session before it saw ours. Both values are public by now.
                val known = payers[peer]?.takeIf { it.hash.contentEquals(hash) }
                val theirs = message.sas
                if (known?.nonce == null || theirs == null || CashuNearbyWire.commitment(hash, message.id, theirs) != known.commit) return
                val emojis = CashuNearbyWire.emojis(hash, message.id, theirs, known.nonce)
                if (checking == null) debug("nearby verify started from=$peer")
                if (state.emojis != emojis) debug("nearby emojis ${emojis.joinToString(",") { it.second }} role=receiver")
                checking = peer
                checkingOn = hash
                matched = null
                asking.value = state.copy(payer = name(peer), emojis = emojis, matched = false, failed = false)
                idle?.cancel()
                idle = run {
                    delay(10_000)
                    checking = null
                    checkingOn = null
                    asking.update { it?.copy(payer = null, emojis = null) }
                }
            }
            CashuNearbyWire.MATCHED -> if (checking == peer) {
                debug("nearby verify matched from=$peer")
                endCheck()
                matched = peer
                asking.value = state.copy(emojis = null, matched = true)
                awaitPayer()
            }
            // Also from the payer that matched and then left the amount step.
            else -> if (checking == peer || matched == peer) {
                debug("nearby verify stopped from=$peer")
                endCheck()
                matched = null
                dropSessionAfterRepeats(peer)
                asking.value = state.copy(payer = null, emojis = null, matched = false)
            }
        }
    }

    /** The user says the emojis differ: tell the payer and drop the session, so the next try shows new ones. */
    fun mismatch() = act {
        val peer = checking ?: return@act
        val id = open?.id ?: return@act
        checkingOn?.let { stopped.addLast(it); if (stopped.size > 16) stopped.removeFirst() }
        endCheck()
        asking.update { it?.copy(payer = null, emojis = null) }
        thrice { send(peer, NoisePayloadType.CASHU_VERIFY, Message(Kind.VERIFY, id, status = CashuNearbyWire.STOPPED)) }.join()
        mesh().resetNoiseSession(peer)
    }

    private fun answer(peer: String, receipt: Message) {
        val state = when (receipt.status) {
            CashuNearbyWire.ACCEPTED -> "accepted"
            CashuNearbyWire.PENDING -> "pending"
            CashuNearbyWire.UNCONFIRMED -> "uncounted"
            else -> "rejected:%02d".format(receipt.reason ?: 0)
        }
        debug("nearby receipt $state id=${receipt.id} to=$peer")
        thrice { send(peer, NoisePayloadType.CASHU_RECEIPT, receipt) }
        forget(peer)
    }

    private suspend fun token(peer: String, session: AuthenticatedNoiseSession, message: Message) {
        fun rejected(reason: Int) = Message(Kind.RECEIPT, message.id, status = CashuNearbyWire.REJECTED, reason = reason)
        val token = message.text ?: message.payload ?: return
        val hash = CashuNearbyWire.sha256Hex(token)
        val key = message.id + " " + hash
        receipts[key]?.let { return answer(peer, it) }
        if (settling == key) return
        val request = open?.takeIf { it.id == message.id }
            ?: direct[message.id]?.takeIf { it.key.contentEquals(session.remoteStaticKey) }
            ?: return answer(peer, rejected(CashuNearbyWire.NOT_OPEN))
        if (!reading.add(key)) return
        // Evidence is read only for a request that asked for it, with that request's key.
        val (payload, info) = try {
            if (message.text == null) request.secret?.let { wallet.unseal(token, message.key, it) } to null else null to wallet.read(token)
        } finally { reading.remove(key) }
        if (payload == null && info == null) return answer(peer, rejected(CashuNearbyWire.UNREADABLE))
        // Closed or paid while the token was read.
        if (request !== open && request !== direct[message.id]) return answer(peer, rejected(CashuNearbyWire.NOT_OPEN))
        if (settling != null) return answer(peer, rejected(CashuNearbyWire.BUSY))
        settling = key
        val nearby = request.key == null
        val name = name(peer)
        if (nearby) {
            // A token counts as `matched`.
            endCheck()
            asking.update { if (it?.id == message.id) it.copy(payer = name, emojis = null, matched = true, settling = true, failed = false) else it }
        }
        val receipt = if (info != null) {
            val meets = info.sat && info.mint in request.mints && info.amount >= (request.amount ?: 1)
            val swapped = if (meets) runCatching { wallet.receive(token, name) }.getOrNull() else null
            if (swapped != null) Message(Kind.RECEIPT, message.id, status = CashuNearbyWire.ACCEPTED, amount = swapped)
            else rejected(if (meets) CashuNearbyWire.NOT_CLAIMED else CashuNearbyWire.TERMS)
        } else keep(payload!!, hash.take(32), name, request, message.id)
        receipts[key] = receipt
        if (receipts.size > 32) receipts.remove(receipts.keys.first())
        settling = null
        answer(peer, receipt)
        val received = receipt.amount
        val kept = when (receipt.status) {
            CashuNearbyWire.PENDING -> "pending"
            CashuNearbyWire.UNCONFIRMED -> "uncounted"
            else -> null
        }
        if (kept != null) catchUp()
        if (received != null) debug("nearby received $received from=$name id=${message.id}" + (kept?.let { " state=$it" } ?: ""))
        when {
            !nearby -> if (received != null) {
                direct.remove(message.id)
                notify((if (kept != "uncounted") "✓ " else "") + text(arrived(kept), CashuWallet.sats(received), name))
            }
            received == null -> asking.update { if (it?.id == message.id) it.copy(payer = null, matched = false, settling = false, failed = true) else it }
            else -> {
                // Paid: the request is closed and cancelled. Not one that was opened while the mint swapped.
                if (open === request) {
                    asker?.cancel()
                    matched = null
                    open = null
                    payers.clear()
                }
                cancel(message.id)
                if (asking.value?.id == message.id) asking.update { it?.copy(visible = false, settling = false, received = received, kept = kept) }
                else notify((if (kept != "uncounted") "✓ " else "") + text(arrived(kept), CashuWallet.sats(received), name))
            }
        }
    }

    /**
     * A payment with evidence: valid money is kept whatever its evidence says (the payer has
     * deleted it), then swapped if a mint answers after all. [id] names it in the wallet.
     */
    private suspend fun keep(payload: CashuPayload, id: String, from: String, request: Open, requestId: String): Message {
        fun receipt(status: Int, amount: Long? = null, reason: Int? = null) = Message(Kind.RECEIPT, requestId, status = status, amount = amount, reason = reason)
        // Not valid money: another mint, no mint signature, ecash that was received before.
        val accepted = runCatching { wallet.accept(payload, id, from, request.att!!, request.attMints) }.getOrNull()
            ?: return receipt(CashuNearbyWire.REJECTED, reason = CashuNearbyWire.TERMS)
        // The swap gets 5 s of the payer's 15; past that it goes on and the payment stays as it was kept.
        val swap = scope.async { settleNow() }
        val settled = if (wallet.reachable(CashuWallet.canonical(payload.mint))) withTimeoutOrNull(5_000) { swap.await() } else null
        return when {
            settled?.ids?.contains(id) == true ->
                receipt(CashuNearbyWire.ACCEPTED, maxOf(1, accepted.amount - runCatching { wallet.fee(payload) }.getOrDefault(0)))
            settled?.refused?.contains(id) == true -> receipt(CashuNearbyWire.REJECTED, reason = CashuNearbyWire.NOT_CLAIMED)
            else -> receipt(if (accepted.attested) CashuNearbyWire.PENDING else CashuNearbyWire.UNCONFIRMED, accepted.amount)
        }
    }

    /** Swaps pending ecash at every mint in reach; silent when offline. */
    private suspend fun settleNow(): CashuWallet.Settled {
        val settled = wallet.settle()
        debug("settle result ${settled.amount}" + (settled.problem?.let { " problem=$it" } ?: ""))
        return settled
    }

    /**
     * Settles the ecash that waits and renews the revocation list, again after growing pauses while
     * either is left to do: a network that just returned often fails the first tries, through Tor
     * above all. It ends after the last pause; the next launch, sync, payment or network starts over.
     */
    private fun catchUp() {
        catchingUp?.cancel()
        if (!online) return
        catchingUp = run {
            for (pause in CATCH_UP_PAUSES) {
                delay(pause)
                // On its own: a new network cancels the pauses, never a swap under way.
                val done = scope.async {
                    wallet.forgetFailedProbes()
                    val settled = settleNow()
                    if (settled.amount > 0 || settled.refused.isNotEmpty()) settledLater.tryEmit(settled)
                    wallet.renewRevocations() && !wallet.waiting()
                }
                if (done.await()) break
            }
        }
    }

    // endregion

    // region Paying

    /** A payment request seen nearby. [offline]: it asks for evidence, its receiver has no internet. */
    data class Offer(val id: String, val peer: String, val name: String, val amount: Long?, val mints: Int, val offline: Boolean = false)

    enum class Step { CONNECTING, CHECK, AMOUNT, SENDING, DONE }

    /** How a payment ended: [result], [amount] and [takenBack] as the debug script prints them, [words] for the user. */
    data class Outcome(val result: String, val amount: Long, val takenBack: String, val words: String) {
        /** The money reached the receiver for good: the wallet shows these with a checkmark. */
        val good: Boolean get() = result == "paid" || result == "pending"
    }

    /** The payment under way, or the last one once it is [Step.DONE]. */
    data class Paying(
        val id: String, val peer: String, val name: String,
        /** What the request asks for; null: the payer enters it. */
        val amount: Long?,
        /** Started by `/pay`: no list, no emoji check. */
        val direct: Boolean,
        val step: Step = Step.CONNECTING,
        val emojis: List<Pair<String, String>> = emptyList(),
        val outcome: Outcome? = null
    )

    val offers = MutableStateFlow<List<Offer>>(emptyList())
    val paying = MutableStateFlow<Paying?>(null)
    private val expiry = HashMap<String, Job>()
    private var payment: Job? = null
    /** Of the payment under way: the mint it pays from, the Noise key its offer came on, and the answer to its token. */
    private var mint: String? = null
    private var offerKey: ByteArray? = null
    private var answered: CompletableDeferred<Message>? = null
    /** The request the receiver confirmed over the Noise session. */
    private var agreed: CashuNearbyWire.Request? = null
    /** The session the `SELECT` went over and the nonce committed to there. */
    private var selectedOn: ByteArray? = null
    private var nonce: String? = null
    /** The receiver answered over that session; for an emoji check with its nonce. */
    private var reached = false
    private var theirNonce: String? = null
    /** Active for 10 s after the receiver's last message. */
    private var heard: Job? = null
    /** Its request asked for evidence: the option, the mints it named, and whether the ecash has left with it. */
    private var att: CashuAttOption? = null
    private var attMints: List<String> = emptyList()
    private var sealed = false

    /** Ecash that left, what it pays and the Noise key that may answer it. [token]: null for ecash with evidence, which cannot be taken back. */
    private class Sent(val p: Paying, val amount: Long, val token: String?, val mint: String, val key: ByteArray?)
    /** Tokens without a receipt, by request id. They outlive the payment on screen: a late receipt still settles them. */
    private val unsettled = LinkedHashMap<String, Sent>()

    fun onBroadcast(peer: String, cancel: Boolean, payload: ByteArray) {
        val message = CashuNearbyWire.decode(if (cancel) Kind.CANCEL else Kind.REQUEST, payload) ?: return
        run {
            if (cancel) {
                if (offers.value.any { it.id == message.id && it.peer == peer }) drop(message.id)
                // The request being paid closed before the token left: stop here, nothing is made.
                paying.value?.takeIf { it.id == message.id && it.peer == peer && it.outcome == null && (it.step != Step.SENDING || askingAgain(it)) }?.let { p ->
                    payment?.cancel()
                    finish(p, Outcome("rejected:01", p.amount ?: 0, "false", text(R.string.wallet_nearby_no_connection, p.name)))
                }
                return@run
            }
            val request = message.text?.let(CashuNearbyWire::decodeRequest)?.takeIf { bound(it, message.id, peer, null) } ?: return@run
            if (message.expires?.let { it < System.currentTimeMillis() / 1000 } == true) return@run
            val offer = Offer(message.id, peer, name(peer), request.amount, request.mints.size, request.att != null)
            if (offers.value.none { it.id == message.id }) debug("nearby request seen id=${message.id} from=${offer.name}")
            // One request per peer: a new one replaces the one before.
            offers.value.filter { it.peer == peer && it.id != message.id }.forEach { drop(it.id) }
            offers.update { list -> if (list.any { it.id == offer.id }) list.map { if (it.id == offer.id) offer else it } else list + offer }
            expiry[offer.id]?.cancel()
            expiry[offer.id] = run { delay(25_000); drop(offer.id) }
        }
    }

    fun onPeers(peers: List<String>) {
        run { offers.value.filter { it.peer !in peers }.forEach { drop(it.id) } }
    }

    private fun drop(id: String) {
        expiry.remove(id)?.cancel()
        offers.update { list -> list.filter { it.id != id } }
    }

    /**
     * Whether [request] is [peer]'s own: it carries [id], the Noise key [peer] announced (for an
     * offer also the key of the session it came on) and, when it names one, the peer's announce key.
     */
    private fun bound(request: CashuNearbyWire.Request, id: String, peer: String, sessionKey: ByteArray?): Boolean {
        val info = mesh().getPeerInfo(peer) ?: return false
        val noise = info.noisePublicKey?.hexEncodedString() ?: return false
        return request.id == id && request.noiseKey == noise &&
            (sessionKey == null || sessionKey.hexEncodedString() == noise) &&
            (request.signingKey == null || request.signingKey == info.signingPublicKey?.hexEncodedString()) &&
            (request.unit == null || request.unit == "sat")
    }

    /** Pays the request [id] from the nearby list. */
    fun select(id: String) = act {
        val offer = offers.value.firstOrNull { it.id == id } ?: return@act
        if (id in unsettled) {
            // Paid once already, without an answer: a second token could pay twice, and one receipt would settle the other.
            if (paying.value?.let { it.step != Step.DONE } == true) return@act
            paying.value = null
            yield()
            paying.value = Paying(offer.id, offer.peer, offer.name, offer.amount, direct = false, step = Step.DONE,
                outcome = Outcome("refused:unconfirmed", offer.amount ?: 0, "false", text(if (unsettled[id]?.token == null) R.string.wallet_nearby_offline_still_unconfirmed else R.string.wallet_nearby_still_unconfirmed, offer.name)))
            return@act
        }
        begin(Paying(offer.id, offer.peer, offer.name, offer.amount, direct = false))
    }

    /** The user took [token] back: its request can be paid again. */
    fun takenBack(token: String) { run { unsettled.values.removeAll { it.token == token.trim() } } }

    /**
     * `/pay <sats>` in a private chat. A peer that does not speak nearby payments gets a bearer
     * token instead, which [asToken] sends as a chat message.
     */
    fun pay(amount: Long, peer: String, asToken: (String) -> Unit) {
        run {
            val service = mesh()
            val info = service.getPeerInfo(peer)
            val name = name(peer)
            when {
                amount <= 0 -> notify("enter an amount")
                info != null && service.getNoiseSession(peer) != null && info.capabilities?.contains(PeerCapabilities.CASHU_NEARBY) == true ->
                    if (begin(Paying(randomId(), peer, name, amount, direct = true))) notify(text(R.string.wallet_nearby_paying_amount, CashuWallet.sats(amount), name))
                    else notify("another payment is under way")
                // What the peer speaks is known once the session stands.
                info != null && !service.hasEstablishedSession(peer) -> {
                    service.initiateNoiseHandshake(peer)
                    notify("no secure session with this peer yet — try again in a moment")
                }
                else -> try {
                    asToken(wallet.create(amount, wallet.balances().maxByOrNull { it.value }?.key ?: wallet.mints().firstOrNull() ?: error("add a mint first"), name))
                } catch (e: Exception) {
                    notify("wallet error: ${e.message}")
                }
            }
        }
    }

    private fun begin(p: Paying): Boolean {
        if (paying.value?.let { it.step != Step.DONE } == true) return false
        mint = null
        offerKey = null
        answered = null
        agreed = null
        selectedOn = null
        heard?.cancel()
        att = null
        sealed = false
        paying.value = p
        payment = run {
            // Choosing a receiver runs a new handshake: a session takes one commitment, and the wallet app
            // checks emojis only on a young one. `/pay` in a private chat has no check and keeps its session.
            if (!reach(p, fresh = !p.direct)) finish(p, Outcome("failed:no connection", p.amount ?: 0, "false", text(R.string.wallet_nearby_no_connection, p.name)))
        }
        return true
    }

    /**
     * Sends the `SELECT` over the session with the receiver as it is now. A commitment is bound to
     * one handshake, so a new session gets a new nonce and waits for a new offer.
     */
    private fun select(p: Paying) {
        val hash = mesh().getNoiseSession(p.peer)?.sessionToken ?: return
        if (!hash.contentEquals(selectedOn)) {
            selectedOn = hash
            nonce = random(32)
            theirNonce = null
            reached = false
            if (paying.value?.emojis?.isNotEmpty() == true) paying.update { it?.copy(emojis = emptyList()) }
        }
        val commit = if (p.direct) null else CashuNearbyWire.commitment(hash, p.id, nonce!!)
        send(p.peer, NoisePayloadType.CASHU_SELECT, Message(Kind.SELECT, p.id, direct = p.direct, sas = commit))
    }

    /**
     * Asks the receiver for its request until the offer comes back over the same session: up to
     * 12 s, every 2 s again, every second time over a new handshake ([fresh]: the first time too).
     */
    private suspend fun reach(p: Paying, fresh: Boolean): Boolean {
        reached = false
        for (elapsed in 0 until 12_000 step 250) {
            if (elapsed % 2_000 == 0) {
                // Every second round starts over: the mesh does not resend a handshake that lost a frame,
                // and a session the receiver dropped never answers.
                if (if (elapsed == 0) fresh else elapsed % 4_000 == 0) mesh().resetNoiseSession(p.peer)
                if (mesh().getNoiseSession(p.peer) == null) mesh().startNoiseSession(p.peer)
                select(p)
            } else if (mesh().getNoiseSession(p.peer)?.sessionToken?.contentEquals(selectedOn) == false) {
                // The first `SELECT` of a session goes out as soon as its handshake is through.
                select(p)
            }
            delay(250)
            if (reached) return true
        }
        return false
    }

    /** A receiver that went quiet is asked again before the token is made: the payment can still be called off. */
    private fun askingAgain(p: Paying) = p.step == Step.SENDING && !reached

    private fun finish(p: Paying, outcome: Outcome) {
        debug("nearby pay result=${outcome.result} amount=${outcome.amount} takenBack=${outcome.takenBack}")
        // A late receipt can settle a payment that is not on screen any more: the chat says so instead.
        val shown = paying.value?.id == p.id
        if (shown) paying.value = p.copy(step = Step.DONE, emojis = emptyList(), outcome = outcome)
        if (p.direct || !shown) notify((if (outcome.good) "✓ " else "") + outcome.words)
        // A late receipt still needs the session.
        else if (outcome.result != "unconfirmed") forget(p.peer)
    }

    private suspend fun offered(peer: String, session: AuthenticatedNoiseSession, message: Message) {
        val p = paying.value?.takeIf { it.outcome == null && it.peer == peer && it.id == message.id } ?: return
        val request = message.text?.let(CashuNearbyWire::decodeRequest)?.takeIf { bound(it, p.id, peer, session.remoteStaticKey) } ?: return
        if (p.direct && request.amount != null && request.amount != p.amount) return
        // The answer to the `SELECT` of this session. An emoji check needs the receiver's nonce, and it stays the same.
        if (!session.sessionToken.contentEquals(selectedOn) || (!p.direct && message.sas == null) || (theirNonce != null && theirNonce != message.sas)) return
        // A repeat says the receiver is still there: it cannot change what was confirmed.
        if (agreed != null && agreed != request) return
        theirNonce = message.sas
        reached = true
        if (agreed != null) return
        agreed = request
        debug("nearby offer id=${p.id} from=${p.name} amount=${request.amount ?: "any"} mints=${request.mints.size}" +
            (request.att?.let { " offline=${it.mx ?: "any"}" } ?: ""))
        payment?.cancel()
        // The receiver has no internet: what cannot be paid is refused here, before anything is debited.
        request.att?.let { option -> refusal(p, option, if (p.direct) p.amount else request.amount)?.let { return finish(p, it) } }
        att = request.att
        attMints = request.mints
        // From a mint the request lists, the one that holds the most; a request without mints takes any.
        val accepted = request.mints.map(CashuWallet::canonical)
        val balances = runCatching { wallet.balances() }.getOrDefault(emptyMap())
        if (paying.value !== p) return
        mint = balances.filterKeys { accepted.isEmpty() || it in accepted }.maxByOrNull { it.value }?.key
            ?: return finish(p, Outcome("failed:no common mint", p.amount ?: 0, "false",
                text(R.string.wallet_nearby_no_common_mint, p.name, accepted.joinToString(", ") { android.net.Uri.parse(it).host ?: it })))
        offerKey = session.remoteStaticKey
        if (p.direct) return deliver(p, p.amount ?: return)
        // The request the payer agreed to is the one that came over the session, not the broadcast.
        val checked = p.copy(amount = request.amount, step = Step.CHECK)
        paying.value = checked
        payment = run {
            while (true) {
                val hash = mesh().getNoiseSession(peer)?.sessionToken
                val mine = nonce
                val theirs = theirNonce
                if (!reached || hash == null || !hash.contentEquals(selectedOn) || mine == null || theirs == null) {
                    // The emojis are one session's. A new handshake while checking asks again, and they come with its offer.
                    if (hash == null) mesh().startNoiseSession(peer)
                    select(checked)
                } else {
                    if (paying.value?.emojis?.isEmpty() == true) {
                        val emojis = CashuNearbyWire.emojis(hash, p.id, mine, theirs)
                        debug("nearby emojis ${emojis.joinToString(",") { it.second }} role=payer")
                        paying.value = checked.copy(emojis = emojis)
                    }
                    send(peer, NoisePayloadType.CASHU_VERIFY, Message(Kind.VERIFY, p.id, status = CashuNearbyWire.STARTED, sas = mine))
                }
                delay(2_000)
            }
        }
    }

    /** The payer confirms that both devices show the same emojis. */
    fun confirm() = act {
        val p = paying.value?.takeIf { it.step == Step.CHECK && it.emojis.isNotEmpty() } ?: return@act
        payment?.cancel()
        thrice { send(p.peer, NoisePayloadType.CASHU_VERIFY, Message(Kind.VERIFY, p.id, status = CashuNearbyWire.MATCHED)) }
        paying.value = p.copy(step = Step.AMOUNT)
    }

    /** The payer says the emojis differ. After it both sides drop the session, so the next try shows new ones. */
    fun stop() = act {
        val p = paying.value?.takeIf { it.step == Step.CHECK } ?: return@act
        payment?.cancel()
        finish(p, Outcome("stopped:me", 0, "false", text(R.string.wallet_nearby_stopped_me)))
        thrice { send(p.peer, NoisePayloadType.CASHU_VERIFY, Message(Kind.VERIFY, p.id, status = CashuNearbyWire.STOPPED)) }.join()
        mesh().resetNoiseSession(p.peer)
    }

    /** The receiver's word on the check. Once the token left, a `stopped` changes nothing. */
    private fun checkAnswered(peer: String, message: Message) {
        val p = paying.value?.takeIf { it.step == Step.CHECK || it.step == Step.AMOUNT || askingAgain(it) } ?: return
        if (message.status != CashuNearbyWire.STOPPED) return
        debug("nearby verify stopped from=$peer")
        payment?.cancel()
        dropSessionAfterRepeats(peer)
        finish(p, Outcome("stopped:them", 0, "false", text(R.string.wallet_nearby_stopped_them)))
    }

    /** The Send sheet closed. A payment whose token is being made or has left runs on. */
    fun leave() = act {
        val p = paying.value ?: return@act
        when {
            p.step == Step.CHECK -> stop()
            p.step == Step.CONNECTING || p.step == Step.AMOUNT || askingAgain(p) -> {
                payment?.cancel()
                paying.value = null
            }
        }
    }

    /** Pays after the check; [amount] counts when the request names none. */
    fun send(amount: Long) = act {
        val p = paying.value?.takeIf { it.step == Step.AMOUNT } ?: return@act
        deliver(p, p.amount ?: amount)
    }

    /** Why a request from a receiver without internet cannot be paid. Nothing has left the wallet. */
    private fun refusal(p: Paying, option: CashuAttOption, amount: Long?): Outcome? {
        val limit = minOf(option.mx ?: CashuWallet.MAX_OFFLINE_AMOUNT, CashuWallet.MAX_OFFLINE_AMOUNT)
        val (result, words) = when {
            // Evidence says this device cannot recreate what it sends. Under the recovery phrase it could.
            !wallet.offlineSending() -> "refused:optin" to text(R.string.wallet_nearby_offline_off, p.name)
            option.exp != null && System.currentTimeMillis() / 1000 >= option.exp -> "failed:expired" to "the receiver's request expired — try again"
            // Not this device's fault: the receiver has no current revocation list.
            CashuEvidence.ANDROID !in option.f -> "refused:receiver" to text(R.string.wallet_nearby_offline_receiver, p.name)
            amount != null && amount > limit -> "refused:limit" to text(R.string.wallet_nearby_offline_limit, p.name, CashuWallet.sats(limit))
            else -> return null
        }
        return Outcome(result, amount ?: 0, "false", words)
    }

    private fun deliver(p: Paying, amount: Long) {
        val from = mint ?: return
        val option = att
        val sending = p.copy(amount = amount, step = Step.SENDING)
        paying.value = sending
        payment = run {
            option?.let { refusal(sending, it, amount) }?.let { return@run finish(sending, it) }
            val unreachable = Outcome("failed:no connection", amount, "false", text(R.string.wallet_nearby_no_connection, p.name))
            // A receiver that went quiet may have dropped the session, and a token sent into that is lost: ask again first.
            if (heard?.isActive != true && !reach(sending, fresh = false)) return@run finish(sending, unreachable)
            // The ecash goes to the key that was checked, over the session that holds it.
            if (mesh().getNoiseSession(p.peer)?.remoteStaticKey?.contentEquals(offerKey) != true) return@run finish(sending, unreachable)
            val made = try {
                if (option == null) Message(Kind.TOKEN, p.id, wallet.create(amount, from, p.name))
                // Select, attest, seal, delete: when this returns the ecash is gone from the wallet and only in the message.
                else wallet.seal(amount, attMints, p.name, p.id, CashuDleq.unhex(option.k)).let { Message(Kind.TOKEN, p.id, key = it.E, payload = it.c) }
            } catch (e: CashuAttestationException) {
                return@run finish(sending, Outcome("refused:evidence", amount, "false", text(R.string.wallet_nearby_offline_evidence, p.name)))
            } catch (e: Exception) {
                val why = e.message ?: "wallet error"
                return@run finish(sending, Outcome("failed:$why", amount, "false", why))
            }
            sealed = option != null
            val left = Sent(sending, amount, made.text, from, offerKey)
            val answer = CompletableDeferred<Message>().also { answered = it }
            // 15 s for the receipt, the token again every 3.5 s: the receiver answers the same token the same way.
            // Evidence is repeated from memory only: nothing is written down and nothing is taken back.
            val resend = scope.launch {
                while (true) {
                    send(p.peer, NoisePayloadType.CASHU_TOKEN, made)
                    delay(3_500)
                }
            }
            val receipt = try { withTimeoutOrNull(15_000) { answer.await() } } finally { resend.cancel() }
            if (receipt != null) return@run settle(left, receipt)
            unsettled[p.id] = left
            if (unsettled.size > 32) unsettled.remove(unsettled.keys.first())
            finish(sending, Outcome("unconfirmed", amount, "false", text(R.string.wallet_nearby_unconfirmed, CashuWallet.sats(amount), p.name)))
        }
    }

    private suspend fun receipt(peer: String, session: AuthenticatedNoiseSession, message: Message) {
        // A receipt that took longer than 15 s still settles the payment.
        unsettled[message.id]?.takeIf { it.p.peer == peer && it.key.contentEquals(session.remoteStaticKey) }?.let {
            if (it.token == null && message.reason == CashuNearbyWire.BUSY) return
            unsettled.remove(message.id)
            return settle(it, message)
        }
        val p = paying.value?.takeIf { it.peer == peer && it.id == message.id } ?: return
        if (offerKey?.contentEquals(session.remoteStaticKey) == false) return
        when {
            // Refused before anything was sent: the request is closed, or was never this peer's.
            p.step == Step.CONNECTING || askingAgain(p) -> if (message.status == CashuNearbyWire.REJECTED) {
                payment?.cancel()
                finish(p, Outcome("rejected:%02d".format(message.reason ?: 0), p.amount ?: 0, "false", text(R.string.wallet_nearby_no_connection, p.name)))
            }
            // Evidence cannot be taken back: a busy receiver is not an answer, the repeats may still get through.
            p.step == Step.SENDING -> if (!(sealed && message.reason == CashuNearbyWire.BUSY)) answered?.complete(message)
        }
    }

    private suspend fun settle(sent: Sent, receipt: Message) {
        val p = sent.p
        val amount = sent.amount
        if (sent.token == null) {
            val (result, words) = when (receipt.status) {
                CashuNearbyWire.ACCEPTED -> "paid" to R.string.wallet_nearby_paid
                CashuNearbyWire.PENDING -> "pending" to R.string.wallet_nearby_paid_pending
                CashuNearbyWire.UNCONFIRMED -> "uncounted" to R.string.wallet_nearby_paid_uncounted
                else -> return finish(p, Outcome("rejected:%02d".format(receipt.reason ?: 0), amount, "false", text(R.string.wallet_nearby_offline_refused, p.name)))
            }
            return finish(p, Outcome(result, amount, "false", text(words, CashuWallet.sats(amount), p.name)))
        }
        if (receipt.status == CashuNearbyWire.ACCEPTED) {
            runCatching { wallet.sent(sent.token, sent.mint) }
            return finish(p, Outcome("paid", amount, "false", text(R.string.wallet_nearby_paid, CashuWallet.sats(amount), p.name)))
        }
        val result = "rejected:%02d".format(receipt.reason ?: 0)
        // The receiver may still hold the token: swap it back as soon as the mint answers.
        if (runCatching { wallet.receive(sent.token, null) }.isSuccess) {
            val words = if (receipt.reason == CashuNearbyWire.NOT_CLAIMED) R.string.wallet_nearby_not_claimed else R.string.wallet_nearby_returned
            finish(p, Outcome(result, amount, "true", text(words, p.name)))
        } else {
            wallet.owe(sent.token, sent.mint)
            finish(p, Outcome(result, amount, "later", text(R.string.wallet_nearby_returns_later, p.name)))
        }
    }

    // endregion

    class Synced(val minted: Long, val settled: Long, val problem: String?)

    /** Everything the wallet does when it can reach its mints. Each step is best-effort, so it also runs offline. */
    suspend fun sync(): Synced {
        wallet.forgetFailedProbes()
        val problem = runCatching { CashuRevocations.refresh(context) }.exceptionOrNull()?.message
        runCatching { CashuWallet.recover(context) }
        runCatching { CashuWallet.refreshMintKeys(context) }
        val minted = runCatching { CashuWallet.claimFunding(context) }.getOrDefault(0)
        for ((token, mint) in wallet.owed()) {
            // Forgotten only once it is back or the mint says that someone claimed it. Any other failure may pass.
            if (runCatching { wallet.receive(token, null) }.isSuccess || wallet.gone(token, mint)) wallet.owe(token, null)
        }
        val settled = settleNow().amount
        // After the steps above: what they put under the other seed moves on with the rest.
        if (CashuWallet.exists(context)) runCatching { CashuWallet.sweep(context) }
        return Synced(minted, settled, problem)
    }

    /** `/wallet` (status) and `/wallet fund <sats>` (Lightning invoice). */
    fun wallet(fund: Long?) {
        scope.launch(Dispatchers.IO) {
            try {
                if (fund != null) {
                    notify("pay this lightning invoice, then run /wallet:\n${CashuWallet.fundingInvoice(context, fund)}")
                    return@launch
                }
                val synced = sync()
                synced.problem?.let { notify("attestation security data could not refresh: $it") }
                val summary = CashuWallet.summary(context)
                val lines = mutableListOf("🥜 wallet: ${summary.balance} sat · ${summary.mints.joinToString(", ") { android.net.Uri.parse(it.url).host.orEmpty() }.ifEmpty { "no mint yet" }}")
                if (synced.minted > 0) lines += "topped up ${synced.minted} sat"
                if (synced.settled > 0) lines += "settled ${synced.settled} sat"
                if (summary.pending > 0) lines += "${summary.pending} sat received offline, waiting to settle"
                if (summary.unconfirmed > 0) lines += "${summary.unconfirmed} sat received unconfirmed — not yours until the mint settles it"
                for (bad in summary.doubleSpent) lines += "⚠️ ${bad.amount} sat from ${bad.sender} was refused by the mint"
                lines += "/pay <sats> in a private chat pays that person"
                notify(lines.joinToString("\n"))
            } catch (e: Exception) {
                notify("wallet error: ${e.message}")
            }
        }
    }

    companion object {
        /** The most a payment may take on the wire: 64 KiB less the Noise type, nonce and tag. */
        private const val MAX_MESSAGE = 0xffff - 64

        /** Before each try of [catchUp], in ms: about nine minutes in all. */
        private val CATCH_UP_PAUSES = listOf(0L, 5_000L, 15_000L, 30_000L, 60_000L, 120_000L, 300_000L)

        /** The words for ecash that arrived: swapped, or [kept] ([Asking.kept]) until it can be. */
        fun arrived(kept: String?) = when (kept) {
            "pending" -> R.string.wallet_nearby_received_pending
            "uncounted" -> R.string.wallet_nearby_received_uncounted
            else -> R.string.wallet_nearby_received
        }
    }
}
