package com.bitchat.watch.ui

import com.bitchat.android.ui.walkie.WalkieTransmitState

/** What the watch's radio is doing, which decides how the whole screen looks. */
internal enum class WalkieMode { IDLE, RECEIVING, ON_AIR, CANCEL_ARMED, SENDING }

/**
 * Cancel can only be armed while the user is actively holding a transmission (opening the mic or
 * on air). Once the hold finishes at the 60 s cap, moves into its release tail, or fails back to
 * idle, dragging the finger away before lifting must not arm cancel or buzz.
 */
internal fun canArmWalkieCancel(state: WalkieTransmitState): Boolean =
    state is WalkieTransmitState.Starting || state is WalkieTransmitState.OnAir
