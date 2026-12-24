package com.bitchat.android.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val FIRST_HOP_HOLD_MS = 700L
private const val REPLY_DELAY_MS = 650L
private val SceneMinRoom = 240.dp

internal enum class FirstHopStep { SEND, DELIVERED, NAME, LIVE }

/**
 * The welcome on a fresh install. One scene runs through it: a held "hi" hops from phone to phone
 * and gets an answer without a signal, then our own dot takes the name we choose and becomes the
 * middle of the radar. [onFinish] gets the name typed so far, also when skipping; blank if there is none.
 * [turnOnNearby] is true when the last step asked for nearby chat rather than the welcome being skipped.
 */
@Composable
internal fun FirstHopScreen(
    onFinish: (nickname: String, turnOnNearby: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var step by rememberSaveable { mutableStateOf(FirstHopStep.SEND) }
    var name by rememberSaveable { mutableStateOf("") }
    // Saved too, so that a send under way when the activity is recreated flies again rather than being lost.
    var sending by rememberSaveable { mutableStateOf(false) }
    var releasedEarly by remember { mutableStateOf(false) }
    val scene = remember { FirstHopSceneState(step) }
    val haptics = LocalHapticFeedback.current

    LaunchedEffect(Unit) { scene.showMark() }
    LaunchedEffect(sending) {
        // Only from the first step: a restored later step has its "hi" delivered already.
        if (!sending || step != FirstHopStep.SEND) return@LaunchedEffect
        scene.send(onHop = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) })
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        step = FirstHopStep.DELIVERED
        delay(REPLY_DELAY_MS)
        scene.reply()
    }
    LaunchedEffect(step) { scene.moveTo(step) }
    BackHandler(enabled = step > FirstHopStep.DELIVERED) {
        step = FirstHopStep.entries[step.ordinal - 1]
    }

    FirstHopLayout(
        modifier = modifier
            .imePadding()
            .padding(horizontal = PaperSpacing.Screen),
        header = {
            Row(modifier = Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                FirstHopMark(state = scene)
                OnboardingWordmark()
            }
        },
        scene = { FirstHopScene(state = scene, name = name) },
        copy = {
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    fadeIn(tween(BitchatMotion.EMPHASIZED_MS)) togetherWith fadeOut(tween(BitchatMotion.QUICK_MS))
                },
                modifier = Modifier.animateContentSize(tween(BitchatMotion.EMPHASIZED_MS)),
                label = "firstHopCopy",
            ) { current ->
                when (current) {
                    FirstHopStep.SEND -> StepCopy(
                        title = stringResource(R.string.first_hop_send_title),
                        body = stringResource(
                            when {
                                sending -> R.string.first_hop_sending
                                releasedEarly -> R.string.first_hop_send_keep_holding
                                else -> R.string.first_hop_send_body
                            }
                        ),
                    )
                    FirstHopStep.DELIVERED -> StepCopy(
                        title = stringResource(R.string.first_hop_delivered_title),
                        body = stringResource(R.string.first_hop_delivered_body),
                    )
                    FirstHopStep.NAME -> StepCopy(
                        title = stringResource(R.string.first_hop_name_title),
                        body = stringResource(R.string.first_hop_name_body),
                    ) {
                        NameField(name = name, onChange = { name = it }, onDone = { step = FirstHopStep.LIVE })
                    }
                    FirstHopStep.LIVE -> StepCopy(
                        title = stringResource(R.string.first_hop_live_title),
                        body = stringResource(R.string.first_hop_live_body),
                    )
                }
            }
        },
        actions = {
            Column(modifier = Modifier.padding(top = 8.dp, bottom = 16.dp)) {
                // The last step only turns nearby chat on, which chat offers anyway, so it needs no skip.
                PaperReveal(step != FirstHopStep.LIVE) {
                    PaperButton(
                        text = stringResource(R.string.skip),
                        onClick = { onFinish(name, false) },
                        style = PaperButtonStyle.Text,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    )
                }
                // From the second step on it is one button that changes its label.
                PaperSwap(step, contentKey = { it == FirstHopStep.SEND }) { shown ->
                    when (shown) {
                        FirstHopStep.SEND -> HoldToSendButton(
                            enabled = !sending,
                            onHoldChange = { held ->
                                scene.holding = held
                                if (!held) releasedEarly = true
                            },
                            onSend = { sending = true },
                        )
                        FirstHopStep.DELIVERED -> PrimaryAction(R.string.first_hop_next) { step = FirstHopStep.NAME }
                        FirstHopStep.NAME -> PrimaryAction(R.string.first_hop_name_action) { step = FirstHopStep.LIVE }
                        FirstHopStep.LIVE -> PrimaryAction(R.string.first_hop_live_action) { onFinish(name, true) }
                    }
                }
            }
        },
    )
}

/**
 * The buttons and the copy take the height they need and the scene gets the rest. With large text
 * or little room the copy scrolls, so the buttons always stay on screen.
 */
