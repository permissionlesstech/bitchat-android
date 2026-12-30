package com.bitchat.android.ui.wallet

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.cashu.CashuPayments
import com.bitchat.android.cashu.CashuWallet
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.hotspot.QrCodeGenerator
import com.bitchat.android.ui.AboutCardShape
import com.bitchat.android.ui.AboutHorizontalPadding
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.SheetDestructiveButton
import com.bitchat.android.ui.SheetRowHorizontal
import com.bitchat.android.ui.SheetRowVertical
import com.bitchat.android.ui.SheetSectionLabel
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

private enum class WalletSheet { Receive, Send, AddMint, Phrase, Offline }
private enum class Rail { Lightning, Ecash, Nearby }

private fun sats(amount: Long): String = CashuWallet.sats(amount)
private fun host(mint: String): String = Uri.parse(mint).host ?: mint

/**
 * What pasted text means as a token, invoice or mint address: line breaks from mails and chats and
 * a `cashu:` / `lightning:` link prefix are not part of it.
 */
internal fun pasted(text: String): String {
    val clean = text.filterNot(Char::isWhitespace)
    val scheme = listOf("cashu://", "cashu:", "lightning://", "lightning:").firstOrNull { clean.startsWith(it, ignoreCase = true) }
    return clean.drop(scheme?.length ?: 0)
}

