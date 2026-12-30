# Walkie-talkie mode (Android and Wear OS)

A dedicated push-to-talk screen for live voice. Over Bluetooth mesh it adds no new
wire format: every transmission uses [Live voice v1](LIVE_VOICE_V1.md) while the
finger is down and the ordinary voice note on release, exactly like the composer's
microphone. For private groups, when members are out of Bluetooth range, it falls
back seamlessly to the encrypted group channel + Blossom (`GROUP_MESSAGE` with
optional signed Walkie PTT v1 fields `0x0E`/`0x0F`, see
[Private groups](PRIVATE_GROUPS.md#voice-and-photos)) so tuned group members still hear each
transmission aloud. iOS peers hear BLE bursts live and receive the same voice note.

The composer's microphone is also the way in: a tap opens the walkie-talkie, and a
long-press still records inline in the composer, sending on release.

## Where it opens

| Conversation | Entry point | Target |
| --- | --- | --- |
| Public `#mesh` timeline | Tap the composer's microphone (Bluetooth mesh only) | `#mesh` broadcast |
| 1:1 private chat with a mesh peer | Tap the composer's microphone | Noise-encrypted DM |
| Private group | Tap the walkie-talkie in the chat's header, its row on the group's page, or the composer's microphone | Noise-encrypted live to members in range, with seamless encrypted Internet fallback (`GROUP_MESSAGE` + Blossom) for online members |

Named `#channels`, geohash identities and Nostr-only contacts have no live voice
route, so tapping opens nothing there; where the microphone is shown, a long-press
still records a voice note. A live frame has no field for a named channel, so voice
meant for one would reach everyone on `#mesh`. iOS has no such channels. The microphone gives a click as the finger lands and turns
amber while someone is talking live in that conversation. A press becomes a
recording at the system's touch-and-hold delay.

## Phone screen (the "deck")

The phone screen is laid out like a piece of radio hardware, top to bottom:

1. **Channel chips.** A horizontal rail of glass chips under the header. It
   holds `#mesh` first, then one chip per private group and one per connected mesh
   peer (both carry a padlock), each sorted by name. The order is fixed (nobody jumps ahead because they
   are talking), so chips never move under your thumb. The tuned chip sits in
   the middle, a little larger, filled with the channel colour and glowing. The
   screen opens tuned to the conversation it was opened from; that channel stays
   on the rail even if its peer drops off, and when the list changes the rail
   re-centres on the tuned chip. Flick the rail and it coasts, then springs onto
   the nearest chip; tap a chip to tune straight to it. A chip with someone
   talking shows animated level bars in their colour. People who arrive pop in.
   While nobody is in range, dashed placeholder chips pulse on either side of
   `#mesh`. The rail is locked while you are on air. Screen readers get
   "previous channel" and "next channel" actions.
2. **Channel line.** A lamp (pulsing for a live link or reachable internet group,
   dim for voice notes only, amber while nobody is reachable) and the reachability
   detail: `N nearby` on `#mesh`, and for a private group `N nearby`, `N online`, or
   `M nearby · N online` when members are split across Bluetooth mesh and internet-only
   Nostr routes. The chip already names the channel, so the name appears here only
   while you drag the rail, previewing the chip under the centre.
3. **Screen.** A recessed panel with a status line and one **shared waveform** for everyone on the channel. Each voice
   draws in its own colour (yours in the self orange, others in their peer
   colour), scrolling right to left with "now" at the right edge, so who spoke
   when reads at a glance. Overlapping voices add up and glow brighter. Each take
   carries a small flag (a pill on a stem) with the speaker's name that slides
   with it. Silence is the dotted line used by chat voice notes. The waveform is
   kept per channel while the screen is open and is never stored.
   **Nobody in range:** the screen becomes a slow radar sweep around an orange
   "you" dot and the single line "No one in range yet". The radar steps back behind anything on the tape and disappears
   as soon as someone is in range.
4. **Talk key ("halo").** A flat disc in a flat panel across the bottom, with
   `HOLD TO TALK` under it at rest. A hairline ring around the disc drains as
   the 60 s budget runs out (orange for the last 10 s). The disc gives slightly
   under the thumb and fills with the channel colour while on air; a soft glow
   behind it swells with your voice, which is the level meter. Elapsed time
   shows to the left; the time left appears to the right only in the last 10 s.

**Status line.** It says what is happening and nothing else:

| State | Text |
| --- | --- |
| Idle, live link up or group online | (nothing) |
| Idle, no live or internet route | `voice note only` |
| Idle, live voice off in settings | `live voice off` |
| Holding | `on air` (live BLE or online group fallback) or `recording` (lamp in the channel colour), `slide up to cancel` on the right |
| Cancel armed | `release to cancel` (red) |
| Release tail, cancelled, too short | (nothing) |
| Sent / sent by the 60 s cap | `sent` / `sent · 1 minute limit` |
| Microphone failed | `microphone unavailable` (red) |
| Someone talking | `name is talking` (lamp in their colour) |

Tuning also decides what plays: while the screen is open, only new live bursts
on the tuned channel auto-play (`LiveVoiceManager.tuneWalkie`); on close, autoplay
follows the visible conversation again. A burst that was already arriving
before you tuned in shows on the band and the waveform but does not start
playing mid-way.

## Behavior

- **Hold to talk.** Pressing the key opens the microphone immediately. Audio
  streams live when a route exists (`#mesh` with at least one peer, or an
  established Noise session with the person or with any member of the group) and is
  sealed into a voice note on
  release, after a 300 ms tail so the last syllable is not clipped. The note
  lands in the tuned channel's conversation.
- **Slide up to cancel.** Moving the finger more than 28 dp off the key (in
  practice, up into the screen) arms cancel: the disc turns red with up
  chevrons and the take on the tape turns red. Releasing there discards the
  audio and sends the live cancel packet; the take becomes a grey, struck-through
  ghost and fades off the tape.
- **Endings.** A sent take stays on the tape and the screen says "sent", with a
  ripple from the disc. A cancelled take ghosts out as above, with no text.
- **Limits.** Holds under 600 ms (measured before the release tail) are
  discarded as a cancel, so live listeners drop them too. The screen shows no
  message and the take leaves no trace; the disc shakes and the phone
  double-ticks. A hold is sent automatically at 60 s.
- **Listening.** Incoming live bursts on the tuned channel auto-play (live voice
  is on by default) and draw onto the waveform at the loudness actually playing.
  Talking over someone is allowed.
- **Steady key.** Nothing above the key changes size while holding, so the key
  never moves under the finger.
- **Theme changes.** Switching between light and dark keeps the screen open.
- **Fallbacks.** With no live route, or with "Live push-to-talk" switched off in
  settings, a hold records an ordinary voice note and the status line says
  `voice note only` or `live voice off`.
- **Groups and seamless Internet fallback.** Members in Bluetooth range hear a hold
  live over per-member Noise sessions. When some or all members are out of Bluetooth
  range but reachable over Nostr (`N online` or `M nearby · N online`), the channel
  stays ready (`WalkieReadiness.INTERNET`), holding still shows `on air`, and release
  encrypts and uploads `voice_<burstID>.m4a` to Blossom and announces it in the
  encrypted `GROUP_MESSAGE` channel (with signed `0x0E`/`0x0F` Walkie PTT metadata).
  Tuned listeners automatically download and play fresh incoming clips via
  `WalkieFilePlayer` using the same speaker audio routing
  (`PttAudioPlayer.playbackAttributes()`), scrolling shared waveform
  (`LiveVoiceManager.playbackLevel`), `name is talking` banner, and incoming-talker
  haptics as BLE live bursts. Moving out of and back into Bluetooth range causes zero
  conflict or double playback: BLE and internet share the same 8-byte `burstID`, so
  BLE-first bursts absorb the Blossom note silently, internet-first bursts suppress
  late BLE frames, and returning to BLE resumes live streaming without replaying
  earlier internet clips ([Live voice v1](LIVE_VOICE_V1.md#finalized-notes-in-groups)).
  Leaving or being removed from the tuned group closes the screen, so that a hold
  never goes to another channel instead.
- **Safety.** Closing the screen, retuning, the screen leaving composition, or
  the app going to the background (including locking the phone) mid-hold always
  closes the microphone and drops the audio. A touch gesture torn down mid-hold
  drops it too. The screen stays awake while open. Screen readers get a
  tap-to-start, tap-to-send action because they cannot hold.
- **Headphones.** Without headphones the walkie-talkie plays out loud, by design.
  When they are unplugged or go out of range, the voice being heard and anything
  waiting to play fall silent instead of moving to the loudspeaker: a live voice
  cannot be paused. It is still received and can be played from the conversation.
  Whoever speaks next is heard out loud.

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
| Rail passes a chip | Low tick (a livelier spin where someone is talking) |
| Rail comes to rest on a chip | Thud |
| Someone starts talking on the tuned channel | Slow rise |
| Someone new comes into range | Slow rise |

Nothing vibrates continuously while the microphone is open, because the motor is
audible in the recording; the only haptics on air are the edges of the cancel
gesture.

## Implementation

| Piece | File |
| --- | --- |
| Screen | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieTalkieSheet.kt` |
| Channels, tuning, readiness | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieChannels.kt` |
| Channel rail and the line under it | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieRail.kt`, `WalkieChannelLine.kt` |
| Instrument screen and its status line | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieDisplay.kt`, `WalkieScreenPanel.kt`, `WalkieStatusLine.kt` |
| Current hold: microphone, clock, outcome | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieHoldState.kt`, `WalkieHoldEffects.kt`, `WalkieHoldKey.kt` |
| Channel chips (screen part / chips coming and going / flicks and settling / layout and drawing) | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieTuner.kt`, `WalkieTunerRail.kt`, `WalkieTunerMotion.kt`, `WalkieTunerChips.kt` |
| Empty-state radar | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieRadar.kt` |
| Shared waveform (drawing / name tags / voices and takes / time buffer) | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieRiver.kt`, `WalkieRiverFrame.kt`, `WalkieRiverTags.kt`, `WalkieTape.kt`, `WalkieTapeEffects.kt`, `WalkieRiverBuffer.kt` |
| Talk key | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieKey.kt`, `WalkieKeyDrawing.kt` |
| Haptics | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieHaptics.kt` |
| Hardware colours (dark and light) | `app/src/main/java/com/bitchat/android/ui/walkie/WalkieDeckColors.kt` |
| Hold lifecycle (start, meter, tail, cap, cancel) | `core/voice/src/main/java/com/bitchat/android/features/walkie/WalkieTransmitter.kt` |
| Pure rules (readiness, talker, level, cancel, channel list, tuner snapping) | `core/voice/src/main/java/com/bitchat/android/features/walkie/WalkieTalkieModel.kt` |
| Internet walkie file playback (speaker routing, PCM loudness meter) | `core/voice/src/main/java/com/bitchat/android/features/voice/WalkieFilePlayer.kt` |
| Signed Walkie PTT v1 group message metadata (`0x0E`/`0x0F`) | `core/mesh/src/main/java/com/bitchat/android/groups/WalkiePttPayload.kt` |
| Active talkers, playback loudness, tuning, BLE/internet dedup | `LiveVoiceManager.activeTalkers`, `LiveVoiceManager.playbackLevel`, `LiveVoiceManager.tuneWalkie` |

Unit tests live in `core/voice/src/test/kotlin/com/bitchat/android/features/walkie/` (shared rules) and
`app/src/test/kotlin/com/bitchat/android/ui/walkie/` (phone deck).

## Wear OS

The watch has the same walkie-talkie, built on the same shared code. It uses
`WalkieTransmitter.kt` and `WalkieTalkieModel.kt` from the `:core:voice` module,
so hold, tail, minimum length,
60 s cap and cancel distance match the phone exactly. Only the screen is
watch-specific.

| Conversation | Entry point | Target |
| --- | --- | --- |
| Public `#mesh` | Swipe left from the chat (the page after the menu pages) | `#mesh` broadcast |
| 1:1 private chat | Tap the DM header to open the peer's details, then **Walkie-talkie** | Noise-encrypted DM |
| Private group | Tap the group's name in its chat, then **Walkie-talkie** | Group members on the mesh, live only |

- **Round layout.** A channel line at the top (`#mesh · N` or `@name`, with a dot
  that pulses while a live link is up) sits above a centred pad. The talker's
  name replaces the prompt under the pad while someone is talking. The status lines go
  below it, and the 60 s clock is drawn as an arc along the bezel.
- **Groups.** The number beside the name is how many members can hear you now. With nobody in range,
  or with Live talk turned off, a press gives a reject buzz and does not go on air: the watch has no
  internet to send a voice note to a group with.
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
| Watch screen | `wear/src/main/java/com/bitchat/watch/ui/walkie/WalkieTalkieScreen.kt` |
| Current hold: pad gestures, clock, outcome, haptics | `wear/src/main/java/com/bitchat/watch/ui/walkie/WalkieHoldPad.kt`, `WalkieHold.kt`, `WalkieHoldEffects.kt` |
| Live reachability, transmitter, DM claim | `wear/src/main/java/com/bitchat/watch/ui/walkie/WalkieConversation.kt` |
| Pad, and the waves and bezel clock around it | `wear/src/main/java/com/bitchat/watch/ui/walkie/WalkiePad.kt`, `WalkieStage.kt` |
| Channel line, status lines | `wear/src/main/java/com/bitchat/watch/ui/walkie/WalkieStatusLines.kt` |
| `#mesh` page and DM route | `wear/src/main/java/com/bitchat/watch/ui/chat/ChatMenuScreen.kt`, `wear/src/main/java/com/bitchat/watch/navigation/WearScreenContent.kt` |
