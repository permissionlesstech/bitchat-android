# Walkie-talkie mode (Android and Wear OS)

A dedicated push-to-talk screen for live voice. It adds no new wire format: every
transmission uses [Live voice v1](LIVE_VOICE_V1.md) while the finger is down and
the ordinary voice note on release, exactly like the composer's microphone. iOS
peers hear it live and receive the same note.

The composer's microphone is unchanged.

## Where it opens

| Conversation | Entry point | Target |
| --- | --- | --- |
| Public `#mesh` timeline | Walkie-talkie icon in the main header (Bluetooth mesh only, hidden in geohash channels) | `#mesh` broadcast |
| 1:1 private chat with a mesh peer | Walkie-talkie icon right after the peer's name in the conversation header | Noise-encrypted DM |

Groups, geohash identities and Nostr-only contacts have no live voice route and
show no entry point. The header icon lights up and pulses while someone is talking
live in that conversation.

## Phone screen (the "deck")

The phone screen is laid out like a piece of radio hardware, top to bottom:

1. **Tuning band.** A horizontal frequency band under a fixed needle. It holds
   `#mesh` first, then one DM station per connected mesh peer, sorted by name.
   The order is fixed (nobody jumps ahead because they are talking), so stations
   never move under the needle. The screen opens tuned to the conversation it
   was opened from; that channel stays on the band even if its peer drops off.
   Flick the band and it coasts, then springs onto the nearest station; tap a
   station to tune straight to it. A station with someone talking carries a
   pulsing dot in their colour. The band is locked while you are on air. Screen
   readers get "previous channel" and "next channel" actions.
2. **Channel line.** `CH 03/18 · @name · encrypted` (or `· N nearby` for
   `#mesh`), with a light that pulses while a live link is up.
3. **Screen.** A recessed panel with the status line ("@name is talking",
   "on air" and the clock, outcomes) and one **shared waveform** for everyone on
   the channel. Each voice draws in its own colour (yours in the self orange,
   others in their peer colour), scrolling right to left with "now" at the right
   edge, so who spoke when reads at a glance. Overlapping voices add up and glow
   brighter. Each stretch of speech carries an `@name` tag that slides with it.
   Silence is the dotted line used by chat voice notes. The waveform is kept per
   channel while the screen is open and is never stored.
4. **Talk key.** A keycap in a recessed well across the bottom of the screen,
   with an LED strip and grip ridges. It travels down under the thumb, lights
   green while on air (brighter with your voice), fills from the left as the 60 s
   budget runs out (orange for the last 10 s), lifts, tilts and turns red when a
   release would cancel, and springs back with a ripple when the note is sent.

Tuning also decides what plays: while the screen is open, only new live bursts
on the tuned channel auto-play (`LiveVoiceManager.tuneWalkie`); on close, autoplay
follows the visible conversation again. A burst that was already arriving
before you tuned in shows on the band and the waveform but does not start
playing mid-way.

## Behavior

- **Hold to talk.** Pressing the key opens the microphone immediately. Audio
  streams live when a route exists (`#mesh` with at least one peer, or an
  established Noise session for a DM) and is sealed into a voice note on
  release, after a 300 ms tail so the last syllable is not clipped. The note
  lands in the tuned channel's conversation.
- **Slide off to cancel.** Moving the finger more than 28 dp off the key (in
  practice, up into the screen) arms cancel; releasing there discards the audio
  and sends the live cancel packet.
