package com.bitchat.android.cashu

import android.content.Context
import android.system.Os
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.bitchat.android.BuildConfig
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.OkHttpProvider
import com.bitchat.android.panic.KeepList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.cashudevkit.Amount
import org.cashudevkit.CurrencyUnit
import org.cashudevkit.Id
import org.cashudevkit.MintQuote
import org.cashudevkit.MintUrl
import org.cashudevkit.PaymentMethod
import org.cashudevkit.Proof
import org.cashudevkit.ProofDleq
import org.cashudevkit.ProofInfo
import org.cashudevkit.ProofState
import org.cashudevkit.PublicKey
import org.cashudevkit.QuoteState
import org.cashudevkit.ReceiveOptions
import org.cashudevkit.SendKind
import org.cashudevkit.SendOptions
import org.cashudevkit.SplitTarget
import org.cashudevkit.Token
import org.cashudevkit.Wallet
import org.cashudevkit.WalletConfig
import org.cashudevkit.WalletDatabase
import org.cashudevkit.WalletDbBackend
import org.cashudevkit.createWalletDb
import org.cashudevkit.customWalletStore
import org.cashudevkit.generateMnemonic
import org.cashudevkit.mnemonicToEntropy
import org.cashudevkit.proofY
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Multi-mint Cashu wallet on top of CDK (one database per mint), shaped for offline payments:
 *  - proofs are kept in complete 1…512 denomination sets so exact amounts can be paid without
 *    contacting the mint;
 *  - sending removes the proofs from the database (no change, no reclaim);
 *  - offline-received tokens are verified locally (NUT-12 DLEQ) and held as pending until they
 *    can be swapped at the mint.
 * The ecash is kept under one of two seeds. By default it is the recovery phrase, which the user
 * can write down and restore from. Offline sending is opt-in and moves the ecash under a seed that
 * never leaves this device: ecash a payer can recreate from a phrase is not deleted by deleting it
 * (NUT-XX).
 */
object CashuWallet {
    /** One complete denomination set; its sum is the largest exact offline payment. */
    val SET_AMOUNTS: List<Long> = (0..9).map { 1L shl it }
    val MAX_OFFLINE_AMOUNT: Long = SET_AMOUNTS.sum()

    private const val KV = "bitchat"
    private const val PREFS = "cashu_wallet"
    private const val HISTORY_LIMIT = 100
    private const val MAX_INFO_BYTES = 1_000_000L

    class WalletException(message: String) : Exception(message)

    /** Ecash from a mint this wallet does not hold yet. The user decides whether to add the mint. */
    class UnknownMintException(val mint: String) : Exception("ecash from a mint this wallet doesn't use yet")

    data class MintBalance(val url: String, val balance: Long)

    /** One line of the wallet's history. [kind]: topup, sent, received, token, claimed, paid, restored. */
    data class Entry(
        val id: String, val time: Long, val kind: String, val amount: Long, val mint: String,
        val peer: String? = null,
        /** A bearer token this wallet made, so it can be shown again or taken back. */
        val token: String? = null
    )

    data class LightningQuote(val id: String, val mint: String, val amount: Long, val fee: Long)

    /** An offline-received token waiting to be swapped at the mint. */
    data class Pending(
        val id: String, val token: String, val sender: String, val amount: Long,
        /** The mint refused it: already spent, or not its ecash. */
        val doubleSpent: Boolean = false,
        /** Whether it arrived with accepted evidence. Entries from before NUT-XX all did. */
        val attested: Boolean = true
    ) {
        override fun toString() = "Pending(id=$id, sender=$sender, amount=$amount, doubleSpent=$doubleSpent, attested=$attested)"
    }

    data class Summary(
        val balance: Long,
        /** Received with accepted evidence, waiting to be swapped. */
        val pending: Long,
        /** Received without it: counts only once the mint has swapped it. */
        val unconfirmed: Long,
        val doubleSpent: List<Pending>,
        val mints: List<MintBalance> = emptyList(),
        /** Received and not swapped yet, by payment id. */
        val waiting: List<Pending> = emptyList(),
        /** Still under the other seed after offline sending was switched: follows once its mint answers. */
        val moving: Long = 0
    )

    class Accepted(val amount: Long, val attested: Boolean, /** Why it does not count yet although its evidence was fine. */ val why: String?)

    /**
     * Which seed backs a store. PHRASE: the recovery phrase; the mint can restore its ecash.
     * DEVICE: a seed that is never shown, exported or backed up, for offline sending.
     */
    enum class Purse { PHRASE, DEVICE }

    private class Opened(val wallet: Wallet, val db: WalletDatabase, val mint: String, val purse: Purse)

    private val mutex = Mutex()
    private val opened = HashMap<String, Opened>()

    /** Holds the wallet for a step that moves ecash. The step ends on its own, also when its screen or session goes away. */
    private suspend fun <T> moving(block: suspend () -> T): T = withContext(NonCancellable) { mutex.withLock { block() } }

    /**
     * Marks [o] while [block] has the mint sign new ecash. If the app is killed or the answer is lost in
     * between, the mark stays and [recover] fetches that ecash from the mint.
     */
    private suspend fun <T> swapping(o: Opened, block: suspend () -> T): T {
        val earlier = unfinished(o)
        if (!earlier) o.db.kvWrite(KV, "unfinished", "swap", byteArrayOf(1))
        suspend fun over() { if (!earlier) runCatching { o.db.kvRemove(KV, "unfinished", "swap") } }
        // A WalletException comes from this wallet, before it asked the mint for anything.
        return try { block() } catch (e: WalletException) { over(); throw e }.also { over() }
    }

    private suspend fun unfinished(o: Opened) = o.db.kvRead(KV, "unfinished", "swap") != null

    fun canonical(url: String): String = url.trim().trimEnd('/')

    /** A sat amount as the wallet shows it. */
    fun sats(amount: Long): String = "%,d".format(java.util.Locale.US, amount).replace(',', ' ')

    /** The wallet's mints, none until the user adds one; the first one is the default for top-ups. */
    fun mints(context: Context): List<String> {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("mints", null)
        if (stored != null) {
            val list = runCatching { JSONArray(stored).let { array -> List(array.length()) { array.getString(it) } } }.getOrDefault(emptyList())
            if (list.isNotEmpty()) return list
        }
        // Wallets from before the mint list held one mint, the debug override.
        val legacy = if (BuildConfig.DEBUG) context.getSharedPreferences("cashu_debug", Context.MODE_PRIVATE).getString("mint", null) else null
        return listOfNotNull(legacy?.takeIf { it.isNotEmpty() }?.let(::canonical))
    }

    fun defaultMint(context: Context): String = mints(context).firstOrNull() ?: throw WalletException("add a mint first")

    private fun storeMints(context: Context, mints: List<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("mints", JSONArray(mints).toString()).commit()
    }