/**
 * The wallet: one balance over all mints, receive and send over Lightning or as an ecash token,
 * or to and from a person nearby, the mints, and what happened. Offline sending is switched here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WalletScreen(
    onDismiss: () -> Unit,
    viewModel: WalletViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    var sheet by rememberSaveable {
        mutableStateOf(when (viewModel.preview) { "receive" -> WalletSheet.Receive; "send" -> WalletSheet.Send; else -> null })
    }
    DisposableEffect(Unit) { onDispose { viewModel.endPreview() } }
    var openMint by rememberSaveable { mutableStateOf<String?>(null) }
    var openToken by rememberSaveable { mutableStateOf<String?>(null) }
    val summary = state.summary
    val mints = summary?.mints.orEmpty()
    val noMint = summary != null && mints.isEmpty()
    val waiting = summary?.waiting.orEmpty().associateBy { it.id }
    val refused = summary?.doubleSpent.orEmpty().map { it.id }.toSet()

    fun closeSheet() {
        sheet = null
        openToken = null
        viewModel.clearSheet()
    }

    BitchatScreenContainer {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 72.dp, bottom = 32.dp)
        ) {
            item(key = "balance") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = AboutHorizontalPadding, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = sats(summary?.balance ?: 0),
                            fontFamily = BitchatFontFamily, fontSize = 44.sp, fontWeight = FontWeight.Bold,
                            color = colorScheme.primary, modifier = Modifier.alignByBaseline()
                        )
                        Text(
                            text = " " + stringResource(R.string.wallet_unit),
                            fontFamily = BitchatFontFamily, fontSize = 16.sp,
                            color = colorScheme.onSurfaceVariant, modifier = Modifier.alignByBaseline()
                        )
                    }
                    if ((summary?.pending ?: 0) > 0) Caption(stringResource(R.string.wallet_pending, summary!!.pending), colorScheme.onSurfaceVariant)
                    if ((summary?.unconfirmed ?: 0) > 0) Caption(stringResource(R.string.wallet_unconfirmed, summary!!.unconfirmed), palette.accentOrange)
                    if ((summary?.moving ?: 0) > 0) Caption(stringResource(R.string.wallet_moving, summary!!.moving), colorScheme.onSurfaceVariant)
                    state.notice?.takeIf { sheet == null }?.let { Outcome(it) }
                }
            }

            item(key = "actions") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = AboutHorizontalPadding),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SheetDestructiveButton(stringResource(R.string.wallet_receive), { viewModel.clearNotice(); sheet = WalletSheet.Receive }, Modifier.weight(1f), isDestructive = false)
                    SheetDestructiveButton(stringResource(R.string.wallet_send), { viewModel.clearNotice(); sheet = WalletSheet.Send }, Modifier.weight(1f), isDestructive = false)
                }
            }

            item(key = "mints") {
                Column {
                    SheetSectionLabel(stringResource(R.string.wallet_mints))
                    Card {
                        mints.forEachIndexed { index, mint ->
                            WalletRow(
                                title = host(mint.url),
                                subtitle = if (index == 0 && mints.size > 1) stringResource(R.string.wallet_mint_default) else null,
                                trailing = sats(mint.balance),
                                onClick = { openMint = mint.url }
                            )
                            PaperDivider(startInset = SheetRowHorizontal)
                        }
                        WalletRow(title = "+ " + stringResource(R.string.wallet_add_mint), titleColor = colorScheme.primary, onClick = { viewModel.clearNotice(); sheet = WalletSheet.AddMint })
                    }
                    if (noMint) {
                        Text(
                            text = stringResource(R.string.wallet_no_mint),
                            fontFamily = BitchatFontFamily, fontSize = 12.sp, lineHeight = 17.sp, color = colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = AboutHorizontalPadding + 10.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            item(key = "backup") {
                Column {
                    SheetSectionLabel(stringResource(R.string.wallet_backup))
                    Card {
                        WalletRow(
                            title = stringResource(R.string.wallet_phrase),
                            subtitle = stringResource(if (state.offline) R.string.wallet_phrase_not_covering else R.string.wallet_phrase_subtitle),
                            onClick = { viewModel.clearNotice(); sheet = WalletSheet.Phrase }
                        )
                        PaperDivider(startInset = SheetRowHorizontal)
                        WalletRow(
                            title = stringResource(R.string.wallet_offline),
                            subtitle = stringResource(R.string.wallet_offline_subtitle),
                            trailing = stringResource(if (state.offline) R.string.wallet_on else R.string.wallet_off),
                            onClick = { viewModel.clearNotice(); sheet = WalletSheet.Offline }
                        )
                    }
                }
            }

            item(key = "activity_label") { SheetSectionLabel(stringResource(R.string.wallet_activity)) }

            if (state.history.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(R.string.wallet_empty),
                        fontFamily = BitchatFontFamily, fontSize = 12.sp, lineHeight = 17.sp, color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = AboutHorizontalPadding + 10.dp, vertical = 8.dp)
                    )
                }
            }

            items(state.history, key = { it.mint + it.id + it.time }) { entry ->
                val incoming = entry.kind in setOf("topup", "received", "claimed", "restored")
                val pending = waiting[entry.id]
                val tag = when {
                    entry.id in refused -> stringResource(R.string.wallet_state_refused)
                    pending == null -> null
                    pending.attested -> stringResource(R.string.wallet_state_pending)
                    else -> stringResource(R.string.wallet_state_unconfirmed)
                }
                val kind = stringResource(when (entry.kind) {
                    "topup" -> R.string.wallet_kind_topup
                    "sent" -> R.string.wallet_kind_sent
                    "received" -> R.string.wallet_kind_received
                    "token" -> R.string.wallet_kind_token
                    "claimed" -> R.string.wallet_kind_claimed
                    "restored" -> R.string.wallet_kind_restored
                    else -> R.string.wallet_kind_paid
                })
                WalletRow(
                    title = listOfNotNull(kind, entry.peer).joinToString(" · "),
                    subtitle = listOfNotNull(
                        tag, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(entry.time)), host(entry.mint)
                    ).joinToString(" · "),
                    trailing = (if (incoming) "+" else "−") + sats(entry.amount),
                    trailingColor = when {
                        entry.id in refused -> colorScheme.error
                        tag != null -> palette.accentOrange
                        incoming -> colorScheme.primary
                        else -> colorScheme.onSurface
                    },
                    onClick = entry.token?.let { token -> { viewModel.clearNotice(); openToken = token } },
                    modifier = Modifier.padding(horizontal = AboutHorizontalPadding - SheetRowHorizontal + 10.dp)
                )
            }
        }

        BitchatSheetTopBar(
            onClose = onDismiss,
            title = { BitchatSheetTitle(stringResource(R.string.wallet_title)) },
            actions = {
                IconButton(onClick = viewModel::sync, enabled = !state.syncing, modifier = Modifier.size(44.dp)) {
                    if (state.syncing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 1.5.dp, color = colorScheme.primary)
                    } else {
                        Icon(painterResource(R.drawable.ic_spec_sync), stringResource(R.string.wallet_sync), Modifier.size(18.dp), colorScheme.primary)
                    }
                }
            }
        )
    }

    when (sheet) {
        WalletSheet.Receive -> BitchatBottomSheet(onDismissRequest = ::closeSheet) {
            ReceiveSheet(state, mints, noMint, viewModel, onPaid = ::closeSheet)
        }
        WalletSheet.Send -> BitchatBottomSheet(onDismissRequest = ::closeSheet) {
            SendSheet(state, mints, noMint, viewModel)
        }
        WalletSheet.AddMint -> BitchatBottomSheet(onDismissRequest = ::closeSheet) {
            var url by rememberSaveable { mutableStateOf("") }
            SheetBody(stringResource(R.string.wallet_add_mint), state) {
                Field(url, { url = it }, stringResource(R.string.wallet_mint_address), KeyboardType.Uri, paste = true)
                Action(stringResource(R.string.wallet_add_mint), state.busy || url.isEmpty()) {
                    viewModel.addMint(if ("://" in url) url else "https://$url")
                }
            }
            val added = stringResource(R.string.wallet_mint_added)
            LaunchedEffect(state.notice) { if (state.notice?.text == added) closeSheet() }
        }
        WalletSheet.Phrase -> BitchatBottomSheet(onDismissRequest = ::closeSheet) {
            var words by rememberSaveable { mutableStateOf("") }
            SheetBody(stringResource(R.string.wallet_phrase), state) {
                val phrase = state.phrase
                if (state.offline) {
                    Hint(stringResource(R.string.wallet_phrase_offline))
                } else if (phrase != null) {
                    // Three columns of numbered words, read row by row.
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (row in phrase.withIndex().chunked(3)) {
                            Row {
                                for ((index, word) in row) Mono("${index + 1} $word", Modifier.weight(1f), MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                    Hint(stringResource(R.string.wallet_phrase_keep))
                } else {
                    Hint(stringResource(R.string.wallet_phrase_about))
                    Action(stringResource(R.string.wallet_phrase_show), state.busy) { viewModel.showPhrase() }
                }
                if (!state.offline) {
                    Field(words, { words = it }, stringResource(R.string.wallet_phrase_field), KeyboardType.Password, paste = true, prose = true)
                    Hint(stringResource(R.string.wallet_restore_hint))
                    Action(stringResource(R.string.wallet_restore), state.busy || words.isBlank()) { viewModel.restore(words) }
                }
            }
        }
        WalletSheet.Offline -> BitchatBottomSheet(onDismissRequest = ::closeSheet) {
            SheetBody(stringResource(R.string.wallet_offline), state) {
                if (state.offline) {
                    Hint(stringResource(R.string.wallet_offline_is_on))
                    Hint(stringResource(R.string.wallet_offline_turning_off))
                    Action(stringResource(R.string.wallet_offline_turn_off), state.busy) { viewModel.setOffline(false) }
                } else {
                    Hint(stringResource(R.string.wallet_offline_about))
                    Text(
                        stringResource(R.string.wallet_offline_warning),
                        fontFamily = BitchatFontFamily, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error
                    )
                    Hint(stringResource(R.string.wallet_offline_cost))
                    Action(stringResource(R.string.wallet_offline_turn_on), state.busy) { viewModel.setOffline(true) }
                }
            }
        }
        null -> Unit
    }

    openMint?.let { mint ->
        BitchatBottomSheet(onDismissRequest = { openMint = null }) {
            SheetBody(host(mint), state) {
                Mono(mint)
                Mono(sats(mints.firstOrNull { it.url == mint }?.balance ?: 0) + " " + stringResource(R.string.wallet_unit), color = MaterialTheme.colorScheme.primary)
                if (mints.firstOrNull()?.url != mint) Action(stringResource(R.string.wallet_make_default), state.busy) { viewModel.makeDefault(mint); openMint = null }
                SheetDestructiveButton(stringResource(R.string.wallet_remove_mint), { viewModel.removeMint(mint) })
            }
            LaunchedEffect(mints) { if (mints.none { it.url == mint }) openMint = null }
        }
    }

    openToken?.let { token ->
        BitchatBottomSheet(onDismissRequest = ::closeSheet) {
            SheetBody(stringResource(R.string.wallet_kind_token), state) {
                Shareable(token)
                Hint(stringResource(R.string.wallet_token_hint))
                Action(stringResource(R.string.wallet_take_back), state.busy) { viewModel.claim(token) }
            }
        }
    }
}

@Composable
private fun ReceiveSheet(state: WalletViewModel.State, mints: List<CashuWallet.MintBalance>, noMint: Boolean, viewModel: WalletViewModel, onPaid: () -> Unit) {
    var rail by rememberSaveable { mutableStateOf(if (viewModel.preview != null) Rail.Nearby else Rail.Lightning) }
    val asking by viewModel.asking.collectAsStateWithLifecycle()
    val checking = rail == Rail.Nearby && asking?.emojis != null
    // The invoice was paid and minted: the balance behind the sheet says the rest.
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(state.invoice) { if (state.invoice != null) shown = true else if (shown) onPaid() }
    var amount by rememberSaveable { mutableStateOf("") }
    var token by rememberSaveable { mutableStateOf("") }
    var mint by rememberSaveable { mutableStateOf("") }
    // The mints may still be loading when the sheet opens.
    LaunchedEffect(mints) { if (mints.none { it.url == mint }) mint = mints.firstOrNull()?.url ?: "" }
    SheetBody(
        stringResource(if (checking) R.string.wallet_nearby_check else R.string.wallet_receive), state,
        tabs = if (checking) null else ({ RailTabs(rail) { rail = it } })
    ) {
        when {
            // A token brings its mint along; an invoice and a request need one of ours.
            noMint && rail != Rail.Ecash -> Hint(stringResource(R.string.wallet_no_mint))
            rail == Rail.Nearby -> ReceiveNearby(asking, viewModel, onPaid)
            rail == Rail.Lightning && state.invoice != null -> {
                Shareable(state.invoice)
                Waiting(stringResource(R.string.wallet_waiting_payment))
            }
            rail == Rail.Lightning -> {
                Field(amount, { amount = it.filter(Char::isDigit).take(9) }, stringResource(R.string.wallet_amount), KeyboardType.Number, focus = true)
                MintPicker(mints, mint) { mint = it }
                Action(stringResource(R.string.wallet_create_invoice), state.busy || (amount.toLongOrNull() ?: 0) <= 0 || mint.isEmpty()) { viewModel.createInvoice(amount.toLong(), mint) }
            }
            state.unknownMint != null -> {
                Hint(stringResource(R.string.wallet_add_unknown_mint, host(state.unknownMint.first)))
                Action(stringResource(R.string.wallet_add_and_claim), state.busy, viewModel::addMintAndClaim)
            }
            else -> {
                Field(token, { token = it }, stringResource(R.string.wallet_paste_token), KeyboardType.Password, paste = true)
                Action(stringResource(R.string.wallet_claim), state.busy || token.isEmpty()) { viewModel.claim(token) }
            }
        }
    }
}

@Composable
private fun SendSheet(state: WalletViewModel.State, mints: List<CashuWallet.MintBalance>, noMint: Boolean, viewModel: WalletViewModel) {
    var rail by rememberSaveable { mutableStateOf(if (viewModel.preview != null) Rail.Nearby else Rail.Ecash) }
    val paying by viewModel.paying.collectAsStateWithLifecycle()
    // A payment from the list; one started with /pay runs in its chat.
    val payment = paying?.takeIf { rail == Rail.Nearby && !it.direct && it.step != CashuPayments.Step.DONE }
    val checking = payment?.step == CashuPayments.Step.CHECK
    var amount by rememberSaveable { mutableStateOf("") }
    var invoice by rememberSaveable { mutableStateOf("") }
    // The fullest mint: the one most likely to cover the amount.
    var mint by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(mints) { if (mints.none { it.url == mint }) mint = mints.maxByOrNull { it.balance }?.url ?: "" }
    SheetBody(
        stringResource(if (checking) R.string.wallet_nearby_check else R.string.wallet_send), state,
        tabs = if (checking) null else ({ RailTabs(rail, first = Rail.Ecash) { rail = it } })
    ) {
        when {
            noMint -> Hint(stringResource(R.string.wallet_no_mint))
            rail == Rail.Nearby -> SendNearby(payment, state.notice?.good == true, viewModel)
            rail == Rail.Ecash && state.token != null -> {
                Shareable(state.token)
                Hint(stringResource(R.string.wallet_token_hint))
            }
            rail == Rail.Ecash -> {
                Field(amount, { amount = it.filter(Char::isDigit).take(9) }, stringResource(R.string.wallet_amount), KeyboardType.Number, focus = true)
                MintPicker(mints, mint) { mint = it }
                Action(stringResource(R.string.wallet_create_token), state.busy || (amount.toLongOrNull() ?: 0) <= 0 || mint.isEmpty()) { viewModel.createToken(amount.toLong(), mint) }
            }
            state.quote != null -> {
                Action(stringResource(R.string.wallet_pay_quote, state.quote.amount, state.quote.fee), state.busy, viewModel::payQuote)
            }
            else -> {
                Field(invoice, { invoice = it }, stringResource(R.string.wallet_paste_invoice), KeyboardType.Password, paste = true)
                MintPicker(mints, mint) { mint = it }
                Action(stringResource(R.string.wallet_quote), state.busy || invoice.isEmpty() || mint.isEmpty()) { viewModel.quote(invoice, mint) }
            }
        }
    }
}

/** Receive › Nearby: asks for as long as it shows, and follows the payer through the emoji check to the payment. */
@Composable
private fun ReceiveNearby(asking: CashuPayments.Asking?, viewModel: WalletViewModel, onPaid: () -> Unit) {
    var amount by rememberSaveable { mutableStateOf("") }
    var asked by remember { mutableStateOf(false) }
    // A changed amount is a new request, once the typing pauses.
    LaunchedEffect(amount) {
        if (asked) delay(600)
        asked = true
        viewModel.ask(amount.toLongOrNull()?.takeIf { it > 0 })
    }
    OnClosed(viewModel::stopAsking)
    LaunchedEffect(asking?.received) { if (asking?.received != null) onPaid() }
    when {
        asking?.emojis != null -> {
            Emojis(asking.emojis)
            Hint(stringResource(R.string.wallet_nearby_check_receiver, asking.payer.orEmpty()))
            Waiting(stringResource(R.string.wallet_nearby_waiting_confirm, asking.payer.orEmpty()))
            SheetDestructiveButton(stringResource(R.string.wallet_nearby_mismatch), viewModel::mismatch)
        }
        asking?.settling == true -> Waiting(stringResource(R.string.wallet_nearby_receiving))
        else -> {
            Field(amount, { amount = it.filter(Char::isDigit).take(9) }, stringResource(R.string.wallet_nearby_amount_optional), KeyboardType.Number)
            when {
                asking?.matched == true -> Waiting(stringResource(R.string.wallet_nearby_matched, asking.payer.orEmpty()))
                asking?.payer != null && !asking.failed -> Waiting(stringResource(R.string.wallet_nearby_connected, asking.payer))
                asking?.visible == true && asking.offline != null ->
                    Waiting(stringResource(
                        if (asking.iphonesOnly) R.string.wallet_nearby_visible_iphones else R.string.wallet_nearby_visible_offline,
                        viewModel.nickname, sats(asking.offline)
                    ))
                asking?.visible == true -> Waiting(stringResource(R.string.wallet_nearby_visible, viewModel.nickname))
                asking?.hidden == "bluetooth" -> Hint(stringResource(R.string.wallet_nearby_receive_bluetooth))
                asking?.hidden == "mint" -> Hint(stringResource(R.string.wallet_nearby_no_mint))
                // The request is not on air yet: the wallet is asking which of its mints answer.
                else -> Waiting(stringResource(R.string.wallet_nearby_checking_mint))
            }
            if (asking?.failed == true) Hint(stringResource(R.string.wallet_nearby_receive_failed))
        }
    }
}

