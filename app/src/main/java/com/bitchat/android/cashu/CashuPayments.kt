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
import kotlinx.coroutines.flow.MutableStateFlow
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
 * and works with the wallet screen closed. All of its state is touched on [scope] only.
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
    }

    init {
        CashuPreview.payments = this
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
        val received: Long? = null
    )

    /** [key]: the Noise key a request made for `/pay` is bound to; null for the Nearby request. */
    private class Open(val id: String, val amount: Long?, var mints: List<String>, var request: String, val key: ByteArray?)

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

    private fun request(id: String, amount: Long?, mints: List<String>): String? {
        val noise = mesh().getStaticNoisePublicKey() ?: return null
        val signing = mesh().getSigningPublicKey() ?: return null
        return CashuNearbyWire.encodeRequest(
            CashuNearbyWire.Request(id, amount, "sat", true, mints, null, noise.hexEncodedString(), signing.hexEncodedString())
        )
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
                val mints = if (bluetoothOn()) reachableMints() else emptyList()
                val encoded = request(id, amount, mints)
                val hidden = if (!bluetoothOn()) "bluetooth" else if (mints.isEmpty() || encoded == null) "mint" else null
                val was = asking.value ?: break
                if (hidden == null) {
                    request.mints = mints
                    request.request = encoded!!
                    if (!was.visible) debug("nearby visible id=$id amount=${amount ?: "any"}")
                    mesh().broadcastCashu(false, CashuNearbyWire.encode(Message(Kind.REQUEST, id, encoded)))
                } else if (was.visible || was.hidden != hidden) {
                    if (was.visible) cancel(id)
                    debug("nearby hidden reason=$hidden")
                }
                asking.update { it?.copy(visible = hidden == null, hidden = hidden) }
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
        val mints = reachableMints()
        direct[id]?.let { known -> return known.takeIf { it.key.contentEquals(key) } }
        if (mints.isEmpty()) return null
        val request = Open(id, null, mints, request(id, null, mints) ?: return null, key)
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
        debug("nearby receipt ${if (receipt.status == CashuNearbyWire.ACCEPTED) "accepted" else "rejected:%02d".format(receipt.reason ?: 0)} id=${receipt.id} to=$peer")
        thrice { send(peer, NoisePayloadType.CASHU_RECEIPT, receipt) }
        forget(peer)
    }

    private suspend fun token(peer: String, session: AuthenticatedNoiseSession, message: Message) {
        fun rejected(reason: Int) = Message(Kind.RECEIPT, message.id, status = CashuNearbyWire.REJECTED, reason = reason)
        val token = message.text ?: return
        val key = message.id + " " + CashuNearbyWire.sha256Hex(token)
        receipts[key]?.let { return answer(peer, it) }
        if (settling == key) return
        val request = open?.takeIf { it.id == message.id }
            ?: direct[message.id]?.takeIf { it.key.contentEquals(session.remoteStaticKey) }
            ?: return answer(peer, rejected(CashuNearbyWire.NOT_OPEN))
        if (!reading.add(key)) return
        val info = try { wallet.read(token) } finally { reading.remove(key) } ?: return answer(peer, rejected(CashuNearbyWire.UNREADABLE))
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
        val meets = info.sat && info.mint in request.mints && info.amount >= (request.amount ?: 1)
        val received = if (meets) runCatching { wallet.receive(token, name) }.getOrNull() else null
        val receipt = if (received != null) Message(Kind.RECEIPT, message.id, status = CashuNearbyWire.ACCEPTED, amount = received)
        else rejected(if (meets) CashuNearbyWire.NOT_CLAIMED else CashuNearbyWire.TERMS)
        receipts[key] = receipt
        if (receipts.size > 32) receipts.remove(receipts.keys.first())
        settling = null
        answer(peer, receipt)
        if (received != null) debug("nearby received $received from=$name id=${message.id}")
        when {
            !nearby -> if (received != null) {
                direct.remove(message.id)
                notify("✓ " + text(R.string.wallet_nearby_received, CashuWallet.sats(received), name))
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
                if (asking.value?.id == message.id) asking.update { it?.copy(visible = false, settling = false, received = received) }
                else notify("✓ " + text(R.string.wallet_nearby_received, CashuWallet.sats(received), name))
            }
        }
    }

    // endregion

    // region Paying

    /** A payment request seen nearby. */
    data class Offer(val id: String, val peer: String, val name: String, val amount: Long?, val mints: Int)

    enum class Step { CONNECTING, CHECK, AMOUNT, SENDING, DONE }

    /** How a payment ended: [result], [amount] and [takenBack] as the debug script prints them, [words] for the user. */
    data class Outcome(val result: String, val amount: Long, val takenBack: String, val words: String) {
        /** The money reached the receiver for good: the wallet shows these with a checkmark. */
        val good: Boolean get() = result == "paid"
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

    /** A token that left, what it pays and the Noise key that may answer it. */
    private class Sent(val p: Paying, val amount: Long, val token: String, val mint: String, val key: ByteArray?)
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
            val offer = Offer(message.id, peer, name(peer), request.amount, request.mints.size)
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
                outcome = Outcome("refused:unconfirmed", offer.amount ?: 0, "false", text(R.string.wallet_nearby_still_unconfirmed, offer.name)))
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
        debug("nearby offer id=${p.id} from=${p.name} amount=${request.amount ?: "any"} mints=${request.mints.size}")
        payment?.cancel()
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

    private fun deliver(p: Paying, amount: Long) {
        val from = mint ?: return
        val sending = p.copy(amount = amount, step = Step.SENDING)
        paying.value = sending
        payment = run {
            val unreachable = Outcome("failed:no connection", amount, "false", text(R.string.wallet_nearby_no_connection, p.name))
            // A receiver that went quiet may have dropped the session, and a token sent into that is lost: ask again first.
            if (heard?.isActive != true && !reach(sending, fresh = false)) return@run finish(sending, unreachable)
            // The ecash goes to the key that was checked, over the session that holds it.
            if (mesh().getNoiseSession(p.peer)?.remoteStaticKey?.contentEquals(offerKey) != true) return@run finish(sending, unreachable)
            val made = try {
                wallet.create(amount, from, p.name)
            } catch (e: Exception) {
                val why = e.message ?: "wallet error"
                return@run finish(sending, Outcome("failed:$why", amount, "false", why))
            }
            val left = Sent(sending, amount, made, from, offerKey)
            val answer = CompletableDeferred<Message>().also { answered = it }
            // 15 s for the receipt, the token again every 3.5 s: the receiver answers the same token the same way.
            val resend = scope.launch {
                while (true) {
                    send(p.peer, NoisePayloadType.CASHU_TOKEN, Message(Kind.TOKEN, p.id, made))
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
            p.step == Step.SENDING -> answered?.complete(message)
        }
    }

    private suspend fun settle(sent: Sent, receipt: Message) {
        val p = sent.p
        val amount = sent.amount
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

    /** Everything the wallet does when it can reach its mints. Each step is best-effort. Returns sats topped up. */
    suspend fun sync(): Long {
        runCatching { CashuWallet.recover(context) }
        val minted = runCatching { CashuWallet.claimFunding(context) }.getOrDefault(0)
        for ((token, mint) in wallet.owed()) {
            // Forgotten only once it is back or the mint says that someone claimed it. Any other failure may pass.
            if (runCatching { wallet.receive(token, null) }.isSuccess || wallet.gone(token, mint)) wallet.owe(token, null)
        }
        return minted
    }

    /** `/wallet` (status) and `/wallet fund <sats>` (Lightning invoice). */
    fun wallet(fund: Long?) {
        scope.launch(Dispatchers.IO) {
            try {
                if (fund != null) {
                    notify("pay this lightning invoice, then run /wallet:\n${CashuWallet.fundingInvoice(context, fund)}")
                    return@launch
                }
                val minted = sync()
                val summary = CashuWallet.summary(context)
                val lines = mutableListOf("🥜 wallet: ${summary.balance} sat · ${summary.mints.joinToString(", ") { android.net.Uri.parse(it.url).host.orEmpty() }.ifEmpty { "no mint yet" }}")
                if (minted > 0) lines += "topped up $minted sat"
                lines += "pay someone nearby: /pay <sats> in a private chat"
                notify(lines.joinToString("\n"))
            } catch (e: Exception) {
                notify("wallet error: ${e.message}")
            }
        }
    }
}
