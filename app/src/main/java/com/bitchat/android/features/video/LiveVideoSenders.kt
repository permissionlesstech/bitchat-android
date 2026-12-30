package com.bitchat.android.features.video

import java.util.concurrent.ConcurrentHashMap

/** Live captures by stream, so a viewer's report finds the stream it is about. */
internal object LiveVideoSenders {
    private val active = ConcurrentHashMap<String, LiveVideoCapture>()

    fun register(capture: LiveVideoCapture) {
        active[VideoBurstPacket.streamIDHex(capture.streamID)] = capture
    }

    fun unregister(capture: LiveVideoCapture) {
        active.remove(VideoBurstPacket.streamIDHex(capture.streamID), capture)
    }

    /** Hands a report to the capture it names; false when this phone streams nothing like it. */
    fun onFeedback(
        streamID: String,
        peerID: String,
        isPrivate: Boolean,
        feedback: VideoBurstPacket.Kind.Feedback
    ): Boolean = active[streamID]?.onFeedback(peerID, isPrivate, feedback) ?: false
}