    /** Puts [url] first in the mint list, adding it if needed. No network. */
    fun useMint(context: Context, url: String) {
        val mint = canonical(url)
        storeMints(context, listOf(mint) + mints(context).filter { it != mint })
    }

    /** Adds a mint once it has answered with its keys, so its ecash can be verified offline from then on. */
    suspend fun addMint(context: Context, url: String): String {
        val mint = canonical(url)
        if (!mint.startsWith("https://") || android.net.Uri.parse(mint).host.isNullOrEmpty()) throw WalletException("a mint address starts with https://")
        if (mint in mints(context)) return mint
        try {
            loadKeys(context, mint)
        } catch (e: Exception) {
            throw WalletException("this mint did not answer")
        }
        storeMints(context, mints(context) + mint)
        return mint
    }

    /** Opened again for every request: a switch of Tor in between counts from the next one on. */
    private suspend fun loadKeys(context: Context, mint: String) {
        for (keyset in mutex.withLock { open(context, mint) }.wallet.refreshKeysets()) {
            mutex.withLock { open(context, mint) }.wallet.loadKeysetKeys(keyset.id)
        }
    }

    /** Removes a mint that holds nothing. Its database stays on disk, empty. */
    suspend fun removeMint(context: Context, url: String) = mutex.withLock {
        val mint = canonical(url)
        if (stores(context, mint).any { holds(context, it) }) throw WalletException("this mint still holds ecash, a token nobody claimed or a payment under way")
        storeMints(context, mints(context).filter { it != mint })
        for (purse in Purse.entries) opened.remove("$purse $mint")
    }

    private fun directory(context: Context) = File(context.noBackupFilesDir, "cashu")

    /** True once the wallet has been used; nothing touches the mint or disk before that. */
    fun exists(context: Context): Boolean = directory(context).exists()

    // region Pure helpers

    /**
     * Denominations to request for [incoming] sats so the wallet ends up with as many complete
     * sets as its new total allows. The mint splits any remainder.
     */
    fun splitTarget(incoming: Long, have: Map<Long, Int>): List<Long> {
        val total = incoming + have.entries.sumOf { it.key * it.value }
        val sets = (total / MAX_OFFLINE_AMOUNT).toInt()
        var remaining = incoming
        val target = mutableListOf<Long>()
        for (amount in SET_AMOUNTS.reversed()) {
            var missing = sets - (have[amount] ?: 0)
            while (missing > 0 && remaining >= amount) {
                target += amount
                remaining -= amount
                missing--
            }
        }
        return target
    }

    /**
     * Indices of proofs summing exactly to [amount]. Mint denominations are powers of two, so
     * largest-first finds an exact subset whenever one exists.
     */
    fun selectExact(amount: Long, amounts: List<Long>): List<Int>? {
        var remaining = amount
        val picked = mutableListOf<Int>()
        for (index in amounts.indices.sortedByDescending { amounts[it] }) {
            if (amounts[index] <= remaining) {
                picked += index
                remaining -= amounts[index]
            }
        }
        return if (remaining == 0L) picked else null
    }

    /** Mint swap fee for spending [proofCount] inputs of a keyset. */
    fun fee(proofCount: Int, feePpk: Long): Long = (proofCount * feePpk + 999) / 1000

    private const val B64 = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    fun encodeToken(mint: String, proofs: List<Proof>): String {
        val array = JSONArray()
        for (proof in proofs) {
            val entry = JSONObject().put("amount", proof.amount.value.toLong()).put("id", proof.keysetId)
                .put("secret", proof.secret).put("C", proof.c)
            proof.dleq?.let { entry.put("dleq", JSONObject().put("e", it.e).put("s", it.s).put("r", it.r)) }
            array.put(entry)
        }
        val json = JSONObject().put("unit", "sat")
            .put("token", JSONArray().put(JSONObject().put("mint", mint).put("proofs", array)))
        return "cashuA" + Base64.encodeToString(json.toString().toByteArray(), B64)
    }

    /** Parses a single-mint V3 (`cashuA`) token as produced by [encodeToken]. */
    fun decodeToken(token: String): Pair<String, List<Proof>>? = runCatching {
        require(token.startsWith("cashuA"))
        val json = JSONObject(String(Base64.decode(token.substring(6), B64)))
        require(json.optString("unit", "sat") == "sat")
        val entries = json.getJSONArray("token")
        require(entries.length() == 1)
        val raw = entries.getJSONObject(0).getJSONArray("proofs")
        require(raw.length() > 0)
        val proofs = (0 until raw.length()).map { index ->
            val item = raw.getJSONObject(index)
            val amount = item.getLong("amount")
            require(amount in 1..MAX_OFFLINE_AMOUNT)
            val dleq = item.optJSONObject("dleq")?.let { ProofDleq(it.getString("e"), it.getString("s"), it.getString("r")) }
            Proof(Amount(amount.toULong()), item.getString("secret"), item.getString("C"), item.getString("id"), null, dleq, null)
        }
        entries.getJSONObject(0).getString("mint") to proofs
    }.getOrNull()

    // endregion

    // region Seeds

    private fun seedFile(context: Context, purse: Purse) = File(directory(context), "seed-${purse.name.lowercase()}")