/** Send › Nearby: the requests seen nearby, then the one being paid. */
@Composable
private fun SendNearby(payment: CashuPayments.Paying?, good: Boolean, viewModel: WalletViewModel) {
    val offers by viewModel.offers.collectAsStateWithLifecycle()
    val bluetooth by produceState(true) { while (true) { value = viewModel.bluetoothOn(); delay(2_000) } }
    var amount by rememberSaveable { mutableStateOf("") }
    OnClosed(viewModel::leave)
    when {
        payment == null && !bluetooth -> Hint(stringResource(R.string.wallet_nearby_send_bluetooth))
        // A payment that just went through has the sheet to itself.
        payment == null && offers.isEmpty() -> if (!good) Waiting(stringResource(R.string.wallet_nearby_looking))
        payment == null -> Column {
            for (offer in offers) {
                WalletRow(
                    title = offer.name,
                    subtitle = (offer.amount?.let { stringResource(R.string.wallet_nearby_asks, sats(it)) } ?: stringResource(R.string.wallet_nearby_any))
                        .let { if (offer.offline) stringResource(R.string.wallet_nearby_offline, it) else it },
                    onClick = { amount = ""; viewModel.select(offer.id) }
                )
            }
        }
        payment.step == CashuPayments.Step.CONNECTING -> Waiting(stringResource(R.string.wallet_nearby_connecting, payment.name))
        payment.step == CashuPayments.Step.CHECK -> {
            Emojis(payment.emojis)
            Hint(stringResource(R.string.wallet_nearby_check_payer, payment.name))
            Action(stringResource(R.string.wallet_nearby_match), payment.emojis.isEmpty(), viewModel::confirm)
            SheetDestructiveButton(stringResource(R.string.wallet_nearby_mismatch), viewModel::stop)
        }
        else -> {
            val sending = payment.step == CashuPayments.Step.SENDING
            if (payment.amount == null) Field(amount, { amount = it.filter(Char::isDigit).take(9) }, stringResource(R.string.wallet_amount), KeyboardType.Number, focus = true)
            val sat = payment.amount ?: amount.toLongOrNull()?.takeIf { it > 0 }
            Action(
                if (sat != null) stringResource(R.string.wallet_nearby_pay, payment.name, sats(sat)) else stringResource(R.string.wallet_nearby_pay_name, payment.name),
                sending || sat == null
            ) { viewModel.send(sat ?: 0) }
            if (sending) Waiting(stringResource(R.string.wallet_nearby_paying, payment.name))
        }
    }
}

