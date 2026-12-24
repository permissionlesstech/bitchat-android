package com.bitchat.android.ui.composer

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.features.cashu.CashuTokenDecoder

/** What a payment says of itself, for [CashuPaymentChip]. */
private class CashuPayment(
    /** Null where the token cannot be read. A wallet may still know what to do with it. */
    val info: CashuTokenDecoder.TokenInfo?,
    /** The amount and the mint, as far as they are known. */
    val label: String,
    val description: String,
) {
    val amount: String? get() = info?.displayAmount?.let(RtlBidiHelper::isolateLtr)
}

/**
 * A Cashu token: a ticket to redeem in the transcript or, without [showActions], a small pill that
 * stands for it in the composer.
 */
@Composable
internal fun CashuPaymentChip(
    token: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    showActions: Boolean = true,
    onClear: (() -> Unit)? = null,
) {
    val info = remember(token) { CashuTokenDecoder.decode(token) }
    val payment = CashuPayment(
        info = info,
        label = listOfNotNull(info?.displayAmount?.let(RtlBidiHelper::isolateLtr), info?.mintHost)
            .joinToString(" · ")
            .ifEmpty { stringResource(R.string.cashu_pay_via) },
        description = stringResource(R.string.cashu_payment_description),
    )
    if (showActions) {
        CashuTicketWithMenu(token, payment, onClick, modifier)
    } else {
        CashuPill(payment, onClick, onClear, modifier)
    }
}

/**
 * Compact inline pill for the composer so narrow screens never clip the send button and
 * outgoing drafts never show receiver-only "Redeem in wallet" text.
 */
@Composable
private fun CashuPill(
    payment: CashuPayment,
    onClick: (() -> Unit)?,
    onClear: (() -> Unit)?,
    modifier: Modifier,
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .paperSurface(palette = palette, shape = PaperShapes.Chip, color = palette.sunken, elevation = PaperElevation.Flat)
            .clickable(onClick = onClick ?: {})
            .padding(start = 12.dp, end = if (onClear != null) 6.dp else 12.dp, top = 6.dp, bottom = 6.dp)
            .semantics {
                contentDescription = "${payment.description}: ${payment.label}"
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MonoLabel(text = stringResource(R.string.cashu_ticket_label), color = palette.accentOrange)
        Row(modifier = Modifier.weight(1f, fill = false)) {
            val mintHost = payment.info?.mintHost
            val amount = payment.amount
            val style = MaterialTheme.typography.labelLarge
            if (amount != null || mintHost == null) {
                Text(
                    text = when {
                        amount == null -> payment.label
                        mintHost == null -> amount
                        else -> "$amount · "
                    },
                    style = style,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // The ₿ can come from a taller fallback font, which moves the line down.
                    modifier = Modifier.alignByBaseline(),
                )
            }
            if (mintHost != null) {
                CashuMintHost(
                    host = mintHost,
                    style = style,
                    color = palette.ink,
                    modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
                )
            }
        }
        if (onClear != null) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClick = onClear,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = PaperIcons.Close,
                    contentDescription = stringResource(R.string.clear),
                    tint = palette.inkMuted,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/** The ticket, what a long press offers, and what to do where no wallet is installed. */
@Composable
private fun CashuTicketWithMenu(
    token: String,
    payment: CashuPayment,
    onClick: (() -> Unit)?,
    modifier: Modifier,
) {
    val context = LocalContext.current
    var showMenu by remember(token) { mutableStateOf(false) }
    var showNoWallet by remember(token) { mutableStateOf(false) }
    val redeem = { showNoWallet = !openInCashuWallet(token, context::startActivity) }
    val copyToken = {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Cashu token", token))
    }
    Box {
        CashuTicket(
            payment = payment,
            onClick = onClick ?: redeem,
            onLongClick = { showMenu = true },
            modifier = modifier,
        )
        PaperDropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false },
            actions = listOf(
                PaperMenuAction(
                    title = stringResource(R.string.cashu_copy_token),
                    icon = PaperIcons.Copy,
                    onClick = copyToken
                ),
                PaperMenuAction(
                    title = stringResource(R.string.cashu_redeem_wallet),
                    icon = PaperIcons.Download,
                    onClick = redeem
                )
            )
        )
        if (showNoWallet) {
            PaperAlertDialog(
                onDismissRequest = { showNoWallet = false },
                title = stringResource(R.string.cashu_no_wallet_title),
                text = stringResource(R.string.cashu_no_wallet_message),
                confirm = PaperDialogAction(
                    text = stringResource(R.string.cashu_copy_token),
                    onClick = {
                        showNoWallet = false
                        copyToken()
                    }
                ),
                dismiss = PaperDialogAction(
                    text = stringResource(R.string.cancel),
                    onClick = { showNoWallet = false },
                    style = PaperButtonStyle.Text
                )
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CashuTicket(
    payment: CashuPayment,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier,
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .widthIn(min = 220.dp, max = 300.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.3f))
            .height(IntrinsicSize.Min)
            .paperSurface(palette = palette, shape = PaperShapes.CardSmall, elevation = PaperElevation.Raised)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .semantics {
                contentDescription = buildString {
                    append(payment.description)
                    append(": ")
                    append(payment.label)
                    payment.info?.memo?.let { append(", $it") }
                }
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Stub: the amount, on a warm tint, torn off along a dotted perforation.
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .background(palette.accentOrange.copy(alpha = if (palette.isDark) 0.16f else 0.10f))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            MonoLabel(text = stringResource(R.string.cashu_ticket_label), color = palette.accentOrange)
            Spacer(Modifier.height(4.dp))
            Text(
                text = payment.amount ?: "🥜",
                style = PaperType.title,
                color = palette.ink,
                maxLines = 1,
            )
        }
        CashuPerforation(color = palette.hairline)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            CashuMintHost(
                host = payment.info?.mintHost,
                style = PaperType.monoValue,
                color = palette.inkMuted,
            )
            payment.info?.memo?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = stringResource(R.string.cashu_redeem_wallet),
                style = MaterialTheme.typography.labelLarge,
                color = palette.link,
                // Wraps with large text; the ticket is measured by its content and grows.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The mint of a token on one line. The end of a host name says who owns it, so a name that is too
 * long loses its start: anybody can put a trusted name in front of their own.
 */
@Composable
private fun CashuMintHost(
    host: String?,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = host ?: stringResource(R.string.cashu_pay_via),
        style = if (host == null) style else style.copy(textDirection = TextDirection.Ltr),
        color = color,
        maxLines = 1,
        overflow = if (host == null) TextOverflow.Ellipsis else TextOverflow.StartEllipsis,
        modifier = modifier,
    )
}

/** Vertical dotted rule between a ticket's stub and body. */
@Composable
private fun CashuPerforation(color: Color) {
    Canvas(
        modifier = Modifier
            .fillMaxHeight()
            .width(1.dp)
    ) {
        val dash = 3.dp.toPx()
        drawLine(
            color = color,
            start = androidx.compose.ui.geometry.Offset(size.width / 2, 0f),
            end = androidx.compose.ui.geometry.Offset(size.width / 2, size.height),
            strokeWidth = size.width,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(dash, dash)),
        )
    }
}

/** Opens [token] in a wallet app. Returns false if none is installed that can take it. */
internal fun openInCashuWallet(token: String, startActivity: (Intent) -> Unit): Boolean {
    val wallet = CashuTokenDecoder.walletUri(token) ?: return false
    return try {
        startActivity(Intent(Intent.ACTION_VIEW, wallet.toUri()))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
