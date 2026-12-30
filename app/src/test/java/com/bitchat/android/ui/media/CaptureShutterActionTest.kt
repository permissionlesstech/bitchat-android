package com.bitchat.android.ui.media

import com.bitchat.android.ui.media.capture.CameraMode
import com.bitchat.android.ui.media.capture.CapturePhase
import com.bitchat.android.ui.media.capture.HoldState
import com.bitchat.android.ui.media.capture.ShutterAction
import com.bitchat.android.ui.media.capture.ShutterGesture
import com.bitchat.android.ui.media.capture.resolveShutterAction
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureShutterActionTest {
    private fun resolve(
        gesture: ShutterGesture,
        mode: CameraMode = CameraMode.PHOTO,
        phase: CapturePhase = CapturePhase.IDLE,
        hold: HoldState = HoldState.NONE,
        videoEnabled: Boolean = true
    ) = resolveShutterAction(mode, phase, hold, gesture, videoEnabled)

    @Test
    fun tapInPhotoModeTakesPhoto() {
        assertEquals(ShutterAction.TAKE_PHOTO, resolve(ShutterGesture.TAP))
    }

    @Test
    fun holdInPhotoModeStartsHoldToRecord() {
        assertEquals(ShutterAction.START_HOLD, resolve(ShutterGesture.HOLD_START))
    }

    @Test
    fun releasingAHeldRecordingStopsIt() {
        assertEquals(
            ShutterAction.STOP_VIDEO,
            resolve(ShutterGesture.HOLD_RELEASE, phase = CapturePhase.RUNNING, hold = HoldState.HOLDING)
        )
    }

    @Test
    fun releasingWhileStartingStillStops() {
        assertEquals(
            ShutterAction.STOP_VIDEO,
            resolve(ShutterGesture.HOLD_RELEASE, phase = CapturePhase.STARTING, hold = HoldState.HOLDING)
        )
    }

    @Test
    fun slidingToTheLockKeepsRecordingAfterRelease() {
        assertEquals(
            ShutterAction.LOCK,
            resolve(ShutterGesture.HOLD_LOCK, phase = CapturePhase.RUNNING, hold = HoldState.HOLDING)
        )
        assertEquals(
            ShutterAction.NONE,
            resolve(ShutterGesture.HOLD_RELEASE, phase = CapturePhase.RUNNING, hold = HoldState.LOCKED)
        )
    }

    @Test
    fun lockedRecordingStopsOnTap() {
        assertEquals(
            ShutterAction.STOP_VIDEO,
            resolve(ShutterGesture.TAP, phase = CapturePhase.RUNNING, hold = HoldState.LOCKED)
        )
    }

    @Test
    fun videoModeTogglesOnTapAndIgnoresRelease() {
        assertEquals(ShutterAction.START_VIDEO, resolve(ShutterGesture.TAP, mode = CameraMode.VIDEO))
        assertEquals(ShutterAction.START_VIDEO, resolve(ShutterGesture.HOLD_START, mode = CameraMode.VIDEO))
        assertEquals(
            ShutterAction.NONE,
            resolve(ShutterGesture.HOLD_RELEASE, mode = CameraMode.VIDEO, phase = CapturePhase.RUNNING)
        )
        assertEquals(
            ShutterAction.STOP_VIDEO,
            resolve(ShutterGesture.TAP, mode = CameraMode.VIDEO, phase = CapturePhase.RUNNING)
        )
    }

    @Test
    fun withoutVideoAHoldStillTakesAPhoto() {
        assertEquals(ShutterAction.TAKE_PHOTO, resolve(ShutterGesture.HOLD_START, videoEnabled = false))
        assertEquals(ShutterAction.TAKE_PHOTO, resolve(ShutterGesture.TAP, videoEnabled = false))
    }

    @Test
    fun busyPhasesIgnoreTheShutter() {
        for (phase in listOf(CapturePhase.FINISHING, CapturePhase.PROCESSING, CapturePhase.CAPTURING_PHOTO, CapturePhase.REVIEW)) {
            assertEquals(phase.name, ShutterAction.NONE, resolve(ShutterGesture.TAP, phase = phase))
            assertEquals(phase.name, ShutterAction.NONE, resolve(ShutterGesture.HOLD_START, phase = phase))
        }
    }
}
