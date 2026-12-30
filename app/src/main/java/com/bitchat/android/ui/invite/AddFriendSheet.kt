package com.bitchat.android.ui.invite

import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.composer.ComposerTextStyle
import com.bitchat.android.ui.composer.composerOutline
import com.bitchat.android.ui.verification.ScannerView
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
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
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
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
import com.bitchat.android.invite.InviteLink
import com.bitchat.android.onboarding.CameraPermission
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.util.RtlBidiHelper
import kotlinx.coroutines.launch

/**
 * Two-tab page for sharing your personal invite link or QR code and adding a friend from a
 * scanned QR or pasted link. An invite to a group is accepted here too.
 *
 * Every invite is confirmed first ([InviteConfirmation]). An external invite URL ([initialInput]
 * non-blank) opens that at once, and the camera stays off.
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
    var isMyInviteReady by remember { mutableStateOf(false) }
    val myInvite by produceState<FriendInvite?>(null, nickname) {
        value = viewModel.buildMyFriendInvite()
        isMyInviteReady = true
    }
    AddFriendSheetContent(
        nickname = nickname,
        myInvite = myInvite,
        onAcceptInvite = viewModel::acceptInvite,
        onDismiss = onDismiss,
        onInviteAccepted = onInviteAccepted,
        modifier = modifier,
        initialInput = initialInput,
        startsOnAddTab = startsOnAddTab,
        isMyInviteLoading = !isMyInviteReady
    )
}

@Composable
internal fun AddFriendSheetContent(
    nickname: String,
    myInvite: FriendInvite?,
    onAcceptInvite: suspend (String) -> FriendInviteAcceptResult,
    onDismiss: () -> Unit,
    onInviteAccepted: (conversationID: String) -> Unit,
    modifier: Modifier = Modifier,
    initialInput: String = "",
    startsOnAddTab: Boolean = false,
    isMyInviteLoading: Boolean = false
) {
    val scope = rememberCoroutineScope()
    val opensWithInviteLink = initialInput.isNotBlank()
    var selectedTab by rememberSaveable(initialInput, startsOnAddTab) {
        mutableIntStateOf(if (startsOnAddTab || opensWithInviteLink) 1 else 0)
    }
    var inviteInput by rememberSaveable(initialInput) { mutableStateOf(initialInput) }
    var errorRes by rememberSaveable(initialInput) { mutableStateOf<Int?>(null) }

    // While it is being accepted and the page then leaves, a second tap must not tell them twice.
    var isAccepting by remember { mutableStateOf(false) }

    // As soon as there is an invite, it takes the place of everything else.
    val invite = remember(inviteInput) { InviteLink.parse(inviteInput) }

    fun enter(input: String) {
        inviteInput = input
        errorRes = null
    }

    fun submitCandidate(raw: String) {
        if (isAccepting) return
        isAccepting = true
        scope.launch {
            when (val result = onAcceptInvite(raw)) {
                is FriendInviteAcceptResult.Accepted -> {
                    errorRes = null
                    onInviteAccepted(result.conversationID)
                }
                is FriendInviteAcceptResult.Failed -> {
                    errorRes = result.error.toMessageRes()
                    isAccepting = false
                }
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
                title = {
                    // The confirmation has its own heading: who or what the invite is about.
                    PaperReveal(invite == null, style = PaperRevealStyle.Overlay) {
                        BitchatSheetTitle(text = stringResource(R.string.friend_invite_title))
                    }
                },
                modifier = Modifier.padding(bottom = 8.dp)
            )

            PaperSwap(
                state = invite,
                modifier = Modifier.weight(1f),
                contentKey = { it != null }
            ) { shownInvite ->
                if (shownInvite != null) {
                    InviteConfirmation(
                        invite = shownInvite,
                        errorRes = errorRes,
                        // Not while it fades out after Cancel.
                        onAccept = { if (invite != null) submitCandidate(inviteInput) },
                        onCancel = {
                            if (opensWithInviteLink) onDismiss() else enter("")
                        }
                    )
                    return@PaperSwap
                }
                Column {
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
                            0 -> MyInviteTabContent(
                                invite = myInvite,
                                isLoading = isMyInviteLoading,
                                fallbackNickname = nickname
                            )
                            1 -> AddFriendTabContent(
                                inviteInput = inviteInput,
                                onInviteInputChange = ::enter,
                                errorRes = errorRes,
                                showScanner = !opensWithInviteLink,
                                onScan = { code ->
                                    // An invite waits for a tap. Anything else says at once that it is none.
                                    if (InviteLink.parse(code) != null) enter(code) else submitCandidate(code)
                                },
                                onSubmit = ::submitCandidate
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MyInviteTabContent(
    invite: FriendInvite?,
    isLoading: Boolean,
    fallbackNickname: String
) {
    val shareFormat = stringResource(R.string.friend_invite_share_payload)
    val navPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    InviteShareContent(
        state = remember(invite, isLoading, shareFormat) {
            val qrUrl = invite?.qrCodeUrl
            val link = invite?.universalUrl(useFragment = true) ?: invite?.deepLinkUrl
            if (isLoading) SharedInviteState.Loading
            else if (qrUrl == null || link == null) SharedInviteState.Unavailable
            else SharedInviteState.Ready(SharedInvite(qrUrl, link, invite.sharePayloadText(shareFormat)))
        },
        explanation = stringResource(R.string.friend_invite_subtitle),
        name = RtlBidiHelper.isolateLtr("@${invite?.nickname ?: fallbackNickname}"),
        qrTitle = R.string.friend_invite_qr_title,
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PaperSpacing.Screen)
            .padding(bottom = 24.dp + navPadding)
    )
}

@Composable
private fun AddFriendTabContent(
    inviteInput: String,
    onInviteInputChange: (String) -> Unit,
    @StringRes errorRes: Int?,
    showScanner: Boolean,
    onScan: (String) -> Unit,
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
            FriendInviteScannerCard(onScan = onScan)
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

        InviteError(errorRes)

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
    FriendInviteError.KNOWN_WITH_OTHER_KEYS -> R.string.friend_invite_error_conflict
    FriendInviteError.ALREADY_IN_GROUP -> R.string.group_invite_error_member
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
