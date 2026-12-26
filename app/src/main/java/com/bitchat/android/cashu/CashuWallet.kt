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
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.cashudevkit.Amount
import org.cashudevkit.CurrencyUnit
import org.cashudevkit.Id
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

    private class Opened(val wallet: Wallet, val db: WalletDatabase, val mint: String)

    private val mutex = Mutex()
    private val opened = HashMap<String, Opened>()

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
        val o = mutex.withLock { open(context, mint) }
        try {
            for (keyset in o.wallet.refreshKeysets()) o.wallet.loadKeysetKeys(keyset.id)
        } catch (e: Exception) {
            throw WalletException("this mint did not answer")
        }
        storeMints(context, mints(context) + mint)
        return mint
    }

    /** Removes a mint that holds nothing. Its database stays on disk, empty. */
    suspend fun removeMint(context: Context, url: String) = mutex.withLock {
        val mint = canonical(url)
        if (unspent(open(context, mint)).isNotEmpty()) throw WalletException("this mint still holds ecash")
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
        val wallet = Wallet(mint, CurrencyUnit.Sat, mnemonic, customWalletStore(db), WalletConfig(null))
        return Opened(wallet, db, mint).also { opened[mint] = it }
    }

    private fun all(context: Context): List<Opened> = mints(context).map { open(context, it) }

    private suspend fun balance(o: Opened): Long = unspent(o).sumOf { it.proof.amount.value.toLong() }

    private suspend fun unspent(o: Opened): List<ProofInfo> =
        o.db.getProofs(MintUrl(o.mint), CurrencyUnit.Sat, listOf(ProofState.UNSPENT), null)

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
        // bitchat's client, which goes through Tor while bitchat is set to use it. No pooled connections:
        // one that died with the last network would be reused and time out, so the mint would look offline.
        val client = OkHttpProvider.httpClient().newBuilder().followRedirects(false)
            .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.SECONDS)).build()
        // Asked directly: a wallet-library refresh is no liveness check, newer versions answer from their cache.
        val request = Request.Builder().url("$mint/v1/info").build()
        // Not a child of the caller: a resolver stuck in DNS must not hold the answer past the deadline.
        val answer = CoroutineScope(Dispatchers.IO).async {
            tor.awaitSelectedRoute(limit) && runCatching {
                client.newCall(request).apply { timeout().timeout(limit, TimeUnit.MILLISECONDS) }.execute()
                    .use { it.isSuccessful && JSONObject(it.body.string()).length() > 0 }
            }.getOrDefault(false)
        }
        return (withTimeoutOrNull(limit) { answer.await() } ?: false).also { probes[mint] = android.os.SystemClock.elapsedRealtime() to it }
    }

    /** Returns a bolt11 invoice at [mint]; paying it lets [claimFunding] mint the ecash. */
    suspend fun fundingInvoice(context: Context, amount: Long, mint: String = defaultMint(context)): String = mutex.withLock {
        open(context, mint).wallet.mintQuote(PaymentMethod.Bolt11, Amount(amount.toULong()), null, null).request
    }

    /** Mints every paid funding invoice. Returns sats minted. */
    suspend fun claimFunding(context: Context): Long = mutex.withLock {
        var minted = 0L
        for (o in all(context)) {
            for (quote in runCatching { o.db.getMintQuotes() }.getOrDefault(emptyList())) {
                if (canonical(quote.mintUrl.url) != o.mint) continue
                val state = runCatching { o.wallet.checkMintQuote(quote.id).state }.getOrDefault(quote.state)
                val amount = quote.amount?.value?.toLong()
                if (state == QuoteState.PAID && amount != null) {
                    val got = runCatching { o.wallet.mint(quote.id, SplitTarget.None, null) }.getOrNull() ?: continue
                    val sum = got.sumOf { it.amount.value.toLong() }
                    minted += sum
                    record(o, Entry(quote.id, System.currentTimeMillis(), "topup", sum, o.mint))
                }
                if (state == QuoteState.ISSUED || state == QuoteState.PAID || quote.expiry.toLong() < System.currentTimeMillis() / 1000) {
                    runCatching { o.db.removeMintQuote(quote.id) }
                }
            }
        }
        minted
    }

    // endregion

    // region History

    private suspend fun record(o: Opened, entry: Entry) {
        val json = JSONObject().put("id", entry.id).put("time", entry.time).put("kind", entry.kind).put("amount", entry.amount)
            .putOpt("peer", entry.peer).putOpt("token", entry.token)
        runCatching { o.db.kvWrite(KV, "history", "%013d-%s".format(entry.time, entry.id.take(40)), json.toString().toByteArray()) }
    }

    /** Newest first. Older lines than the last [HISTORY_LIMIT] per mint are dropped. */
    suspend fun history(context: Context): List<Entry> = mutex.withLock {
        all(context).flatMap { o ->
            val keys = runCatching { o.db.kvList(KV, "history") }.getOrDefault(emptyList()).sorted()
            for (old in keys.dropLast(HISTORY_LIMIT)) runCatching { o.db.kvRemove(KV, "history", old) }
            keys.takeLast(HISTORY_LIMIT).mapNotNull { key ->
                runCatching {
                    val json = JSONObject(String(o.db.kvRead(KV, "history", key)!!))
                    Entry(json.getString("id"), json.getLong("time"), json.getString("kind"), json.getLong("amount"), o.mint,
                        json.optString("peer").ifEmpty { null }, json.optString("token").ifEmpty { null })
                }.getOrNull()
            }
        }.sortedByDescending { it.time }
    }

    // endregion

    // region Bearer tokens and Lightning

    /**
     * A bearer token worth [amount] from [mint]. Asks the mint for change when the exact amount is
     * not at hand. [peer]: who it is for, named in the history.
     */
    suspend fun createToken(context: Context, amount: Long, mint: String = defaultMint(context), peer: String? = null): String = mutex.withLock {
        if (amount <= 0) throw WalletException("enter an amount")
        val o = open(context, mint)
        val token = try {
            val prepared = o.wallet.prepareSend(Amount(amount.toULong()), SendOptions(null, null, SplitTarget.None, SendKind.OnlineExact, false, false, null, emptyMap()))
            // Whoever claims the token pays the mint's fee: one the fee eats can be neither claimed nor taken back.
            if (runCatching { fee(o, prepared.proofs()) }.getOrDefault(0) >= amount) {
                runCatching { prepared.cancel() }
                throw WalletException("too small: this mint's fee would take all of it")
            }
            prepared.confirm(null).encode()
        } catch (e: WalletException) {
            throw e
        } catch (e: Exception) {
            throw WalletException(if (unspent(o).sumOf { it.proof.amount.value.toLong() } < amount) "not enough ecash at this mint" else "the mint has to make change for this amount and did not answer")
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

    /** Remembers [token] for the next sync, or forgets it when [mint] is null. */
    fun owe(context: Context, token: String, mint: String?) {
        val rest = owed(context).filterKeys { it != token }.map { "${it.value} ${it.key}" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet("takeback", (rest + listOfNotNull(mint?.let { "$it $token" })).toSet()).commit()
    }

    /** Swaps a bearer token into the wallet. Needs the token's mint. Returns sats received after the mint's fee. */
    suspend fun receiveToken(context: Context, text: String, from: String? = null): Long = mutex.withLock {
        val token = runCatching { Token.decode(text.trim().removePrefix("cashu:")) }.getOrNull() ?: throw WalletException("this is not a Cashu token")
        if (token.unit() != CurrencyUnit.Sat) throw WalletException("only sat ecash is supported")
        val mint = canonical(token.mintUrl().url)
        if (mint !in mints(context)) throw UnknownMintException(mint)
        val o = open(context, mint)
        val options = ReceiveOptions(SplitTarget.None, emptyList(), emptyList(), emptyMap())
        val received = try {
            o.wallet.receive(token, options).value.toLong()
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
    suspend fun payLightning(context: Context, quote: LightningQuote): Long = mutex.withLock {
        val o = open(context, quote.mint)
        val paid = try {
            o.wallet.prepareMelt(quote.id).confirm()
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
        val held = o.db.getProofs(null, null, listOf(ProofState.PENDING, ProofState.RESERVED, ProofState.PENDING_SPENT), null)
        o.wallet.restore()
        for ((state, group) in held.groupBy { it.state }) o.db.updateProofsState(group.map { it.y }, state)
    }

    /**
     * Looks up the ecash the mints still know under a recovery phrase. A different phrase replaces
     * this wallet's, which is only allowed while the wallet holds nothing. Returns sats found.
     */
    suspend fun restore(context: Context, phrase: String): Long = mutex.withLock {
        val words = phrase.lowercase().trim().split(Regex("\\s+")).joinToString(" ")
        if (runCatching { mnemonicToEntropy(words) }.isFailure) throw WalletException("this is not a recovery phrase")
        directory(context).mkdirs()
        if (words != mnemonic(context)) {
            for (o in all(context)) {
                if (unspent(o).isNotEmpty()) throw WalletException("this wallet holds ecash under its own phrase: spend it first")
            }
            saveSeed(context, words)
            opened.clear()
        }
        var found = 0L
        for (mint in mints(context)) {
            if (!reachable(mint, 6_000)) continue
            val o = open(context, mint)
            // What the wallet gained: the mint also reports the ecash that was here already.
            val before = balance(o)
            rescan(o)
            val gained = balance(o) - before
            if (gained > 0) record(o, Entry(java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), "restored", gained, mint))
            found += maxOf(gained, 0)
        }
        found
    }

    // endregion

    // region Panic wipe

    private fun scrubMarker(context: Context) = File(directory(context), "scrub")

    /** A scrub is owed: set before a panic wipe starts, so one that was cut short runs again. */
    fun markScrub(context: Context) {
        if (exists(context)) runCatching { scrubMarker(context).createNewFile() }
    }

    fun scrubOwed(context: Context): Boolean = scrubMarker(context).exists()

    /** A token this wallet made is still its ecash until someone claims it. */
    private suspend fun unclaimed(o: Opened, token: String): Boolean = runCatching {
        val proofs = Token.decode(token).proofs(o.db.getMintKeysets(MintUrl(o.mint)).orEmpty())
        o.db.getProofsByYs(proofs.map { PublicKey(proofY(it)) }).any { it.state != ProofState.SPENT }
    }.getOrDefault(false)

    /**
     * Removes what tells how the wallet was used and keeps the ecash: the seed, unspent proofs,
     * top-ups that may still be paid and tokens nobody claimed yet.
     */
    // shortcut: rows are deleted through the wallet library, so their bytes stay in the database
    // file's free pages until SQLite reuses them, and databases of removed mints are not visited.
    // Upgrade to a rewrite of the files if the wipe must hold against forensic recovery.
    suspend fun scrub(context: Context) = mutex.withLock {
        val keep = mutableListOf<String>()
        // A wallet that cannot be opened now is left alone, marker included: it is scrubbed when it can.
        val wallets = runCatching { all(context) }.getOrNull() ?: return@withLock
        for (o in wallets) {
            var holds = runCatching { unspent(o).isNotEmpty() }.getOrDefault(true)
            for (key in runCatching { o.db.kvList(KV, "history") }.getOrDefault(emptyList())) {
                val token = runCatching { JSONObject(String(o.db.kvRead(KV, "history", key)!!)) }.getOrNull()
                    ?.takeIf { it.optString("kind") == "token" }?.optString("token").orEmpty()
                if (token.isNotEmpty() && unclaimed(o, token)) holds = true else runCatching { o.db.kvRemove(KV, "history", key) }
            }
            for (transaction in runCatching { o.db.listTransactions(null, null, null) }.getOrDefault(emptyList())) {
                runCatching { o.db.removeTransaction(transaction.id) }
            }
            val now = System.currentTimeMillis() / 1000
            for (quote in runCatching { o.db.getMintQuotes() }.getOrDefault(emptyList())) {
                if (quote.state == QuoteState.ISSUED || quote.expiry.toLong() < now) runCatching { o.db.removeMintQuote(quote.id) } else holds = true
            }
            // A Lightning payment under way keeps its quote: its change still has to come back.
            for (quote in runCatching { o.db.getMeltQuotes() }.getOrDefault(emptyList())) {
                if (quote.state != QuoteState.PENDING) runCatching { o.db.removeMeltQuote(quote.id) }
            }
            runCatching {
                val spent = o.db.getProofs(null, null, listOf(ProofState.SPENT), null)
                if (spent.isNotEmpty()) o.db.updateProofs(emptyList(), spent.map { it.y })
            }
            if (holds && o.mint !in keep) keep += o.mint
        }
        // Mints that hold nothing say where the user has been.
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        (if (keep.isEmpty()) preferences.remove("mints") else preferences.putString("mints", JSONArray(keep).toString())).commit()
        probes.clear()
        scrubMarker(context).delete()
        Unit
    }

    // endregion
}