@Composable
private fun FirstHopLayout(
    header: @Composable () -> Unit,
    scene: @Composable () -> Unit,
    copy: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        contents = listOf(
            header,
            scene,
            { Box(Modifier.verticalScroll(rememberScrollState())) { copy() } },
            actions,
        ),
        modifier = modifier,
    ) { (headerArea, sceneArea, copyArea, actionArea), constraints ->
        val width = constraints.maxWidth
        val loose = Constraints(maxWidth = width)
        val top = headerArea.first().measure(loose)
        val bottom = actionArea.first().measure(Constraints.fixedWidth(width))
        val room = (constraints.maxHeight - top.height - bottom.height).coerceAtLeast(0)
        // The scene keeps a fifth of the room, unless that would squeeze the copy, as with the keyboard up.
        val sceneShare = if (room >= SceneMinRoom.roundToPx()) room / 5 else 0
        val text = copyArea.first().measure(Constraints(width, width, 0, room - sceneShare))
        val picture = sceneArea.first().measure(Constraints.fixed(width, room - text.height))
        layout(width, constraints.maxHeight) {
            top.placeRelative(0, 0)
            picture.placeRelative(0, top.height)
            text.placeRelative(0, top.height + picture.height)
            bottom.placeRelative(0, top.height + picture.height + text.height)
        }
    }
}

@Composable
private fun StepCopy(title: String, body: String, below: @Composable () -> Unit = {}) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineLarge,
            color = palette.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = OnboardingCopyInset)
                .semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                },
        )
        Spacer(Modifier.height(10.dp))
        // "Keep holding" and "Passing it on" change only this line. The copy as a whole eases its height.
        AnimatedContent(
            targetState = body,
            modifier = Modifier
                .padding(horizontal = OnboardingCopyInset)
                // One node whose words change, so that a screen reader reads the new ones.
                .clearAndSetSemantics {
                    text = AnnotatedString(body)
                    liveRegion = LiveRegionMode.Polite
                },
            contentAlignment = Alignment.TopCenter,
            transitionSpec = {
                fadeIn(tween(BitchatMotion.STANDARD_MS)) togetherWith fadeOut(tween(BitchatMotion.QUICK_MS)) using null
            },
            label = "firstHopBody",
        ) { shown ->
            Text(
                text = shown,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.inkMuted,
                textAlign = TextAlign.Center,
            )
        }
        below()
    }
}

@Composable
private fun NameField(name: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    val focusManager = LocalFocusManager.current
    val label = stringResource(R.string.nickname_hint)
    OutlinedTextField(
        value = name,
        onValueChange = onChange,
        placeholder = { Text(label) },
        trailingIcon = {
            Icon(PaperIcons.Pencil, contentDescription = null, modifier = Modifier.size(18.dp))
        },
        singleLine = true,
        shape = PaperShapes.CardSmall,
        colors = paperTextFieldColors(),
        textStyle = MaterialTheme.typography.titleMedium,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = {
            focusManager.clearFocus()
            onDone()
        }),
        modifier = Modifier
            .padding(top = 20.dp)
            .fillMaxWidth()
            .semantics { contentDescription = label },
    )
}

@Composable
private fun PrimaryAction(label: Int, onClick: () -> Unit) {
    PaperButton(text = stringResource(label), onClick = onClick, modifier = Modifier.fillMaxWidth())
}

/**
 * The primary pill, filled by holding it. The hold is real time, like the SOS button: it ignores
 * the system's animation speed. TalkBack and a keyboard send with one press.
 */
@Composable
internal fun HoldToSendButton(
    enabled: Boolean,
    onHoldChange: (Boolean) -> Unit,
    onSend: () -> Unit,
) {
    val palette = LocalPaperPalette.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val fill = remember { Animatable(0f) }
    val currentOnHoldChange by rememberUpdatedState(onHoldChange)
    val currentOnSend by rememberUpdatedState(onSend)
    val currentEnabled by rememberUpdatedState(enabled)
    val label = stringResource(R.string.first_hop_send_action)
    val fillColor = palette.actionHoldFill
    fun press() {
        if (currentEnabled) currentOnSend()
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(PaperShapes.Pill)
            .background(palette.action)
            .drawBehind {
                val width = size.width * fill.value
                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                drawRect(fillColor, topLeft = Offset(left, 0f), size = Size(width, size.height))
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        if (!currentEnabled) return@detectTapGestures
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnHoldChange(true)
                        var sent = false
                        val hold = scope.launch {
                            val start = withFrameMillis { it }
                            var held = 0L
                            while (held < FIRST_HOP_HOLD_MS) {
                                fill.snapTo(held / FIRST_HOP_HOLD_MS.toFloat())
                                held = withFrameMillis { it - start }
                            }
                            fill.snapTo(1f)
                            sent = true
                            currentOnSend()
                        }
                        try {
                            tryAwaitRelease()
                        } finally {
                            hold.cancel()
                            currentOnHoldChange(false)
                            if (!sent) scope.launch { fill.animateTo(0f, tween(BitchatMotion.STANDARD_MS)) }
                        }
                    }
                )
            }
            .onKeyEvent { event ->
                val isPress = event.key == Key.Enter || event.key == Key.Spacebar || event.key == Key.DirectionCenter
                if (isPress && enabled && event.type == KeyEventType.KeyUp) press()
                isPress && enabled
            }
            .focusable(enabled = enabled)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (!enabled) disabled()
                onClick {
                    press()
                    true
                }
            }
            .padding(horizontal = 22.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, style = MaterialTheme.typography.labelLarge, color = palette.onAction)
    }
}

/** What fills a [PaperPalette.action] button while it is held: darker, unless it is near black already. */
internal val PaperPalette.actionHoldFill: Color
    get() = (if (action.luminance() < 0.05f) Color.White else Color.Black).copy(alpha = 0.28f)