    /** Seals the seeds. The panic wipe keeps this key and the wallet's files: the ecash outlives a panic. */
    private fun seedKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KeepList.CASHU_SEED_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KeepList.CASHU_SEED_KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private fun storedSeed(context: Context, purse: Purse): String? {
        val file = seedFile(context, purse)
        if (!file.exists()) return null
        return try {
            val sealed = file.readBytes()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, seedKey(), GCMParameterSpec(128, sealed, 0, 12)) }
            String(cipher.doFinal(sealed, 12, sealed.size - 12))
        } catch (e: Exception) {
            // Not a reason for a new seed: that would replace the one the ecash is under.
            throw WalletException("the wallet's seed can't be read right now")
        }
    }

    private fun saveSeed(context: Context, purse: Purse, words: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, seedKey()) }
        val file = seedFile(context, purse)
        val fresh = File(file.path + ".new").apply { writeBytes(cipher.iv + cipher.doFinal(words.toByteArray())) }
        // Read back: ecash under a seed that was not kept could never be restored.
        if (!fresh.renameTo(file) || storedSeed(context, purse) != words) throw WalletException("the wallet's seed could not be stored")
    }

    private fun mnemonic(context: Context, purse: Purse): String {
        storedSeed(context, purse)?.let { return it }
        // The one seed of wallets from before the recovery phrase becomes the phrase.
        val legacy = if (purse == Purse.PHRASE) SecureIdentityStateManager(context).getSecureValue("cashu_mnemonic") else null
        return (legacy ?: generateMnemonic()).also { saveSeed(context, purse, it) }
    }

    /** Six hex digits of a seed's hash for the debug hook: they tell whether it is still the same seed, never what it is. */
    suspend fun seedPrint(context: Context, purse: Purse): String? = mutex.withLock {
        storedSeed(context, purse)?.let { CashuDleq.hex(CashuDleq.sha256(it.toByteArray())).take(6) }
    }

    // endregion

    /** Whether the ecash is kept under the device seed, which offline sending needs. */
    fun offlineSending(context: Context): Boolean = File(directory(context), "offline").exists()

    private fun active(context: Context) = if (offlineSending(context)) Purse.DEVICE else Purse.PHRASE

    private fun file(context: Context, mint: String, purse: Purse): File {
        val uri = android.net.Uri.parse(mint)
        // A mint at the root of its host keeps the file name single-mint wallets used.
        val name = (uri.host ?: "mint") + uri.path.orEmpty().replace(Regex("[^A-Za-z0-9]+"), "_").trimEnd('_')
        return File(directory(context), (if (purse == Purse.PHRASE) "wallet-" else "offline-") + "$name.sqlite")
    }

    private var routed: String? = null

    /**
     * The wallet library builds its HTTP client when a wallet is opened and takes that client's
     * proxy from the process environment. So the route is set here, before any wallet is opened,
     * and wallets opened for the other route are dropped. With Tor on there is always a proxy,
     * a dead one until Tor is up: nothing goes out directly.
     * shortcut: cdk 0.16's own proxy option accepts any TLS certificate, switch to it once a release checks them.
     */
    private fun route() {
        // socks5h: Tor resolves the mint's name, this device never asks DNS for it. The address is
        // written out: the library ignores a value it cannot parse and would then connect directly.
        val proxy = ArtiTorManager.getInstance().currentSocksAddress()?.let { "socks5h://127.0.0.1:${it.port}" }
        if (proxy == routed) return
        if (proxy != null) Os.setenv("ALL_PROXY", proxy, true) else Os.unsetenv("ALL_PROXY")
        routed = proxy
        opened.clear()
        probes.clear()
    }

    /** The store of [mint] under the active seed, or under [purse]. */
    private fun open(context: Context, mint: String, purse: Purse = active(context)): Opened {
        route()
        opened["$purse $mint"]?.let { return it }
        directory(context).mkdirs()
        val mnemonic = mnemonic(context, purse)
        val db = createWalletDb(WalletDbBackend.Sqlite(file(context, mint, purse).path))
        val wallet = Wallet(mint, CurrencyUnit.Sat, mnemonic, customWalletStore(db), WalletConfig(null))
        return Opened(wallet, db, mint, purse).also { opened["$purse $mint"] = it }
    }

    /** The store under the other seed, if the wallet ever used it for this mint. */
    private fun other(context: Context, mint: String): Opened? {
        val purse = if (active(context) == Purse.PHRASE) Purse.DEVICE else Purse.PHRASE
        return if (file(context, mint, purse).exists()) open(context, mint, purse) else null
    }

    /**
     * Both stores of a mint, the active one first. Spending uses the active one only; what the
     * other still holds (unswapped ecash, paid top-ups, history) is kept working until it has moved.
     */
    private fun stores(context: Context, mint: String): List<Opened> = listOfNotNull(open(context, mint), other(context, mint))

    private fun all(context: Context): List<Opened> = mints(context).map { open(context, it) }

    private fun every(context: Context): List<Opened> = mints(context).flatMap { stores(context, it) }

    private suspend fun balance(o: Opened): Long = unspent(o).sumOf { it.proof.amount.value.toLong() }

    private suspend fun unspent(o: Opened): List<ProofInfo> =
        o.db.getProofs(MintUrl(o.mint), CurrencyUnit.Sat, listOf(ProofState.UNSPENT), null)

    private suspend fun inventory(o: Opened): Map<Long, Int> =
        unspent(o).groupingBy { it.proof.amount.value.toLong() }.eachCount()

    private fun amounts(values: List<Long>) = SplitTarget.Values(values.map { Amount(it.toULong()) })

    /**
     * Whether money could still come from [o]: ecash, a token nobody claimed, a payment under way or an
     * invoice that can be paid. The mint is asked first; what it cannot answer counts as held.
     */
    private suspend fun holds(context: Context, o: Opened): Boolean {
        val answers = reachable(o.mint)
        if (answers) runCatching { if (unfinished(o)) recover(o) else forgetSpent(o, outside) }
        if (unfinished(o) || o.db.getProofs(null, null, outside + ProofState.UNSPENT, null).isNotEmpty() || o.mint in owed(context).values) return true
        if (pendingTokens(o).any { !it.doubleSpent }) return true
        if (o.db.getMeltQuotes().any { it.state == QuoteState.PENDING }) return true
        val now = System.currentTimeMillis() / 1000
        return mintQuotes(o).any { quote ->
            val state = if (answers) runCatching { o.wallet.checkMintQuote(quote.id).state }.getOrNull() else null
            // An unpaid invoice without an expiry would hold the mint forever. Its quote stays in the database.
            state == null || !(quoteOver(state, quote.expiry.toLong(), now) || state == QuoteState.UNPAID && quote.expiry == 0uL)
        }
    }

    /** Ecash that is not in the balance: in a token this wallet handed out, or in a payment under way. */
    private val outside = listOf(ProofState.PENDING, ProofState.RESERVED, ProofState.PENDING_SPENT)

    /** Drops the ecash in [states] that the mint says was spent: a token someone claimed, or a swap whose answer was lost. */
    private suspend fun forgetSpent(o: Opened, states: List<ProofState>) {
        for (batch in o.db.getProofs(null, null, states, null).chunked(100)) {
            val spent = o.wallet.checkProofsSpent(batch.map { it.proof })
            val gone = batch.filterIndexed { index, _ -> spent[index] }
            if (gone.isNotEmpty()) o.db.updateProofs(emptyList(), gone.map { it.y })
        }
    }

    // region Balance & funding

    suspend fun summary(context: Context): Summary = mutex.withLock {
        val wallets = every(context)
        val pending = wallets.flatMap { pendingTokens(it) }
        val active = active(context)
        val balances = wallets.filter { it.purse == active }.map { MintBalance(it.mint, balance(it)) }
        Summary(
            balance = balances.sumOf { it.balance },
            pending = pending.filter { !it.doubleSpent && it.attested }.sumOf { it.amount },
            unconfirmed = pending.filter { !it.doubleSpent && !it.attested }.sumOf { it.amount },
            doubleSpent = pending.filter { it.doubleSpent },
            mints = balances,
            waiting = pending.filter { !it.doubleSpent },
            moving = wallets.filter { it.purse != active }.sumOf { balance(it) }
        )
    }

    /** Caches every mint's keysets/keys so offline receive can verify signatures. Needs network. */
    suspend fun refreshMintKeys(context: Context) {
        // Not under the wallet lock: a slow mint must not stall an offline receive.
        for (o in mutex.withLock { all(context) }) {
            // Probe first: without a network the library waits out its own timeouts, mint after mint.
            if (reachable(o.mint)) runCatching { for (keyset in o.wallet.refreshKeysets()) o.wallet.loadKeysetKeys(keyset.id) }
        }
    }

    /** What a mint answered [at] a time, when it had [limit] ms to do so. */
    internal class Probe(private val at: Long, private val limit: Long, private val answer: Boolean) {
        /** The answer, if it still holds for a caller that waits [ms]. A mint that missed a shorter limit may keep a longer one. */
        fun reused(ms: Long, now: Long): Boolean? = answer.takeIf { now - at <= 10_000 && (answer || limit >= ms) }
        val failed get() = !answer
    }

    private val probes = java.util.concurrent.ConcurrentHashMap<String, Probe>()

    /** The network came back or the user asks for a sync: a mint that did not answer before is asked again. Never for a peer. */
    fun forgetFailedProbes() { probes.values.removeIf { it.failed } }

    /** Set by the debug hook only: every mint counts as out of reach, as on a phone without internet. */
    @Volatile
    var playOffline = false
        set(value) { field = BuildConfig.DEBUG && value }

    /**
     * Whether the mint answers within [ms], or within four times that through Tor, where a new
     * circuit alone takes a few seconds. A slow or captive network counts as offline. The answer
     * is reused for 10 seconds, so a peer asking repeatedly cannot make this device poll the mint;
     * a missed limit is not reused for a longer one.
     */
    suspend fun reachable(mint: String, ms: Long = 2000): Boolean {
        if (playOffline) return false
        probes[mint]?.reused(ms, android.os.SystemClock.elapsedRealtime())?.let { return it }
        val tor = ArtiTorManager.getInstance()
        val viaTor = tor.currentSocksAddress() != null
        // Without a network Tor cannot answer: the mint is out of reach now, as it is for a direct request.
        if (viaTor && !tor.statusFlow.value.networkAvailable) return false
        val limit = if (viaTor) ms * 4 else ms
        // Asked directly: a wallet-library refresh is no liveness check, newer versions answer from their cache.
        val request = Request.Builder().url("$mint/v1/info").build()
        // Not a child of the caller: a resolver stuck in DNS must not hold the answer past the deadline.
        val answer = CoroutineScope(Dispatchers.IO).async {
            tor.awaitSelectedRoute(limit) && runCatching {
                // bitchat's client, which goes through Tor while bitchat is set to use it: taken once the route
                // stands, Tor may have moved to another port. No pooled connections: one that died with the
                // last network would be reused and time out, so the mint would look offline.
                val client = OkHttpProvider.httpClient().newBuilder().followRedirects(false)
                    .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.SECONDS)).build()
                client.newCall(request).apply { timeout().timeout(limit, TimeUnit.MILLISECONDS) }.execute().use {
                    // A mint must not fill the memory with its answer.
                    it.isSuccessful && !it.body.source().request(MAX_INFO_BYTES + 1) && JSONObject(it.body.string()).length() > 0
                }
            }.getOrDefault(false)
        }
        return (withTimeoutOrNull(limit) { answer.await() } ?: false).also { probes[mint] = Probe(android.os.SystemClock.elapsedRealtime(), ms, it) }
    }

    /** Returns a bolt11 invoice at [mint]; paying it lets [claimFunding] mint the ecash. */
    suspend fun fundingInvoice(context: Context, amount: Long, mint: String = defaultMint(context)): String = mutex.withLock {
        if (amount <= 0) throw WalletException("enter an amount")
        open(context, mint).wallet.mintQuote(PaymentMethod.Bolt11, Amount(amount.toULong()), null, null).request
    }

    private suspend fun mintQuotes(o: Opened): List<MintQuote> = o.db.getMintQuotes().filter { canonical(it.mintUrl.url) == o.mint }

    /**
     * Whether nothing can come of a quote any more. [state] is what the mint says now, never what is
     * stored here: an invoice may have been paid while the app was closed. Expiry 0: the mint named none.
     */
    internal fun quoteOver(state: QuoteState, expiry: Long, now: Long): Boolean =
        state == QuoteState.ISSUED || state == QuoteState.UNPAID && expiry in 1 until now

    /** Mints every paid funding invoice into complete denomination sets. Returns sats minted. */
    suspend fun claimFunding(context: Context): Long {
        var minted = 0L
        for (mint in mints(context)) {
            // Probed without holding the wallet: a mint out of reach must not stall everything else.
            if (mutex.withLock { stores(context, mint).all { mintQuotes(it).isEmpty() } } || !reachable(mint, 6_000)) continue
            minted += moving { stores(context, mint).sumOf { o -> mintQuotes(o).sumOf { claim(open(context, mint, o.purse), it) } } }
        }
        return minted
    }

    private suspend fun claim(o: Opened, quote: MintQuote): Long {
        val state = runCatching { o.wallet.checkMintQuote(quote.id).state }.getOrNull() ?: return 0
        val amount = quote.amount?.value?.toLong()
        if (state != QuoteState.PAID || amount == null) {
            if (quoteOver(state, quote.expiry.toLong(), System.currentTimeMillis() / 1000)) runCatching { o.db.removeMintQuote(quote.id) }
            return 0
        }
        // Reserved by an attempt that was cut short. None is under way: this one holds the wallet.
        quote.usedByOperation?.let { runCatching { o.db.releaseMintQuote(it) } }
        val got = runCatching { swapping(o) { o.wallet.mint(quote.id, SplitTarget.None, null) } }.getOrNull() ?: return 0
        val sum = got.sumOf { it.amount.value.toLong() }
        record(o, Entry(quote.id, System.currentTimeMillis(), "topup", sum, o.mint))
        runCatching { o.db.removeMintQuote(quote.id) }
        return sum
    }

    // endregion

    // region History

    private suspend fun record(o: Opened, entry: Entry) {
        val json = JSONObject().put("id", entry.id).put("time", entry.time).put("kind", entry.kind).put("amount", entry.amount)
            .putOpt("peer", entry.peer).putOpt("token", entry.token)
        runCatching { o.db.kvWrite(KV, "history", "%013d-%s".format(entry.time, entry.id.take(40)), json.toString().toByteArray()) }
    }

    /** Newest first. Older lines than the last [HISTORY_LIMIT] per mint are dropped, except tokens nobody claimed yet. */
    suspend fun history(context: Context): List<Entry> = mutex.withLock {
        every(context).flatMap { o ->
            val keys = runCatching { o.db.kvList(KV, "history") }.getOrDefault(emptyList()).sorted()
            val old = keys.dropLast(HISTORY_LIMIT).filter { key ->
                val json = runCatching { JSONObject(String(o.db.kvRead(KV, "history", key)!!)) }.getOrNull()
                val token = json?.optString("token").orEmpty()
                (token.isNotEmpty() && unclaimed(o, token)).also { if (!it) runCatching { o.db.kvRemove(KV, "history", key) } }
            }
            (old + keys.takeLast(HISTORY_LIMIT)).mapNotNull { key ->
                runCatching {
                    val json = JSONObject(String(o.db.kvRead(KV, "history", key)!!))
                    Entry(json.getString("id"), json.getLong("time"), json.getString("kind"), json.getLong("amount"), o.mint,
                        json.optString("peer").ifEmpty { null }, json.optString("token").ifEmpty { null })
                }.getOrNull()
            }
        }.sortedByDescending { it.time }
    }

    /** A token this wallet made is still its ecash until someone claims it. When in doubt it is. */
    private suspend fun unclaimed(o: Opened, token: String): Boolean = runCatching {
        o.db.getProofsByYs(proofs(o, token).map { PublicKey(proofY(it)) }).any { it.state != ProofState.SPENT }
    }.getOrDefault(true)

    private suspend fun proofs(o: Opened, token: String): List<Proof> =
        Token.decode(token).proofs(o.db.getMintKeysets(MintUrl(o.mint)).orEmpty())

    // endregion

    // region Bearer tokens and Lightning

    /**
     * A bearer token worth [amount] from [mint]. Asks the mint for change when the exact amount is
     * not at hand. [peer]: who it is for, named in the history.
     */
    suspend fun createToken(context: Context, amount: Long, mint: String = defaultMint(context), peer: String? = null): String = moving {
        if (amount <= 0) throw WalletException("enter an amount")
        val o = open(context, mint)
        if (balance(o) < amount) throw WalletException("not enough ecash at this mint")
        val token = try { swapping(o) {
            val prepared = o.wallet.prepareSend(Amount(amount.toULong()), SendOptions(null, null, SplitTarget.None, SendKind.OnlineExact, false, false, null, emptyMap()))
            // Whoever claims the token pays the mint's fee: one the fee eats can be neither claimed nor taken back.
            if (runCatching { fee(o, prepared.proofs()) }.getOrDefault(0) >= amount) {
                runCatching { prepared.cancel() }
                throw WalletException("too small: this mint's fee would take all of it")
            }
            prepared.confirm(null).encode()
        } } catch (e: WalletException) {
            throw e
        } catch (e: Exception) {
            throw WalletException("the mint has to make change for this amount and did not answer")
        }
        record(o, Entry(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), if (peer == null) "token" else "sent", amount, mint, peer, token))
        token
    }

    /** The peer claimed [token]: its history line becomes a payment and forgets the token. */
    suspend fun markSent(context: Context, token: String, mint: String) = mutex.withLock {
        // Both stores: offline sending may have been switched since the token was made.
        for (o in stores(context, mint)) {
            for (key in runCatching { o.db.kvList(KV, "history") }.getOrDefault(emptyList())) {
                val json = runCatching { JSONObject(String(o.db.kvRead(KV, "history", key)!!)) }.getOrNull() ?: continue
                if (json.optString("token") != token) continue
                json.put("kind", "sent").remove("token")
                runCatching { o.db.kvWrite(KV, "history", key, json.toString().toByteArray()) }
            }
        }
    }

    /** What a token says about itself. */
    class TokenInfo(val mint: String, val amount: Long, val sat: Boolean)

    /** Null: not a Cashu token. No network. */
    fun tokenInfo(text: String): TokenInfo? = runCatching {
        val token = Token.decode(text.trim().removePrefix("cashu:"))
        TokenInfo(canonical(token.mintUrl().url), token.value().value.toLong(), token.unit() == CurrencyUnit.Sat)
    }.getOrNull()

    /** Tokens of payments that failed while their mint was out of reach, token to mint: taken back at the next sync. */
    fun owed(context: Context): Map<String, String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("takeback", emptySet()).orEmpty()
            .associate { it.substringAfter(' ') to it.substringBefore(' ') }

    /** Whether the mint says that all of [token] was spent. Only then can it never be taken back. */
    suspend fun spent(context: Context, token: String, mint: String): Boolean = reachable(mint) && runCatching {
        mutex.withLock {
            val o = open(context, mint)
            proofs(o, token).let { it.isNotEmpty() && o.wallet.checkProofsSpent(it).all { spent -> spent } }
        }
    }.getOrDefault(false)

    /** Remembers [token] for the next sync, or forgets it when [mint] is null. */
    @Synchronized
    fun owe(context: Context, token: String, mint: String?) {
        val rest = owed(context).filterKeys { it != token }.map { "${it.value} ${it.key}" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet("takeback", (rest + listOfNotNull(mint?.let { "$it $token" })).toSet()).commit()
    }

    /** Swaps a bearer token into the wallet. Needs the token's mint. Returns sats received after the mint's fee. */
    suspend fun receiveToken(context: Context, text: String, from: String? = null): Long = moving {
        val token = runCatching { Token.decode(text.trim().removePrefix("cashu:")) }.getOrNull() ?: throw WalletException("this is not a Cashu token")
        if (token.unit() != CurrencyUnit.Sat) throw WalletException("only sat ecash is supported")
        val mint = canonical(token.mintUrl().url)
        if (mint !in mints(context)) throw UnknownMintException(mint)
        val o = open(context, mint)
        // The mint takes its fee before it splits: asked for more than is left, it refuses the token.
        val net = runCatching {
            val proofs = token.proofs(o.db.getMintKeysets(MintUrl(o.mint)).orEmpty())
            if (proofs.isEmpty()) 0 else maxOf(token.value().value.toLong() - fee(o, proofs), 0)
        }.getOrDefault(0)
        val options = ReceiveOptions(amounts(splitTarget(net, inventory(o))), emptyList(), emptyList(), emptyMap())
        val received = try {
            check(!playOffline)
            swapping(o) { o.wallet.receive(token, options) }.value.toLong()
        } catch (e: Exception) {
            throw WalletException("the mint did not take this token: already claimed, or the mint is out of reach")
        }
        record(o, Entry(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), if (from == null) "claimed" else "received", received, mint, peer = from))
        received
    }

    /** What paying a Lightning invoice from [mint] would cost. */
    suspend fun lightningQuote(context: Context, invoice: String, mint: String): LightningQuote = mutex.withLock {
        val quote = try {
            open(context, mint).wallet.meltQuote(PaymentMethod.Bolt11, invoice.trim().removePrefix("lightning:"), null, null)
        } catch (e: Exception) {
            throw WalletException("the mint could not quote this invoice")
        }
        LightningQuote(quote.id, mint, quote.amount.value.toLong(), quote.feeReserve.value.toLong())
    }

    /** Pays a quoted Lightning invoice. Returns sats spent, fee included. */
    suspend fun payLightning(context: Context, quote: LightningQuote): Long = moving {
        val o = open(context, quote.mint)
        val paid = try {
            swapping(o) { o.wallet.prepareMelt(quote.id).confirm() }
        } catch (e: Exception) {
            throw WalletException("the payment did not go through")
        }
        val spent = paid.amount.value.toLong() + paid.feePaid.value.toLong()
        record(o, Entry(quote.id, System.currentTimeMillis(), "paid", spent, quote.mint))
        spent
    }

    // endregion

    // region Sending

    /**
     * Picks proofs worth exactly [amount], lets [seal] build the message from them, then deletes
     * them and returns the message. Sending deletes: the proofs are gone before the message can
     * leave, and nothing readable is kept. If [seal] throws (no evidence, no signature) nothing
     * is deleted. A message that is then lost in transit loses the coins.
     */
    suspend fun <T> send(context: Context, amount: Long, accepted: List<String>, peer: String? = null,
                         seal: suspend (mint: String, proofs: List<CashuProof>) -> T): T = mutex.withLock {
        if (amount <= 0 || amount > MAX_OFFLINE_AMOUNT) throw WalletException("offline payments are limited to $MAX_OFFLINE_AMOUNT sat")
        val own = mints(context)
        val shared = accepted.map(::canonical).filter { it in own }
        if (shared.isEmpty()) throw WalletException("the receiver uses a different mint")
        var enough = false
        for (mint in shared) {
            val o = open(context, mint)
            fun candidates(all: List<ProofInfo>) = all.filter { it.proof.dleq != null }
            var candidates = candidates(unspent(o))
            if (candidates.sumOf { it.proof.amount.value.toLong() } < amount) continue
            enough = true
            var picked = selectExact(amount, candidates.map { it.proof.amount.value.toLong() })
            if (picked == null && reachable(mint)) {
                // Online, the mint makes the change: one swap that leaves the exact amount as its own proofs.
                runCatching { makeChange(o, amount) }
                candidates = candidates(unspent(o))
                picked = selectExact(amount, candidates.map { it.proof.amount.value.toLong() })
            }
            val chosen = (picked ?: continue).map { candidates[it] }
            if (runCatching { fee(o, chosen.map { it.proof }) }.getOrDefault(0) >= amount) {
                throw WalletException("too small: this mint's fee would take all of it")
            }
            val message = seal(mint, chosen.map { wire(it.proof) })
            o.db.updateProofs(emptyList(), chosen.map { it.y })
            record(o, Entry(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), "sent", amount, mint, peer))
            return@withLock message
        }
        throw WalletException(
            if (enough) "can't make that exact amount from the ecash on this device — top up or settle while online"
            else "not enough ecash at a mint the receiver accepts"
        )
    }

    /** The binary parts of [amount]; with these as proofs the amount can be paid exactly. */
    fun parts(amount: Long): List<Long> = SET_AMOUNTS.filter { amount and it != 0L }

    private suspend fun makeChange(o: Opened, amount: Long) {
        val all = unspent(o).map { it.proof }
        val rest = all.sumOf { it.amount.value.toLong() } - fee(o, all) - amount
        if (rest < 0) return
        o.wallet.swap(null, amounts(parts(amount) + splitTarget(rest, emptyMap())), all, null, false)
    }

    fun wire(proof: Proof) = CashuProof(proof.amount.value.toLong(), proof.keysetId, proof.secret, proof.c,
        proof.dleq?.let { CashuProof.Dleq(it.e, it.s, it.r) })

    fun proof(wire: CashuProof) = Proof(Amount(wire.amount.toULong()), wire.secret, wire.C, wire.id, null,
        wire.dleq?.let { ProofDleq(it.e, it.s, it.r) }, null)

    // endregion

    // region Receiving

    private suspend fun pendingTokens(o: Opened): List<Pending> =
        o.db.kvList(KV, "pending").mapNotNull { key ->
            o.db.kvRead(KV, "pending", key)?.let { data ->
                runCatching {
                    val json = JSONObject(String(data))
                    Pending(json.getString("id"), json.getString("token"), json.getString("sender"), json.getLong("amount"), json.optBoolean("doubleSpent"), json.optBoolean("attested", true))
                }.getOrNull()
            }
        }

    private suspend fun store(o: Opened, pending: Pending) {
        val json = JSONObject().put("id", pending.id).put("token", pending.token).put("sender", pending.sender)
            .put("amount", pending.amount).put("doubleSpent", pending.doubleSpent)
            .put("attested", pending.attested)
        o.db.kvWrite(KV, "pending", pending.id, json.toString().toByteArray())
    }

    /** Whether the cached mint keys confirm this proof's signature. Null: its keyset is not cached. */
    private suspend fun signedByMint(o: Opened, proof: Proof): Boolean? {
        val dleq = proof.dleq ?: return null
        val mintKey = runCatching { o.db.getKeys(Id(proof.keysetId))?.keys }.getOrNull()?.get(proof.amount.value) ?: return null
        return CashuDleq.verify(proof.secret, proof.c, dleq.e, dleq.s, dleq.r, mintKey)
    }

    private fun seenKey(secret: String) = CashuDleq.hex(CashuDleq.sha256(secret.toByteArray()))

    private fun held(pending: List<Pending>) = pending.filter { !it.doubleSpent && it.attested }.sumOf { it.amount }

    /**
     * Takes a payment without the network if it is valid money: right mint, mint signature on
     * every proof, no secret seen before. It is then kept and swapped when the mint is reachable.
     * [evidenceAccepted] and the ceiling only decide whether it counts before that swap.
     */
    suspend fun accept(context: Context, mint: String, wireProofs: List<CashuProof>, id: String, sender: String,
                       evidenceAccepted: Boolean, ceiling: Long = CashuTrust.OFFLINE_CEILING,
                       asked: List<String> = mints(context)): Accepted = mutex.withLock {
        if (canonical(mint) !in asked.map(::canonical) || canonical(mint) !in mints(context)) throw WalletException("ecash is from a different mint")
        val o = open(context, canonical(mint))
        if (wireProofs.isEmpty() || wireProofs.any { it.amount !in 1..MAX_OFFLINE_AMOUNT }) throw WalletException("malformed ecash")
        val proofs = wireProofs.map(::proof)
        var verified = true
        for (proof in proofs) {
            if (proof.dleq == null) throw WalletException("ecash carries no mint signature proof")
            when (signedByMint(o, proof)) {
                false -> throw WalletException("ecash is not signed by the mint")
                // A keyset this device has not cached cannot be checked offline. The payer has already
                // deleted the proofs, so keep them uncounted; settle checks them once the keys are here.
                null -> verified = false
                else -> {}
            }
        }
        val amount = proofs.sumOf { it.amount.value.toLong() }
        if (proofs.map { it.secret }.toSet().size != proofs.size || amount > MAX_OFFLINE_AMOUNT) throw WalletException("invalid proof set")
        val ys = proofs.map { PublicKey(proofY(it)) }
        for (known in stores(context, o.mint)) {
            if (pendingTokens(known).any { it.id == id } || known.db.getProofsByYs(ys).isNotEmpty() ||
                proofs.any { known.db.kvRead(KV, "seen", seenKey(it.secret)) != null }) throw WalletException("this ecash was already received")
        }
        val heldEverywhere = every(context).sumOf { held(pendingTokens(it)) }
        val why = if (!verified) "this device has not cached the mint keys for it" else if (heldEverywhere + amount > ceiling) "over the receiver's offline limit" else null
        val attested = evidenceAccepted && why == null
        // Secrets first: a crash in between loses this payment but can never let it in twice.
        for (proof in proofs) o.db.kvWrite(KV, "seen", seenKey(proof.secret), byteArrayOf(1))
        store(o, Pending(id, encodeToken(o.mint, proofs), sender, amount, attested = attested))
        record(o, Entry(id, System.currentTimeMillis(), "received", amount, o.mint, sender))
        Accepted(amount, attested, why)
    }

    /** Ecash this device may still take on evidence alone. */
    suspend fun headroom(context: Context, ceiling: Long = CashuTrust.OFFLINE_CEILING): Long = mutex.withLock {
        minOf(MAX_OFFLINE_AMOUNT, maxOf(0, ceiling - every(context).sumOf { held(pendingTokens(it)) }))
    }

    /**
     * The mints whose active keysets all have their keys cached, i.e. whose ecash can be verified
     * offline; the default mint first. Asked before a challenge goes out: a payer deletes what it
     * sends, so a payment this device could not verify would be lost.
     */
    suspend fun offlineMints(context: Context): List<String> = mutex.withLock {
        all(context).filter { o ->
            runCatching {
                val active = o.db.getMintKeysets(MintUrl(o.mint)).orEmpty().filter { it.active && it.unit == CurrencyUnit.Sat }
                active.isNotEmpty() && active.all { o.db.getKeys(Id(it.id)) != null }
            }.getOrDefault(false)
        }.map { it.mint }.take(MAX_REQUEST_MINTS)
    }

    /** A payment request names at most this many mints, so answering one never probes more. */
    const val MAX_REQUEST_MINTS = 8

    private suspend fun fee(o: Opened, proofs: List<Proof>): Long =
        (proofs.groupBy { it.keysetId }.entries.sumOf { (keyset, group) ->
            // Cached keyset first: the wallet call can wait on the mint, which stalls offline receive.
            val ppk = runCatching { o.db.getKeysetById(Id(keyset))?.inputFeePpk }.getOrNull() ?: o.wallet.getKeysetFeesById(keyset)
            group.size * ppk.toLong()
        } + 999) / 1000

    /** Fee the mint will take when [proofs] are settled on their own. */
    suspend fun settleFee(context: Context, mint: String, proofs: List<CashuProof>): Long = mutex.withLock {
        runCatching { fee(open(context, canonical(mint)), proofs.map(::proof)) }.getOrDefault(0)
    }

    /**
     * Swaps all pending tokens at the mint in one batch (one fee for the lot). Tokens the mint
     * did not sign or reports as already spent are flagged, not retried. Needs network.
     */
    suspend fun settle(context: Context): Settled {
        var amount = 0L
        val ids = mutableSetOf<String>()
        val refused = mutableSetOf<String>()
        var problem: String? = null
        for (mint in mints(context)) {
            // Probe first: offline, a swap attempt would hold the wallet until the HTTP timeout.
            // Patient: a phone that just came back online needs more than 2 s for its first connection.
            if (!reachable(mint, 6_000)) {
                problem = "a mint did not answer"
                continue
            }
            for (o in runCatching { mutex.withLock { stores(context, mint) } }.getOrDefault(emptyList())) {
                val settled = runCatching { settle(o) }.onFailure { problem = it.toString() }.getOrNull() ?: continue
                amount += settled.amount
                ids += settled.ids
                refused += settled.refused
            }
        }
        return Settled(amount, ids, refused, problem)
    }

    /** Whether ecash waits for its mint to settle it. */
    suspend fun waiting(context: Context): Boolean = mutex.withLock {
        every(context).any { o -> pendingTokens(o).any { !it.doubleSpent } }
    }

    private suspend fun settle(o: Opened): Settled = mutex.withLock {
        // Tokens this wallet handed out that were claimed since: stop counting them.
        runCatching { o.wallet.checkAllPendingProofs() }
        val live = mutableListOf<Pending>()
        val proofs = mutableListOf<Proof>()
        val waiting = pendingTokens(o).filter { !it.doubleSpent }
        val refused = mutableSetOf<String>()
        if (waiting.isEmpty()) return@withLock Settled(0, emptySet(), refused)
        // Fetches the keys of keysets that appeared while offline, so ecash kept unverified is
        // checked here. One proof the mint never signed would otherwise fail the whole batch.
        for (keyset in o.wallet.refreshKeysets()) o.wallet.loadKeysetKeys(keyset.id)
        for (pending in waiting) {
            val tokenProofs = decodeToken(pending.token)?.second ?: continue
            if (tokenProofs.any { signedByMint(o, it) != true } || o.wallet.checkProofsSpent(tokenProofs).any { it }) {
                store(o, pending.copy(doubleSpent = true))
                refused += pending.id
            } else {
                live += pending
                proofs += tokenProofs
            }
        }
        val gross = proofs.sumOf { it.amount.value.toLong() }
        val fee = fee(o, proofs)
        // Dust stays pending until a later batch makes it worth more than its fee.
        if (gross <= fee) return@withLock Settled(0, emptySet(), refused)
        val options = ReceiveOptions(amounts(splitTarget(gross - fee, inventory(o))), emptyList(), emptyList(), emptyMap())
        val received = o.wallet.receiveProofs(proofs, options, null, null)
        for (pending in live) runCatching { o.db.kvRemove(KV, "pending", pending.id) }
        Settled(received.value.toLong(), live.map { it.id }.toSet(), refused)
    }

    /** What one [settle] did: sats that landed in the balance, the payments swapped, the ones the mint refused and, for the debug log, what failed. */
    class Settled(val amount: Long, val ids: Set<String>, val refused: Set<String>, val problem: String? = null)

    // endregion

    // region Recovery phrase and offline sending

    /**
     * The words that restore this wallet's ecash. Null while offline sending is on: that ecash is
     * under the device seed, which no phrase restores.
     */
    suspend fun recoveryPhrase(context: Context): List<String>? = mutex.withLock {
        if (offlineSending(context)) return@withLock null
        directory(context).mkdirs()
        mnemonic(context, Purse.PHRASE).split(" ")
    }

    /**
     * Switches offline sending and moves the ecash under the seed that goes with it. Returns the
     * sats that arrived. Needs every mint that holds ecash: the store that takes over is first
     * checked against its mint, so nothing an interrupted move already spent is offered again.
     */
    suspend fun setOfflineSending(context: Context, on: Boolean): Long {
        if (on == offlineSending(context)) return sweep(context)
        mutex.withLock {
            directory(context).mkdirs()
            // The seed first: without it there is nothing to move the ecash under.
            mnemonic(context, if (on) Purse.DEVICE else Purse.PHRASE)
            for (mint in mints(context)) {
                val current = open(context, mint)
                val next = other(context, mint)
                if (unspent(current).isEmpty() && next?.let { unspent(it).isEmpty() } != false) continue
                if (!reachable(mint, 6_000)) throw WalletException("switching needs the internet: ${android.net.Uri.parse(mint).host} did not answer")
                if (next != null) reconcile(next, current)
            }
            val marker = File(directory(context), "offline")
            if (if (on) !marker.createNewFile() else !marker.delete()) throw WalletException("could not switch offline sending")
        }
        val moved = sweep(context)
        // The stores under this seed may not have every mint's keys yet; offline receiving needs them.
        runCatching { refreshMintKeys(context) }
        return moved
    }

    /** Moves ecash left under the other seed to the active one, at every mint in reach. */
    suspend fun sweep(context: Context): Long {
        var moved = 0L
        for (mint in mints(context)) {
            val waiting = runCatching { mutex.withLock { other(context, mint)?.let { unspent(it).isNotEmpty() } } }.getOrNull() ?: false
            if (!waiting || !reachable(mint, 6_000)) continue
            moved += runCatching { mutex.withLock { other(context, mint)?.let { sweep(it, open(context, mint)) } } }.getOrNull() ?: 0
        }
        return moved
    }

    /**
     * The wallet library's restore marks everything the mint has not seen spent as spendable, also
     * the ecash in a token this wallet handed out. Those proofs keep their state.
     */
    private suspend fun rescan(o: Opened) {
        val held = o.db.getProofs(null, null, outside, null)
        // It works in batches: one that fails leaves the batches before it behind.
        try { o.wallet.restore() } finally {
            for ((state, group) in held.groupBy { it.state }) o.db.updateProofsState(group.map { it.y }, state)
        }
    }

    /** Settles with the mints what is open: swaps that were cut short and handed-out tokens that were claimed. */
    suspend fun recover(context: Context) {
        for (mint in mints(context)) runCatching {
            val open = mutex.withLock { open(context, mint).let { unfinished(it) || it.db.getProofs(null, null, outside, null).isNotEmpty() } }
            if (!open || !reachable(mint, 6_000)) return@runCatching
            moving { open(context, mint).let { if (unfinished(it)) recover(it) else forgetSpent(it, outside) } }
        }
    }

    /** Fetches the ecash of a swap that was cut short: signed by the mint, never stored here. */
    private suspend fun recover(o: Opened) {
        rescanned(o)
        // The mint signs the change of a Lightning payment only when that ends.
        if (o.db.getMeltQuotes().none { it.state == QuoteState.PENDING }) o.db.kvRemove(KV, "unfinished", "swap")
    }

    /** Sats a [rescan] added to the balance, with a history line for them. */
    private suspend fun rescanned(o: Opened): Long {
        // What the wallet gained: the mint also reports the ecash that was here already.
        val before = balance(o)
        rescan(o)
        forgetSpent(o, outside + ProofState.UNSPENT)
        val gained = maxOf(balance(o) - before, 0)
        if (gained > 0) record(o, Entry(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), "restored", gained, o.mint))
        return gained
    }

    /**
     * The unspent proofs of [store] that the mint has not seen spent. The spent ones are the inputs
     * of a move that finished at the mint but not here: they are dropped, once [counterpart] has
     * fetched that move's outputs from the mint.
     */
    private suspend fun reconcile(store: Opened, counterpart: Opened): List<ProofInfo> {
        val infos = unspent(store)
        // Batches: a mint caps the proofs of one request.
        val gone = infos.chunked(100).flatMap { batch ->
            val spent = counterpart.wallet.checkProofsSpent(batch.map { it.proof })
            batch.filterIndexed { index, _ -> spent[index] }
        }
        if (gone.isEmpty()) return infos
        rescan(counterpart)
        store.db.updateProofs(emptyList(), gone.map { it.y })
        return unspent(store)
    }

    /**
     * The active wallet swaps the other store's proofs at the mint, as it does with received ecash.
     * Nothing is copied or deleted before that swap: until it is done the ecash is in [from],
     * afterwards in [to]. A swap that was cut short is picked up by [reconcile] on the next run.
     */
    private suspend fun sweep(from: Opened, to: Opened): Long {
        var moved = 0L
        for (batch in reconcile(from, to).chunked(100)) {
            val proofs = batch.map { it.proof }
            val gross = proofs.sumOf { it.amount.value.toLong() }
            val fee = fee(to, proofs)
            // Dust stays where it is: swapping it would cost more than it is worth.
            if (gross <= fee) continue
            val options = ReceiveOptions(amounts(splitTarget(gross - fee, inventory(to))), emptyList(), emptyList(), emptyMap())
            moved += to.wallet.receiveProofs(proofs, options, null, null).value.toLong()
            from.db.updateProofs(emptyList(), batch.map { it.y })
        }
        return moved
    }

    /**
     * Looks up the ecash the mints still know under a recovery phrase. A different phrase replaces
     * this wallet's, which is only allowed while the wallet holds nothing. Returns sats found.
     */
    suspend fun restore(context: Context, phrase: String): Long = moving {
        val words = phrase.lowercase().trim().split(Regex("\\s+")).joinToString(" ")
        if (runCatching { mnemonicToEntropy(words) }.isFailure) throw WalletException("this is not a recovery phrase")
        if (offlineSending(context)) throw WalletException("turn offline sending off first")
        directory(context).mkdirs()
        if (words != mnemonic(context, Purse.PHRASE)) {
            for (o in every(context)) {
                if (holds(context, o)) throw WalletException("this wallet holds ecash under its own phrase: spend it first")
            }
            saveSeed(context, Purse.PHRASE, words)
            opened.clear()
        }
        var found = 0L
        for (mint in mints(context)) {
            if (!reachable(mint, 6_000)) continue
            found += rescanned(open(context, mint))
        }
        found
    }

    // endregion

    // region Panic wipe

    /**
     * Before a panic wipe, which leaves the whole wallet alone (KeepList). Waits for a swap under way, so
     * the restart after the wipe does not cut it short, and brings in what early versions kept outside
     * the wallet's own files: the seed and the mint.
     */
    suspend fun prepareForPanic(context: Context) = mutex.withLock {
        if (!exists(context)) return@withLock
        runCatching { mnemonic(context, Purse.PHRASE) }
        mints(context).takeIf { it.isNotEmpty() }?.let { storeMints(context, it) }
        Unit
    }

    // endregion
}
