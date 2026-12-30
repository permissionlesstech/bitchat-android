package com.bitchat.android.cashu

import android.content.Context
import android.system.Os
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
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
 * Multi-mint Cashu wallet on top of CDK (one database per mint). The ecash is kept under the
 * recovery phrase, which the user can write down and restore from.
 */
object CashuWallet {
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

    data class Summary(val balance: Long, val mints: List<MintBalance> = emptyList())

    /** [restorer]: the same wallet for the library's restore only, see [CounterKeeper]. */
    private class Opened(val wallet: Wallet, val restorer: Wallet, val db: WalletDatabase, val mint: String)

    /**
     * The library's restore adds what it found to the counter that new ecash is derived from, where it
     * should raise the counter to it. Every restore would leave a gap, and after 300 unused numbers a
     * restore stops looking: later ecash could not be recovered, not even from the phrase.
     */
    internal class CounterKeeper(private val db: WalletDatabase) : WalletDatabase by db {
        override suspend fun incrementKeysetCounter(keysetId: Id, count: UInt): UInt {
            val now = db.incrementKeysetCounter(keysetId, 0u)
            return if (count > now) db.incrementKeysetCounter(keysetId, count - now) else now
        }
    }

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

    /** Adds a mint once it has answered with its keys. */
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
        if (holds(context, open(context, mint))) throw WalletException("this mint still holds ecash, a token nobody claimed or a payment under way")
        storeMints(context, mints(context).filter { it != mint })
        opened.remove(mint)
        Unit
    }

    private fun directory(context: Context) = File(context.noBackupFilesDir, "cashu")

    /** True once the wallet has been used; nothing touches the mint or disk before that. */
    fun exists(context: Context): Boolean = directory(context).exists()

    // region Seed

    private fun seedFile(context: Context) = File(directory(context), "seed-phrase")

    /** Seals the seed. The panic wipe keeps this key and the wallet's files: the ecash outlives a panic. */
    private fun seedKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KeepList.CASHU_SEED_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KeepList.CASHU_SEED_KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private fun storedSeed(context: Context): String? {
        val file = seedFile(context)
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

    private fun saveSeed(context: Context, words: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, seedKey()) }
        val file = seedFile(context)
        val fresh = File(file.path + ".new").apply { writeBytes(cipher.iv + cipher.doFinal(words.toByteArray())) }
        // Read back: ecash under a seed that was not kept could never be restored.
        if (!fresh.renameTo(file) || storedSeed(context) != words) throw WalletException("the wallet's seed could not be stored")
    }

    private fun mnemonic(context: Context): String {
        storedSeed(context)?.let { return it }
        // The one seed of wallets from before the recovery phrase becomes the phrase.
        val legacy = SecureIdentityStateManager(context).getSecureValue("cashu_mnemonic")
        return (legacy ?: generateMnemonic()).also { saveSeed(context, it) }
    }

    // endregion

    private fun file(context: Context, mint: String): File {
        val uri = android.net.Uri.parse(mint)
        // A mint at the root of its host keeps the file name single-mint wallets used.
        val name = (uri.host ?: "mint") + uri.path.orEmpty().replace(Regex("[^A-Za-z0-9]+"), "_").trimEnd('_')
        return File(directory(context), "wallet-$name.sqlite")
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

    private fun open(context: Context, mint: String): Opened {
        route()
        opened[mint]?.let { return it }
        directory(context).mkdirs()
        val mnemonic = mnemonic(context)
        val db = createWalletDb(WalletDbBackend.Sqlite(file(context, mint).path))
        fun wallet(store: WalletDatabase) = Wallet(mint, CurrencyUnit.Sat, mnemonic, customWalletStore(store), WalletConfig(null))
        return Opened(wallet(db), wallet(CounterKeeper(db)), db, mint).also { opened[mint] = it }
    }

    private fun all(context: Context): List<Opened> = mints(context).map { open(context, it) }

    private suspend fun balance(o: Opened): Long = unspent(o).sumOf { it.proof.amount.value.toLong() }

    private suspend fun unspent(o: Opened): List<ProofInfo> =
        o.db.getProofs(MintUrl(o.mint), CurrencyUnit.Sat, listOf(ProofState.UNSPENT), null)

    /**
     * Whether money could still come from [o]: ecash, a token nobody claimed, a payment under way or an
     * invoice that can be paid. The mint is asked first; what it cannot answer counts as held.
     */
    private suspend fun holds(context: Context, o: Opened): Boolean {
        val answers = reachable(o.mint)
        if (answers) runCatching { if (unfinished(o)) recover(o) else forgetSpent(o, outside) }
        if (unfinished(o) || o.db.getProofs(null, null, outside + ProofState.UNSPENT, null).isNotEmpty() || o.mint in owed(context).values) return true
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
        val balances = all(context).map { MintBalance(it.mint, balance(it)) }
        Summary(balances.sumOf { it.balance }, balances)
    }

    private val probes = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()

    /**
     * Whether the mint answers within [ms], or within four times that through Tor, where a new
     * circuit alone takes a few seconds. A slow or captive network counts as offline. The answer
     * is reused for 10 seconds, so a peer asking repeatedly cannot make this device poll the mint.
     */
    suspend fun reachable(mint: String, ms: Long = 2000): Boolean {
        probes[mint]?.let { (at, answer) -> if (android.os.SystemClock.elapsedRealtime() - at <= 10_000) return answer }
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
        return (withTimeoutOrNull(limit) { answer.await() } ?: false).also { probes[mint] = android.os.SystemClock.elapsedRealtime() to it }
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

    /** Mints every paid funding invoice. Returns sats minted. */
    suspend fun claimFunding(context: Context): Long {
        var minted = 0L
        for (mint in mints(context)) {
            // Probed without holding the wallet: a mint out of reach must not stall everything else.
            if (mutex.withLock { mintQuotes(open(context, mint)) }.isEmpty() || !reachable(mint, 6_000)) continue
            minted += moving { mintQuotes(open(context, mint)).sumOf { claim(open(context, mint), it) } }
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
        all(context).flatMap { o ->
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
        val o = open(context, mint)
        for (key in runCatching { o.db.kvList(KV, "history") }.getOrDefault(emptyList())) {
            val json = runCatching { JSONObject(String(o.db.kvRead(KV, "history", key)!!)) }.getOrNull() ?: continue
            if (json.optString("token") != token) continue
            json.put("kind", "sent").remove("token")
            runCatching { o.db.kvWrite(KV, "history", key, json.toString().toByteArray()) }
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
        val options = ReceiveOptions(SplitTarget.None, emptyList(), emptyList(), emptyMap())
        val received = try {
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

    /** A payment request names at most this many mints. */
    const val MAX_REQUEST_MINTS = 8

    private suspend fun fee(o: Opened, proofs: List<Proof>): Long =
        (proofs.groupBy { it.keysetId }.entries.sumOf { (keyset, group) ->
            // Cached keyset first: the wallet call can wait on the mint.
            val ppk = runCatching { o.db.getKeysetById(Id(keyset))?.inputFeePpk }.getOrNull() ?: o.wallet.getKeysetFeesById(keyset)
            group.size * ppk.toLong()
        } + 999) / 1000

    // region Recovery phrase

    /** The words that restore this wallet's ecash. */
    suspend fun recoveryPhrase(context: Context): List<String> = mutex.withLock {
        directory(context).mkdirs()
        mnemonic(context).split(" ")
    }

    /**
     * The wallet library's restore marks everything the mint has not seen spent as spendable, also
     * the ecash in a token this wallet handed out. Those proofs keep their state.
     */
    private suspend fun rescan(o: Opened) {
        val held = o.db.getProofs(null, null, outside, null)
        // It works in batches: one that fails leaves the batches before it behind.
        try { o.restorer.restore() } finally {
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
     * Looks up the ecash the mints still know under a recovery phrase. A different phrase replaces
     * this wallet's, which is only allowed while the wallet holds nothing. Returns sats found.
     */
    suspend fun restore(context: Context, phrase: String): Long = moving {
        val words = phrase.lowercase().trim().split(Regex("\\s+")).joinToString(" ")
        if (runCatching { mnemonicToEntropy(words) }.isFailure) throw WalletException("this is not a recovery phrase")
        directory(context).mkdirs()
        if (words != mnemonic(context)) {
            for (o in all(context)) {
                if (holds(context, o)) throw WalletException("this wallet holds ecash under its own phrase: spend it first")
            }
            saveSeed(context, words)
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
        runCatching { mnemonic(context) }
        mints(context).takeIf { it.isNotEmpty() }?.let { storeMints(context, it) }
        Unit
    }

    // endregion
}