/** Runs [action] when this leaves the screen, not when the activity is only made anew (a turned tablet): the payment goes on. */
@Composable
private fun OnClosed(action: () -> Unit) {
    val activity = LocalActivity.current
    DisposableEffect(Unit) { onDispose { if (activity?.isChangingConfigurations != true) action() } }
}

/** The four emojis of the check in code order, each with its name; a screen reader hears the names. */
@Composable
private fun Emojis(emojis: List<Pair<String, String>>) {
    val names = emojis.joinToString(", ") { it.second }
    Row(modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = names }, horizontalArrangement = Arrangement.SpaceEvenly) {
        for ((emoji, name) in emojis) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(emoji, fontSize = 44.sp)
                Text(name, fontFamily = BitchatFontFamily, fontSize = 11.sp, color = LocalBitchatPalette.current.textTertiary)
            }
        }
    }
}

// region Pieces

/** A sheet: title, optional tab bar (which brings its own inset), then the padded content and the last outcome. */
@Composable
private fun SheetBody(title: String, state: WalletViewModel.State, tabs: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    // Scrolls: with the keyboard open or large text a small screen has no room for all of it.
    Column(modifier = Modifier.fillMaxWidth().imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(top = 20.dp, bottom = 24.dp)) {
        Box(Modifier.padding(horizontal = AboutHorizontalPadding)) { BitchatSheetTitle(title) }
        tabs?.invoke()
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = AboutHorizontalPadding).padding(top = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            content()
            if (state.busy) Waiting(stringResource(R.string.wallet_working))
            state.notice?.let { Outcome(it) }
        }
    }
}

