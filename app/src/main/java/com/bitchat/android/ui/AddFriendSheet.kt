package com.bitchat.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.invite.FriendInvite
import com.bitchat.android.invite.FriendInviteAcceptResult
import com.bitchat.android.invite.FriendInviteError
import com.bitchat.android.onboarding.CameraPermission
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.util.RtlBidiHelper
import kotlinx.coroutines.delay

/**
 * Two-tab page for sharing your personal invite link or QR code and adding a friend from a
 * scanned QR or pasted link.
 *
 * When opened from an external invite URL ([initialInput] non-blank), opens directly on the
 * confirmation tab without instantiating the camera scanner so confirming a link never requests
 * camera access.
 */
@Composable
fun AddFriendSheet(
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    onInviteAccepted: (conversationID: String) -> Unit,
    modifier: Modifier = Modifier,
    initialInput: String = "",
    startsOnAddTab: Boolean = false
) {
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val myInvite = remember(nickname) { viewModel.buildMyFriendInvite() }
    AddFriendSheetContent(
        nickname = nickname,
        myInvite = myInvite,
        onAcceptInvite = viewModel::acceptFriendInvite,
        onDismiss = onDismiss,
        onInviteAccepted = onInviteAccepted,
        modifier = modifier,
        initialInput = initialInput,
        startsOnAddTab = startsOnAddTab
    )
}

@Composable
internal fun AddFriendSheetContent(
    nickname: String,
    myInvite: FriendInvite?,
    onAcceptInvite: (String) -> FriendInviteAcceptResult,
    onDismiss: () -> Unit,
    onInviteAccepted: (conversationID: String) -> Unit,
    modifier: Modifier = Modifier,
    initialInput: String = "",
    startsOnAddTab: Boolean = false
) {
    val opensWithInviteLink = initialInput.isNotBlank()
    var selectedTab by rememberSaveable(initialInput, startsOnAddTab) {
        mutableIntStateOf(if (startsOnAddTab || opensWithInviteLink) 1 else 0)
    }
    var inviteInput by rememberSaveable(initialInput) { mutableStateOf(initialInput) }
    var errorRes by rememberSaveable(initialInput) { mutableStateOf<Int?>(null) }

    fun submitCandidate(raw: String) {
        when (val result = onAcceptInvite(raw)) {
            is FriendInviteAcceptResult.Accepted -> {
                errorRes = null
                onInviteAccepted(result.conversationID)
            }
            is FriendInviteAcceptResult.Failed -> {
                errorRes = result.error.toMessageRes()
            }
        }
    }

    BitchatScreenContainer(modifier = modifier, extendsBehindNavigationBar = true) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
        ) {
            BitchatSheetTopBar(
                onClose = onDismiss,
                title = { BitchatSheetTitle(text = stringResource(R.string.friend_invite_title)) },
                modifier = Modifier.padding(bottom = 8.dp)
            )

            PaperSegmented(
                options = listOf(0, 1),
                selected = selectedTab,
                onSelect = { selectedTab = it },
                label = { tab ->
                    stringResource(
                        if (tab == 0) R.string.friend_invite_tab_my_invite
                        else R.string.friend_invite_tab_add_friend
                    )
                },
                modifier = Modifier.padding(horizontal = PaperSpacing.Screen)
            )

            Spacer(modifier = Modifier.height(PaperSpacing.Group))

            Crossfade(
                targetState = selectedTab,
                label = "FriendInviteTabCrossfade",
                modifier = Modifier.weight(1f)
            ) { tab ->
                when (tab) {
                    0 -> MyInviteTabContent(invite = myInvite, fallbackNickname = nickname)
                    1 -> AddFriendTabContent(
                        inviteInput = inviteInput,
                        onInviteInputChange = {
                            inviteInput = it
                            if (errorRes != null) errorRes = null
                        },
                        errorRes = errorRes,
                        showScanner = !opensWithInviteLink,
                        onSubmit = ::submitCandidate
                    )
                }
            }
        }
    }
}