- **Limits.** Holds under 600 ms (measured before the release tail) are
  discarded as a cancel, so live listeners drop them too ("hold a little
  longer"). A hold is sent automatically at 60 s.
- **Listening.** Incoming live bursts on the tuned channel auto-play (live voice
  is on by default) and draw onto the waveform at the loudness actually playing.
  Talking over someone is allowed.
- **Steady key.** Nothing above the key changes size while holding, so the key
  never moves under the finger.
- **Fallbacks.** With no live route, or with "Live push-to-talk" switched off in
  settings, a hold records an ordinary voice note and the screen says so.
- **Safety.** Closing the screen, retuning, the screen leaving composition, or
  the app going to the background (including locking the phone) mid-hold always
  closes the microphone and drops the audio. A touch gesture torn down mid-hold
  drops it too. The screen stays awake while open. Screen readers get a
  tap-to-start, tap-to-send action because they cannot hold.

## Haptics

Composed vibration primitives on Android 11+ where the vibrator supports them,
falling back to the nearest system haptic constant. Touch-feedback settings are
honoured on every path.

| Moment | Feel |
| --- | --- |
| Finger lands on the key | Click, before the microphone opens |
| Microphone open | Low tick ("go ahead") |
| Cancel armed / disarmed | Quick fall / quick rise |
| Sent | Thud, then a tick |
| Too short, cancelled, failed | Double tick |
| Band passes a station | Low tick (a livelier spin where someone is talking) |
| Band comes to rest on a station | Thud |
| Someone starts talking on the tuned channel | Slow rise |

Nothing vibrates continuously while the microphone is open, because the motor is
audible in the recording; the only haptics on air are the edges of the cancel
gesture.

## Implementation

| Piece | File |
| --- | --- |
| Screen, channel line, status, tuning | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieTalkieSheet.kt` |
| Tuning band | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieTuner.kt` |
| Shared waveform (drawing / time buffer) | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieRiver.kt`, `WalkieRiverBuffer.kt` |
| Talk key | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieKey.kt` |
| Haptics | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieHaptics.kt` |
| Hardware colours (dark and light) | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieDeckColors.kt` |
| Hold lifecycle (start, meter, tail, cap, cancel) | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieTransmitter.kt` |
| Pure rules (readiness, talker, level, cancel, channel list, tuner snapping) | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieTalkieModel.kt` |
| Active talkers, playback loudness, tuning | `LiveVoiceManager.activeTalkers`, `LiveVoiceManager.playbackLevel`, `LiveVoiceManager.tuneWalkie` |

Unit tests live in `app/src/test/java/com/bitchat/android/ui/walkie/`.

## Wear OS

The watch has the same walkie-talkie, built on the same shared code. It
compiles `WalkieTransmitter.kt` and `WalkieTalkieModel.kt` from `app/` through
`sharedSourceIncludes` in `wear/build.gradle.kts`, so hold, tail, minimum length,
60 s cap and cancel distance match the phone exactly. Only the screen is
watch-specific.

| Conversation | Entry point | Target |
| --- | --- | --- |
| Public `#mesh` | Swipe left from the chat (the page after the menu pages) | `#mesh` broadcast |
| 1:1 private chat | Tap the DM header to open the peer's details, then **Walkie-talkie** | Noise-encrypted DM |

- **Round layout.** A channel line at the top (`#mesh · N` or `@name`, with a dot
  that pulses while a live link is up) sits above a centred pad. The talker's
  name replaces the prompt under the pad while someone is talking. The status lines go
  below it, and the 60 s clock is drawn as an arc along the bezel.
- **Gestures.** The pad consumes the whole hold, so a slide to cancel never
  turns into a page swipe or swipe-to-dismiss. The pager and the dismiss gesture
  are not switched off mid-hold, because doing so restarts the pointer stream
  and would end the hold.
- **Haptics.** A knock when going on air, a tick when cancel arms, and a click
  or reject buzz for sent and cancelled.
- **Listening.** The open walkie page claims the conversation as visible, so
  incoming live bursts auto-play exactly as they do in the watch chat.
- **Safety.** Leaving the page, swiping away from it, or the app stopping
  mid-hold always closes the microphone and drops the audio. The screen stays
  awake while the page is showing.

| Piece | File |
| --- | --- |
| Watch screen, pad, bezel clock, haptics | `wear/src/main/java/com/bitchat/watch/ui/WalkieTalkieScreen.kt` |
| `#mesh` page and DM route | `wear/src/main/java/com/bitchat/watch/ui/ChatMenuScreen.kt`, `wear/src/main/java/com/bitchat/watch/MainActivity.kt` |