@Composable
private fun RailTabs(selected: Rail, first: Rail = Rail.Lightning, onSelect: (Rail) -> Unit) {
    PaperSegmented(
        options = listOf(first) + Rail.entries.filter { it != first },
        selected = selected,
        label = {
            stringResource(when (it) {
                Rail.Lightning -> R.string.wallet_tab_lightning
                Rail.Ecash -> R.string.wallet_tab_ecash
                Rail.Nearby -> R.string.wallet_tab_nearby
            })
        },
        onSelect = onSelect
    )
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = AboutHorizontalPadding),
        color = MaterialTheme.colorScheme.surface,
        shape = AboutCardShape
    ) { Column { content() } }
}

@Composable
private fun WalletRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: String? = null,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    trailingColor: Color = MaterialTheme.colorScheme.onSurface,
    onClick: (() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = SheetRowHorizontal, vertical = SheetRowVertical),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontFamily = BitchatFontFamily, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = titleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, fontFamily = BitchatFontFamily, fontSize = 11.sp, color = LocalBitchatPalette.current.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.size(12.dp))
            Text(trailing, fontFamily = BitchatFontFamily, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = trailingColor)
        }
    }
}

@Composable
private fun Caption(text: String, color: Color) {
    Text(text, fontFamily = BitchatFontFamily, fontSize = 12.sp, lineHeight = 17.sp, color = color, textAlign = TextAlign.Center)
}