@Composable
private fun MyInviteTabContent(
    invite: FriendInvite?,
    fallbackNickname: String
) {
    val palette = LocalPaperPalette.current
    val context = LocalContext.current
    val shareFormat = stringResource(R.string.friend_invite_share_payload)
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000L)
            copied = false
        }
    }

    val navPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PaperSpacing.Screen)
            .padding(bottom = 24.dp + navPadding),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.friend_invite_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(PaperSpacing.Group))

        val qrUrl = invite?.qrCodeUrl
        val shareLink = invite?.universalUrl(useFragment = true) ?: invite?.deepLinkUrl
        val displayHandle = RtlBidiHelper.isolateLtr("@${invite?.nickname ?: fallbackNickname}")

        PaperSwap(
            state = qrUrl,
            alignment = Alignment.TopCenter,
            contentKey = { !it.isNullOrBlank() }
        ) { shownQr ->
            if (!shownQr.isNullOrBlank()) {
                QrCard(
                    data = shownQr,
                    nickname = displayHandle,
                    titleRes = R.string.friend_invite_qr_title
                )
            } else {
                Column(
                    modifier = Modifier
                        .size(280.dp)
                        .background(palette.sunken, PaperShapes.Card)
                        .padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    PaperHeroIcon(
                        icon = PaperIcons.QrCode,
                        tint = palette.inkFaint,
                        size = PaperEmptyIconSize
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.friend_invite_error_identity_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        if (invite != null && !shareLink.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = displayHandle,
                style = MaterialTheme.typography.headlineSmall,
                color = palette.ink,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(PaperSpacing.Group))

            // Secondary action first, primary action last, per Soft Paper button order.
            PaperButton(
                text = stringResource(
                    if (copied) R.string.place_feed_copied else R.string.friend_invite_copy
                ),
                onClick = {
                    copyTextToClipboard(context, shareLink)
                    copied = true
                },
                style = PaperButtonStyle.Secondary,
                leadingIcon = if (copied) PaperIcons.Check else PaperIcons.Copy,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(10.dp))

            PaperButton(
                text = stringResource(R.string.friend_invite_share),
                onClick = {
                    sharePlainText(context, invite.sharePayloadText(shareFormat))
                },
                style = PaperButtonStyle.Primary,
                leadingIcon = PaperIcons.Share,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun AddFriendTabContent(
    inviteInput: String,
    onInviteInputChange: (String) -> Unit,
    @StringRes errorRes: Int?,
    showScanner: Boolean,
    onSubmit: (String) -> Unit
) {
    val palette = LocalPaperPalette.current
    val focusManager = LocalFocusManager.current
    val navPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PaperSpacing.Screen)
            .padding(bottom = 24.dp + navPadding)
    ) {
        if (showScanner) {
            FriendInviteScannerCard(onScan = onSubmit)
            Spacer(modifier = Modifier.height(PaperSpacing.Group))
        }

        PaperSectionHeader(text = stringResource(R.string.friend_invite_paste_label))
        Spacer(modifier = Modifier.height(PaperSpacing.Label))

        InviteLinkField(
            value = inviteInput,
            onValueChange = onInviteInputChange,
            placeholder = stringResource(R.string.friend_invite_paste_placeholder),
            onDone = {
                focusManager.clearFocus()
                if (inviteInput.isNotBlank()) onSubmit(inviteInput)
            }
        )

        PaperReveal(errorRes) { shownErrorRes ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .background(palette.sunken, PaperShapes.CardSmall)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = PaperIcons.CircleAlert,
                    contentDescription = null,
                    tint = palette.accentRed,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(shownErrorRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.ink,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        PaperButton(
            text = stringResource(R.string.friend_invite_add),
            onClick = {
                focusManager.clearFocus()
                onSubmit(inviteInput)
            },
            enabled = inviteInput.isNotBlank(),
            style = PaperButtonStyle.Primary,
            leadingIcon = PaperIcons.UserPlus,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun InviteLinkField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    var isFocused by remember { mutableStateOf(false) }

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = ComposerTextStyle.copy(color = palette.ink),
        cursorBrush = SolidColor(palette.action),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused },
        decorationBox = { field ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .paperCard(shape = PaperShapes.CardSmall)
                    .composerOutline(isFocused = isFocused, shape = PaperShapes.CardSmall)
                    .padding(start = 14.dp, end = if (value.isNotEmpty()) 0.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = PaperIcons.Link,
                    contentDescription = null,
                    tint = palette.inkFaint,
                    modifier = Modifier.size(19.dp)
                )
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = ComposerTextStyle,
                            color = palette.inkFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 2.dp)
                        )
                    }
                    field()
                }
                AnimatedVisibility(
                    visible = value.isNotEmpty(),
                    enter = fadeIn(tween(BitchatMotion.QUICK_MS)) + scaleIn(initialScale = 0.6f),
                    exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + scaleOut(targetScale = 0.6f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable { onValueChange("") },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = PaperIcons.Close,
                            contentDescription = stringResource(R.string.clear),
                            tint = palette.inkMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun FriendInviteScannerCard(onScan: (String) -> Unit) {
    val palette = LocalPaperPalette.current
    var isCameraBroken by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val permissionState = rememberPermissionRequester(CameraPermission)
    val obstacle = when {
        isCameraBroken -> InviteCameraObstacle.BROKEN
        permissionState.isGranted -> null
        permissionState.isBlocked -> InviteCameraObstacle.BLOCKED
        else -> InviteCameraObstacle.NOT_ASKED
    }

    PaperSwap(
        state = obstacle to attempt,
        modifier = Modifier
            .fillMaxWidth()
            .height(240.dp),
        contentKey = { (obs, att) -> att.takeIf { obs == null } }
    ) { (shownObstacle, _) ->
        if (shownObstacle == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(PaperShapes.Card)
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                ScannerView(
                    onScan = onScan,
                    onUnavailable = { isCameraBroken = true }
                )
                Box(
                    modifier = Modifier
                        .size(184.dp)
                        .border(2.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(20.dp))
                )
            }
        } else {
            PaperCard(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PaperHeroIcon(icon = PaperIcons.ScanQrCode)
                        PaperSwap(shownObstacle.textRes, alignment = Alignment.TopCenter) { textRes ->
                            Text(
                                text = stringResource(textRes),
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.inkMuted,
                                textAlign = TextAlign.Center
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        PaperButton(
                            text = stringResource(shownObstacle.actionRes),
                            onClick = {
                                when (obstacle) {
                                    null -> Unit
                                    InviteCameraObstacle.BROKEN -> {
                                        attempt++
                                        isCameraBroken = false
                                    }
                                    else -> permissionState.request()
                                }
                            },
                            style = PaperButtonStyle.Primary,
                            compact = true
                        )
                    }
                }
            }
        }
    }
}

private enum class InviteCameraObstacle(
    @StringRes val textRes: Int,
    @StringRes val actionRes: Int
) {
    NOT_ASKED(R.string.verify_camera_permission, R.string.verify_request_camera),
    BLOCKED(R.string.composer_camera_blocked, R.string.open_settings),
    BROKEN(R.string.composer_camera_unavailable, R.string.try_again)
}

@StringRes
internal fun FriendInviteError.toMessageRes(): Int = when (this) {
    FriendInviteError.INVALID_LINK -> R.string.friend_invite_error_invalid
    FriendInviteError.MISSING_OWN_IDENTITY -> R.string.friend_invite_error_identity_unavailable
    FriendInviteError.CANNOT_INVITE_SELF -> R.string.friend_invite_error_self
    FriendInviteError.BLOCKED_CONTACT -> R.string.friend_invite_error_blocked
}

private fun copyTextToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("bitchat", text))
}

internal fun sharePlainText(context: Context, text: String) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(sendIntent, null).apply {
        if (context !is android.app.Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    runCatching { context.startActivity(chooser) }
}
