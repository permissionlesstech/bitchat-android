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
show no entry point. The target is fixed for the life of the screen; there is no
channel switcher. The header icon lights up and pulses while someone is talking
live in that conversation.

## Behavior

- **Hold to talk.** Pressing the pad opens the microphone immediately. Audio
  streams live when a route exists (`#mesh` with at least one peer, or an
  established Noise session for a DM) and is sealed into a voice note on
  release, after a 300 ms tail so the last syllable is not clipped.
- **Slide away to cancel.** Moving the finger more than 1.6 pad radii from the
  pad's centre arms cancel (the pad turns red); releasing there discards the
  audio and sends the live cancel packet.
- **Limits.** Holds under 600 ms (measured before the release tail) are
  discarded as a cancel, so live listeners drop them too ("hold a little
  longer"). A hold
  is sent automatically at 60 s; the pad's rim fills as a clock and turns orange
  for the final 10 s.
- **Listening.** Incoming live bursts in the open conversation auto-play, as they
  already do in the chat itself (live voice is on by default). The pad shows who
  is talking ("@name is talking") in their peer colour and its rings follow the
  loudness of the voice actually playing. Talking over someone is allowed.
- **Steady pad.** Nothing around the pad changes size while holding; the
  slide-to-cancel hint only fades in, so the pad never moves under the finger.
- **Fallbacks.** With no live route, or with "Live push-to-talk" switched off in
  settings, a hold records an ordinary voice note and the screen says so.
- **Safety.** Closing the screen, the screen leaving composition, or the app
  going to the background (including locking the phone) mid-hold always closes
  the microphone and drops the audio. The screen stays awake while
  open. Screen readers get a tap-to-start, tap-to-send action because they cannot
  hold.

## Implementation

| Piece | File |
| --- | --- |
| Screen, pad animation, haptics | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieTalkieSheet.kt` |
| Hold lifecycle (start, meter, tail, cap, cancel) | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieTransmitter.kt` |
| Pure rules (readiness, talker, level, cancel distance) | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieTalkieModel.kt` |
| Active talkers and playback loudness | `LiveVoiceManager.activeTalkers`, `LiveVoiceManager.playbackLevel` |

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