@Composable
private fun Hint(text: String) {
    Text(text, fontFamily = BitchatFontFamily, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Something is under way: a spinner and what it is. */
@Composable
private fun Waiting(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 1.5.dp, color = MaterialTheme.colorScheme.primary)
        Hint(text)
    }
}

/** The outcome of the last action: a success stands out with a checkmark, anything else is a line of text. */
@Composable
private fun Outcome(notice: WalletViewModel.Notice) {
    if (!notice.good) return Caption(notice.text, MaterialTheme.colorScheme.primary)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Text(notice.text, fontFamily = BitchatFontFamily, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun Mono(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, fontFamily = BitchatFontFamily, fontSize = 13.sp, color = color, modifier = modifier)
}

/**
 * Text entry of the wallet. Tokens, invoices and mint addresses arrive by paste: with [paste], an
 * empty field offers a paste button and a filled one a clear button. [prose] is words, not one
 * unbroken string: the spaces between them stay. With [focus] the form cannot go on without
 * this entry: it takes the keyboard as it appears.
 */
@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, keyboard: KeyboardType, paste: Boolean = false, prose: Boolean = false, focus: Boolean = false) {
    val clipboard = LocalClipboardManager.current
    val requester = remember { FocusRequester() }
    if (focus) LaunchedEffect(Unit) { requester.requestFocus() }
    val clean: (String) -> String = if (!paste || prose) { text -> text } else ::pasted
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(clean(it)) },
        modifier = Modifier.fillMaxWidth().focusRequester(requester),
        label = { Text(label, fontFamily = BitchatFontFamily, fontSize = 12.sp) },
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = BitchatFontFamily),
        singleLine = !paste,
        maxLines = 3,
        // The password keyboard for tokens and invoices: no suggestions, and the keyboard does not learn them.
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
        trailingIcon = if (!paste) null else ({
            if (value.isEmpty()) {
                TextButton(onClick = { clipboard.getText()?.text?.let { onChange(clean(it)) } }, modifier = Modifier.padding(end = 4.dp)) {
                    Text(stringResource(R.string.wallet_paste).uppercase(), fontFamily = BitchatFontFamily, fontSize = 12.sp)
                }
            } else {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.wallet_clear), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }),
        shape = RoundedCornerShape(14.dp)
    )
}

