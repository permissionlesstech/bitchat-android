package com.bitchat.android.ui.wallet

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitchat.android.R
import com.bitchat.android.cashu.CashuPayments
import com.bitchat.android.cashu.CashuPreview
import com.bitchat.android.cashu.CashuWallet
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** State and actions of the wallet screen. Every wallet call runs off the main thread. */
@HiltViewModel
class WalletViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val payments: CashuPayments
) : ViewModel() {

    /** The outcome of an action. A [good] one shows with a checkmark. */
    data class Notice(val text: String, val good: Boolean = false)

    data class State(
        val summary: CashuWallet.Summary? = null,
        val history: List<CashuWallet.Entry> = emptyList(),
        val syncing: Boolean = false,
        /** A sheet action is running. */
        val busy: Boolean = false,
        /** Outcome of the last action, shown once. */
        val notice: Notice? = null,
        val invoice: String? = null,
        val token: String? = null,
        val quote: CashuWallet.LightningQuote? = null,
        /** A token whose mint the wallet does not hold yet: mint to the token. */
        val unknownMint: Pair<String, String>? = null,
        val offline: Boolean = false,
        /** The recovery phrase, only while its sheet shows it. */
        val phrase: List<String>? = null
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var polling: Job? = null

    /** The nearby payment engine's state, shown as it is. */
    val asking = payments.asking
    val offers = payments.offers
    val paying = payments.paying

    /** The sheet a debug preview opens the wallet on. */
    val preview: String? get() = CashuPreview.sheet.value

    init {
        refresh()
        sync()
        // A payment that ended while the wallet is open: its words are the notice, and the balance changed.
        viewModelScope.launch {
            payments.paying.drop(1).collect { paying ->
                val outcome = paying?.outcome ?: return@collect
                load()
                _state.update { it.copy(notice = Notice(outcome.words, outcome.good)) }
            }
        }
        viewModelScope.launch {
            payments.asking.drop(1).collect { asking ->
                val received = asking?.received ?: return@collect
                load()
                val words = context.getString(CashuPayments.arrived(asking.kept), CashuWallet.sats(received), asking.payer.orEmpty())
                _state.update { it.copy(notice = Notice(words, asking.kept != "uncounted")) }
            }
        }
    }

    init {
        // Ecash that settled on its own, after the network returned.
        viewModelScope.launch {
            payments.settledLater.collect { settled ->
                load()
                if (settled.amount > 0) _state.update { it.copy(notice = Notice(context.getString(R.string.wallet_settled, settled.amount), true)) }
            }
        }
    }

    /** The wallet screen closed: a preview's made-up state goes with it. */
    fun endPreview() {
        if (preview != null) {
            CashuPreview.end()
            payments.asking.value = null
            payments.offers.value = emptyList()
            payments.paying.value = null
        }
    }

    val nickname: String get() = com.bitchat.android.services.NicknameProvider.getNickname(context, "")
    fun bluetoothOn(): Boolean = preview != null || payments.bluetoothOn()
    fun ask(amount: Long?) = payments.ask(amount)
    fun stopAsking() = payments.stopAsking()
    fun mismatch() = payments.mismatch()
    fun select(id: String) { clearNotice(); payments.select(id) }
    fun confirm() = payments.confirm()
    fun stop() = payments.stop()
    fun leave() = payments.leave()
    fun send(amount: Long) = payments.send(amount)

    private fun refresh() = viewModelScope.launch(Dispatchers.IO) { load() }

    private suspend fun load() = withContext(Dispatchers.IO) {
        val summary = runCatching { CashuWallet.summary(context) }.getOrNull() ?: return@withContext
        val history = runCatching { CashuWallet.history(context) }.getOrDefault(emptyList())
        _state.update { it.copy(summary = summary, history = history, offline = CashuWallet.offlineSending(context)) }
    }

    fun sync() {
        if (_state.value.syncing) return
        _state.update { it.copy(syncing = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val synced = payments.sync()
            load()
            _state.update {
                it.copy(syncing = false, notice = when {
                    synced.minted > 0 -> Notice(context.getString(R.string.wallet_topped_up, synced.minted), true)
                    synced.settled > 0 -> Notice(context.getString(R.string.wallet_settled, synced.settled), true)
                    else -> it.notice
                })
            }
        }
    }

    /** Runs one sheet action; a failure becomes the notice. */
    private fun act(block: suspend () -> State.() -> State) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val change = runCatching { block() }.getOrElse { error -> { copy(notice = Notice(error.message ?: "wallet error")) } }
            load()
            _state.update { it.change().copy(busy = false) }
        }
    }

    fun createInvoice(amount: Long, mint: String) = act {
        val invoice = CashuWallet.fundingInvoice(context, amount, mint)
        polling?.cancel()
        // Mints the ecash as soon as the invoice is paid, while its sheet is open.
        polling = viewModelScope.launch(Dispatchers.IO) {
            while (_state.value.invoice != null || _state.value.busy) {
                delay(3_000)
                val minted = runCatching { CashuWallet.claimFunding(context) }.getOrDefault(0)
                if (minted > 0) {
                    load()
                    _state.update { it.copy(invoice = null, notice = Notice(context.getString(R.string.wallet_topped_up, minted), true)) }
                }
            }
        }
        return@act { copy(invoice = invoice) }
    }

    fun claim(token: String) = act {
        try {
            val received = CashuWallet.receiveToken(context, token)
            payments.takenBack(token)
            return@act { copy(unknownMint = null, notice = Notice(context.getString(R.string.wallet_claimed, received), true)) }
        } catch (e: CashuWallet.UnknownMintException) {
            return@act { copy(unknownMint = e.mint to token) }
        }
    }

    /** The user chose to trust the mint of a token they pasted. */
    fun addMintAndClaim() {
        val (mint, token) = _state.value.unknownMint ?: return
        act {
            CashuWallet.addMint(context, mint)
            val received = CashuWallet.receiveToken(context, token)
            payments.takenBack(token)
            return@act { copy(unknownMint = null, notice = Notice(context.getString(R.string.wallet_claimed, received), true)) }
        }
    }

    fun createToken(amount: Long, mint: String) = act {
        val token = CashuWallet.createToken(context, amount, mint)
        return@act { copy(token = token) }
    }

    fun quote(invoice: String, mint: String) = act {
        val quote = CashuWallet.lightningQuote(context, invoice, mint)
        return@act { copy(quote = quote) }
    }

    fun payQuote() {
        val quote = _state.value.quote ?: return
        act {
            val spent = CashuWallet.payLightning(context, quote)
            return@act { copy(quote = null, notice = Notice(context.getString(R.string.wallet_paid, spent), true)) }
        }
    }

    fun addMint(url: String) = act {
        CashuWallet.addMint(context, url)
        return@act { copy(notice = Notice(context.getString(R.string.wallet_mint_added), true)) }
    }

    fun removeMint(url: String) = act {
        CashuWallet.removeMint(context, url)
        return@act { this }
    }

    fun makeDefault(url: String) = act {
        CashuWallet.useMint(context, url)
        return@act { this }
    }

    fun showPhrase() = act {
        val phrase = CashuWallet.recoveryPhrase(context)
        return@act { copy(phrase = phrase) }
    }

    fun restore(words: String) = act {
        val found = CashuWallet.restore(context, words)
        return@act { copy(notice = if (found > 0) Notice(context.getString(R.string.wallet_restored, found), true) else Notice(context.getString(R.string.wallet_restored_nothing))) }
    }

    fun setOffline(on: Boolean) = act {
        val moved = CashuWallet.setOfflineSending(context, on)
        return@act { copy(notice = Notice(context.getString(if (on) R.string.wallet_offline_now_on else R.string.wallet_offline_now_off) + if (moved > 0) " · " + context.getString(R.string.wallet_moved, moved) else "", true)) }
    }

    /** A sheet closed: drop what it was showing. */
    fun clearSheet() {
        polling?.cancel()
        _state.update { it.copy(invoice = null, token = null, quote = null, unknownMint = null, phrase = null) }
    }

    fun clearNotice() = _state.update { it.copy(notice = null) }
}