/** Primary action of a sheet. Dimmed and inert while [disabled]. */
@Composable
private fun Action(text: String, disabled: Boolean, onClick: () -> Unit) {
    SheetDestructiveButton(text, { if (!disabled) onClick() }, Modifier.alpha(if (disabled) 0.4f else 1f), isDestructive = false)
}

/** Which mint an action uses. Hidden while the wallet holds one mint. */
@Composable
private fun MintPicker(mints: List<CashuWallet.MintBalance>, selected: String, onSelect: (String) -> Unit) {
    if (mints.size < 2) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (mint in mints) {
            val isSelected = mint.url == selected
            Row(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onSelect(mint.url) }.padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(if (isSelected) "●" else "○", fontFamily = BitchatFontFamily, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.size(10.dp))
                Text(host(mint.url), fontFamily = BitchatFontFamily, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sats(mint.balance), fontFamily = BitchatFontFamily, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** An invoice or token: as a QR code when it fits one, as text, and a copy action. */
@Composable
private fun Shareable(text: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    // Past this length a phone screen cannot show a QR code another phone can read.
    val qr = remember(text) { if (text.length <= 1200) QrCodeGenerator.generateUrlQr(text, 720) else null }
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (qr != null) {
            Image(qr.asImageBitmap(), contentDescription = null, modifier = Modifier.size(220.dp).clip(RoundedCornerShape(12.dp)))
        }
        Text(text, fontFamily = BitchatFontFamily, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        SheetDestructiveButton(
            stringResource(if (copied) R.string.wallet_copied else R.string.wallet_copy),
            { clipboard.setText(AnnotatedString(text)); copied = true },
            isDestructive = false
        )
    }
}

// endregion
