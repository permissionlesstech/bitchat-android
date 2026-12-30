# UI and UX design spec

Read this before you add or change anything a person sees, touches, hears or feels in the phone or
watch app. It holds the shared rules: principles, tokens, components, touch, motion, layout and how
the complex displays are built. The behaviour of each existing screen is in
[`soft-paper-design.md`](soft-paper-design.md); read its section too when you change that screen.

| You are about to | Read |
| --- | --- |
| Add any UI | 1, 3, 4, 5 and the checklist in 10 |
| Pick a colour, text style, shape or icon | 2 |
| Add a page, sheet, list, dialog or state | 5 |
| Show, hide, move or resize anything | 6 |
| Draw on a canvas, or build a gesture | 3, 6, 7 |
| Write or change a text | 8 |
| Work on the watch | 9 |

Numbers are dp, sp and ms as they are in the code. If the code and this page disagree, find out which
one is wrong and fix it in the same change. Names are Kotlin symbols; search for them.

## 1. Principles

The design language is **Soft Paper**: a calm sheet of paper with soft cards on it, where people's
words are the loudest thing. It ships in two styles, **Paper** and **Matrix**, each light and dark.

1. **Colour is information.** Everything is ink until it has something to say. A hue always means one
   thing (section 2). Decoration never gets one.
2. **Say each thing once.** One sign per state, one place per setting, no line that explains what the
   control already shows. Cut a text before you shorten it, and shorten it before you wrap it.
3. **Nothing pops, nothing jumps.** What appears, leaves, grows or moves is eased. What is still
   loading already has its final size, so its arrival moves nothing.
4. **The finger is in charge.** Targets are generous, a control answers on touch down, a drag moves with
   the finger, and a gesture can be taken back until the finger lifts. Whatever commits can be felt.
5. **Always answer.** Every action has a visible result. Waiting ends in a result or an offer to
   retry. A failure shows where it happened, with the way out beside it.
6. **Ask at the moment of use.** Permissions, identities and explanations come when they are needed,
   never as a gate. "Not now" always works, and nothing leads to a dead end.
7. **The important is near.** What someone needs now is on top or under the thumb: a call for help
   before everything, stopping a share one tap away, the newest conversation first.
8. **One concept, one look, one word.** The same thing has the same glyph, name, component and gesture
   everywhere. A new feature is made of existing parts; a new part has to earn its place in the kit.
9. **Flat things on one surface.** A card is the container. No tile behind an icon, no disc inside a
   card, no frame inside a frame, no decorative lines, glows or gradients in Paper.
10. **Motion explains.** It shows where a thing came from, where it went, or that it is live. If it
    shows none of these, leave it out.
11. **Everyone's phone.** Every screen works on a small phone, with the largest text, from right to
    left, with TalkBack, without animations, offline, and without Bluetooth or a camera.
12. **It is an Android app.** Back, predictive back, the photo picker, share sheets, system settings
    and notifications are the platform's own. Do not copy another platform's habit.

## 2. Foundations

### Themes

`LocalPaperPalette.current` gives the palette, chosen by `paperPaletteFor(darkTheme, mode)` from
`ThemePreferenceManager` (System, Light, Dark) and `ChatUiModeManager` (Paper, Matrix). Components and
layouts are identical in all four; only tokens differ. Never write a hex value in a screen, and never
branch on the mode: if two styles must differ, that is a token, or a material derived from the palette in
one place (`WalkieDeckColors`). Fixed black and white are only for `Darkroom` and QR codes. The watch
has one theme, dark Paper on true black (section 9).

The styles must be told apart at a glance. Paper is **stationery**: warm neutrals, ink-black actions,
flat instruments, no glow, green only for success. Matrix is **lit hardware**: green actions, links
and instruments, and it alone may glow or show scanlines (`flatInstruments` is false).

| Token | Use |
| --- | --- |
| `paper` | Page and sheet |
| `card` | Cards, others' bubbles, groups |
| `sunken` | Wells in a card, tonal buttons |
| `hairline` | Dividers, card outlines |
| `ink`, `inkMuted`, `inkFaint` | Main text; secondary text; mono labels, times and placeholders |
| `action`, `selfBubble` | Primary buttons, switches, cursor; own bubbles. Ink in Paper, green in Matrix |
| `onInk`, `onAction`, `onSelfBubble` | Content on them |
| `segmentedTrack`, `segmentedThumb`, `onSegmentedThumb` | Segmented control and its chosen label |
| `composerSurface`, `composerBorder` | Composer pill |
| `sectionLabel`, `instrument` | Section headers; beams, rings, ticks. Grey in Paper, green in Matrix |
| `link` | Opens on tap. Blue in Paper, green in Matrix |
| `accentGreen`, `accentOrange`, `accentPurple`, `accentRed` | See below |

The values are in `PaperPalette.kt`.

**What a hue means**

- **Green**: online, connected, delivered, verified, sharing live. Work still in progress is not green;
  a progress bar is `action`.
- **Orange**: you, a mention of you, unread, drafts, someone live in a chat.
- **Red**: failed, destructive, urgent, on air. **Purple**: reached through Nostr or the bridge.
- **A person's hue** belongs to that person: their name, dot, avatar, mark on the radar and voice in the
  walkie-talkie. It comes from `peerColors` by a stable hash that matches iOS and avoids orange.
- **Grey**: out of range, muted, off.

Every text and background pair is at least 4.5:1 and off controls at least 3:1. A new token goes into
all four palettes and into `PaperPaletteContrastTest`. For a wash, use the accent at 8% (14% in dark)
with a 1dp border of 28% (40%). Colours that change with a state go through
`animatePaperColorAsState`, so a theme change still repaints at once.

### Type

**Sans to read, mono to label.** The platform's sans carries prose, names, titles and buttons. Geist
Mono is the voice of the machine: times, delivery states, hops, sizes, geohashes, keys and countdowns.
Metadata whispers, in small mono *outside* what it describes, joined by `·`.

| Role | Size / line | Use |
| --- | --- | --- |
| `PaperType.display` | 34/40 Bold | The one headline of a full-screen moment |
| `PaperType.title` | 20/24 SemiBold | Sheet and hero titles |
| Header title | 17/22 SemiBold | Page headers |
| `titleMedium` | 16/22 SemiBold | Card titles |
| `bodyLarge` | 16/23 | Row titles, reading text |
| `bodyMedium` | 14/20 | Text in cards and dialogs |
| `bodySmall` | 12.5/17 | Line under a title, in `inkMuted` |
| `labelLarge` / `labelMedium` | 14/20 SemiBold / 12/16 | Buttons / chips |
| Message / sender | 15/21 / 13/16 SemiBold | Transcript |
| `PaperType.monoSection` | 11/16, +.1em | Section headers, uppercase |
| `PaperType.monoLabel` / `monoValue` | 10/14, +.08em / 12/17 | Times and states / values |

Weight and ink make the hierarchy, not more sizes. Take styles from the theme or `PaperType`: they drop
letter spacing for scripts that join their letters.

### Shape, space, depth

- **Corners** (`PaperShapes`): `Card` 22, `CardSmall` 16 (fields, menus, callouts), `Well` 12, `Chip`
  and `Pill` fully round, `Sheet` 28 on top. An inner corner is the outer one minus the gap.
- **Space** (`PaperSpacing`): `Screen` 16 at the sides, `Group` 20 between groups, `Card` 16 inside,
  `Label` 8 between a label and its card. Smaller gaps come in steps of 2: 4, 6, 8, 10, 12, 14.
- **Depth** (`PaperElevation`): `Flat` 0, `Raised` 6 for cards, `Floating` 12 for the composer and
  floating controls. Light palettes cast a soft tinted shadow. Dark ones, and Matrix light, draw a 1dp
  `hairline` instead (`useCardHairline`).
- Draw every surface with `paperSurface()` or `paperCard()`; they choose between shadow and hairline.
  Leave 12 of room for a shadow, or it is cut off.

### Icons

- `PaperIcons` is the only family: open outlines on a 24 grid, stroke 1.5, round ends. `ic_spec_*`
  drawables match. Never use Material `Icons`.
- Rows: `PaperRowIcon`, 22 in a 24 slot, 14 before the text. Buttons: 19, in the composer 20. Heads and
  empty states: `PaperHeroIcon` at 56 and 36 with a constant 1.9 stroke.
- **Colour**: `ink`, or `inkMuted` when quiet. An accent only for a state. Selected means a trailing check
  and a bold title, never an inverted tile.
- **One glyph per concept**: `Mesh` the mesh and its bridge, `RadioTower` radio range, `ShieldCheck` Tor
  and privacy, `Gauge` proof of work, `MapPin` a place, `Users` a group, `Hash` a channel, `Megaphone`
  a notice, `Pin` a pinned chat. A padlock means encrypted; draw it open and red only when that failed.
- Solid shapes are for state and playback: verified, favourite, bookmarked, play, pause.
- `BitChatIcon` is the mark, tinted `action`. It appears only beside the wordmark.
- Avatars keep their tinted disc, because it is the person. People are round, groups are a rounded
  square of their members. No emoji in our own UI; emoji are for people.

## 3. Touch and feedback

### Targets

- **48 × 48 is the least**, however small the drawing: a 40 disc, a 36 compact pill or a 34 chip sits
  centred in a 48 target. Rows are at least 56, menu rows 52. Only the emoji tabs are narrower, since
  they share the width of the screen.
- Neighbouring targets touch but never overlap. If a label and its icon do the same, they are one
  target, and the whole row is clickable, not just its text.
- A main action you hold or repeat gets the largest target at the bottom. The whole panel
  around the walkie-talkie's key is its target, not only the disc.
- Keep a control still while it is held. Reserve room for the hints and warnings that may appear.

### Press

| What | On touch down |
| --- | --- |
| Icon button | Dips to .86 on a bouncy spring, no ripple (`rememberPressScale`, `pressScaleClickable`) |
| Composer button / pill / card | .88 / .96 / .985 |
| Row, menu row | Ripple, clipped to the shape it is in, never a bare rectangle |
| Segmented, switch | No ripple: the thumb is the answer |

Disabled filled buttons turn `sunken` with `inkFaint`; other controls fade to 38%. Prefer leaving out
what cannot work to disabling it. A loading button keeps its size and gets a spinner for its icon.

### Gestures

- Tap does the obvious, hold offers more. Every hold is also reachable another way (a menu, a button, a
  TalkBack action). Use `Modifier.onHold`, or `onHoldAnywhere` over links and media; both knock.
- **A gesture that commits has the same four parts everywhere**: it follows the finger with resistance, it
  shows a mark that fills up, it knocks and changes at the threshold, and letting go decides. Coming
  back over the threshold disarms it.
- Swipe to reply: drag left, threshold 56, mark 34, sideways movement must win 1.5 to 1. Row swipe:
  toward the end is harmless (read), the other way is removal, in red.
- Hold to record or talk: cancel is a direction (slide away), not a second button to hit. Its target
  pulls like a magnet when the finger is near and turns red. Very short presses explain themselves.
- Hold, slide, release is one fluent movement: the reaction bar opens under the finger, the hovered
  emoji lifts with a tick, and letting go picks it.
- **Safety holds** (SOS, 1.5 s) are the exception: they commit when full. They run on real time, not on
  the system's animation speed, fill visibly, empty in 180 ms when let go, and ask TalkBack users with a
  dialog instead.
- Gestures that mean "forward" or "back" mirror in right-to-left. Physical directions (compass, map) do
  not.
- What destroys asks first, unless it can be undone. Then do it at once and offer "Undo" for 10 s.

### Haptics

One event, one sensation. A gesture without one feels broken; two for one event feels cheap.

| Moment | Feedback |
| --- | --- |
| A hold opened something, a threshold armed, a swipe committed | `LongPress` |
| Passing over slots or detents, crossing map cells | `SegmentTick`, on the map `KEYBOARD_TAP`; at most one per 28 ms |
| Chosen from a gesture | `Confirm` |
| Toggled a reaction, entered or left cancel, locked, flipped a switch in the camera | `ContextClick` |
| A light touch, a hop in the intro | `TextHandleMove` |
| Photo taken or kept, voice note started | `VIRTUAL_KEY` |
| Video started or stopped | `LONG_PRESS` |
| Failed, too short | `REJECT` |

`combinedClickable`, `onHold` and `AnnotatedClickableText` already knock; do not add a second. The radio
has its own vocabulary in `WalkieHaptics` with a fallback for simple motors. Movement by the app itself
(a fly-in, a list re-centring) is silent.

## 4. Components

The kit is in `core/ui/component/paper/`. Use it instead of raw Material components. If you need the
same thing a second time, put it in the kit.

| Need | Use |
| --- | --- |
| Main action | `PaperButton` `Primary`: 48 pill, 22 at the sides, label up to 2 lines, `loading`. `compact` draws it 36 high |
| Other actions | `Secondary` (1.5 outline), `Tonal` (in a card), `Text` ("Not now"), `Destructive` |
| Icon action | `PaperIconButton`: 40 disc, glyph 19; `flat = true` inside a card or the composer; `filled` for the armed one |
| Two or more actions of a header | `PaperIsland`: one 40 high pill, a 48 target for each, no line between them. `PaperIslandAction` is a glyph on it |
| Way out | `BackButton` on a page, `CloseButton` on a sheet |
| Settings, details | `PaperGroup` with `PaperRow`, `PaperToggleRow`, `PaperRowIcon`, `PaperDivider(startInset = PaperRowIconInset)` |
| One of 2 to 5 short options | `PaperSegmented`: at least 40 high, the thumb slides in 180 |
| Filter, optional choice | `PaperChip` (34, chosen is `action`) |
| One of many | A page with rows and a trailing check |
| On or off, amount | `PaperSwitch` (`checkedColor` green on a green card), `PaperSlider` |
| Search, text | `SearchField`; `paperTextFieldColors()` with `CardSmall`. Focus is `action` at 35% (dark 50%) |
| Progress | `PaperProgressBar` (3 high); a thin turning arc around an icon for a connection |
| Short facts | `MonoLabel`, `PaperBadge`, `PaperDot` (8), `PaperRuleLabel`, `PaperSectionHeader` |
| Advice, a problem | `PaperCallout`: sunken, with its action inside |
| Nothing here, loading | `PaperEmptyState`: glyph, title, one line, one action. The spinner takes the glyph's box |
| Menu | `PaperDropdownMenu` of `PaperMenuAction`: glyph and label, at most 300 wide, red for what destroys, a check for the chosen one. It keeps the keyboard open. Its shadow is at most 8, all that a popup has room for |
| Question | `PaperAlertDialog`: title, text, buttons, all from the start edge, no icon |
| Card spread over lazy items | `PaperCardSlice` |
| A person, or a chat's composer | `PeerAvatar` (40 in a 44 slot); `ChatInputSection` in every chat |

**Order of buttons**: the secondary first, the primary last, so it is at the end of a row or at the
bottom of a column. One primary per screen. If labels do not fit side by side, stack them.

## 5. Layout

### Page or sheet

- **Page** (`BitchatScreenContainer`): a place you go to. It slides in from the side, has a back arrow
  at the start and can lead further.
- **Sheet** (`BitchatBottomSheet`, a `SheetRoute`): a short task or tool over what you were doing. It
  opens fully over a scrim of 32% (60% in dark), has a grip (36 × 4) and an X at the end. It is always
  the last step: going on from it replaces it.
- Close a sheet from code with `isOpen` or `LocalSheetDismiss`, so it slides away. `LocalPresentation`
  tells shared headers which one they are in.

### Anatomy

- **Header**: `PageHeaderHeight` 52, title 17/22, an optional second line in `bodySmall`, one action at
  the end as a disc, more joined on a `PaperIsland`. It is the same height on every page, so the way back never moves; only a chat's grows
  with large text. Content fades out under it over 36, without a line. A chat runs on behind its
  header, 95% covered at the title (`headerFade`), and rests 28 below it. A page ends at the header,
  which shows its paper only while scrolled (`rememberTopBarAlpha`).
- **Order of content**: what needs action now, the main thing, related things, settings, and what
  destroys last. Label a group only if the label says something its rows do not.
- **Width**: at most 600, centred (`readableContentWidth()`).
- **Edges**: begin at `WindowInsets.pageTop` (status bar or cutout). Lists run behind the navigation bar
  and end with room for it; only a composer or a pinned button stays above it.
- **Pinned buttons** at the bottom for a flow's main action, with the content scrolling above them.
- **Long text gives way first.** Names are cut, counts, times and states never are. A pill moves below
  its text when they no longer fit side by side.
- **Lists of people and chats** keep one 44 avatar slot at the start, so names line up across cards. The
  newest comes first; pinned and urgent before that. Off or unreachable is grey, and lower.

### Chat

`ConversationScaffold` measures the composer first and pads the list by it, so neither ever covers a
message. Lists rest at the newest message, and only a reader who is there is moved by a new one.

- Bubble: at most 80% wide, inset 14, padding 15/10, corner 22 that tightens to 8 inside a run. Gap 3 in
  a run, 14 between runs. A run is one sender within 5 minutes.
- Yours is flat `selfBubble` at the end, theirs a raised `card` at the start. The sender's dot and name
  stand above the first of a run, the mono time and state under the last.
- Text colours on a bubble come from `PaperBubbleStyle`, so every message type works on both.
- **A message has its final size in its first frame**, and sending, sent and loaded look alike in size. Media
  reserve their real proportions (4:3 if unknown), a voice note is as high while it is processed.
- Composer: a floating pill, at least 52 high, corner 26, buttons 36 in 48. The disc at its start says who
  gets the message (`ComposerReachButton`); a new kind of message field needs one. What will be sent waits
  above the field and can be removed.
- Every new kind of message needs: a bubble or framed figure in the kit's style, sending, failed and
  retry states, reactions, reply and quote, the hold menu, a one-line preview without emoji, a
  notification text and a spoken description.

### States

Design each of these before you call a screen done.

| State | Rule |
| --- | --- |
| Empty | One sentence, and one action if it can help. On the instrument itself where there is one (an empty radar still sweeps) |
| Loading | A placeholder with the final size. An empty text waits 300 ms, so it never flashes before content |
| Slow | After 15 s say so and offer "Try again" (`rememberIsTakingTooLong`) |
| Offline | Say it at once (`rememberIsOnline`), not "Connecting…" |
| Not allowed | A card in place: glyph, title, one line, "Not now" and an ink pill. After a final denial it leads to the system settings |
| Off (Bluetooth, location) | A muted row or card with one button that turns it on |
| Failed | Red and in place, with the reason in plain words and the retry on the thing itself. What was written is kept |
| Busy elsewhere | Never interrupt a recording, a live stream or typing with a prompt |

## 6. Motion

**The rule: whatever can appear, disappear, change its size or change its position is animated.** The
helpers are in `PaperMotion.kt` in `:core:designsystem` for both apps.

| Instead of | Use |
| --- | --- |
| `if (visible) { … }` | `PaperReveal(visible) { … }` |
| `value?.let { … }` | `PaperReveal(value) { … }`, which keeps the last value until it has left |
| `if (isLoading) A() else B()` | `PaperSwap(state) { … }`; draw the state you are given |
| `items.forEach { Row(it) }` | `PaperRevealRows(items, key)` in a card, `PaperRevealEach` elsewhere |
| Text that may wrap differently | `Modifier.easedTextHeight()` |
| A number that changes | `AnimatedCount`; `SteadyLabel` where bold would push its neighbours |
| A lazy list | A stable key and `Modifier.animateItem()` on every item, labels too |
| A lazy list whose items resize themselves | `itemMotion()` with `rememberArrangedItems()` |
| `if (open) Sheet()` | `BitchatBottomSheet(isOpen = …)` |

`PaperRevealStyle`: `Row` in a column, `Inline` in a row, `Bar` under a header, `Overlay` for what
floats. Put padding and gaps *inside* what is revealed; outside, or from `spacedBy`, they snap.

### Times and curves

| What | In | Out |
| --- | --- | --- |
| Element | Fade 180, room 180 | Fade 120, room 180 |
| Floating element | Fade and scale from .8, 180 | 120 |
| Colour, tint | 120 | 120 |
| Page | Slides its full width, 240; the one below moves a quarter and dims to 88% | The same backwards, also under predictive back |
| Sheet | Slides up while the scrim fades in | Slides down, also when closed from code |
| Change of the root screen | Crossfade 180 | 180 |
| Header fade, compass, sheet-level | 240 | 240 |
| Composer's reach glyph | Fade 100 after 54, spring .62 / 700 from scale .6 | 90 |
| Reaction bar and menu | Spring .72 / 900 from scale .7 and .85 | 120 |
| New message | Spring 1 / 520, shared by the message and all that it pushes | Fades, then the room closes |

- `BitchatMotion`: `QUICK_MS` 120, `STANDARD_MS` 180, `EMPHASIZED_MS` 240. Use these for UI, with
  `FastOutSlowInEasing` where something moves. Leaving is faster than arriving.
- **Springs for what the finger moved**, starting with its speed; tweens for what the app decides.
- **One change, one movement.** What moves together shares one spec and one start. Turn a surface into
  its next form with one `progress` value rather than fading between two layouts.
- Interrupted motion goes on from where it is drawn, never from its old start or end.
- **Ambient motion is slow and means live**: a sweep of 8 s, a breath of 1400 to 1800 ms, an arc of
  1600 ms. It runs only while visible and stops when the state ends.
- Read values that change each frame in `graphicsLayer` or a draw block, not in composition.
- `MotionDurationScale` 0 means everything changes at once; the state must be right without any frame.

**Instant on purpose**: a screen's first content, the first load of a chat, more than six messages at
once, a jump from far away, a theme change, a field's hint once typing starts, and what follows a finger.
On the watch only the incoming screen moves, so that two screens never show through each other. Add an
exception only with a reason in the code.

## 7. Complex displays

The radar, the walkie-talkie, the globe, the camera and the intro are instruments: custom drawing that
still belongs to the paper around it. Build new ones by the same recipe.

### Recipe

1. **Write down the one question it answers** at a glance ("where are my people, and who needs me?").
   What does not help answer it goes into kit rows around it. Text and buttons stay real components.
2. **Split the logic from the drawing.** Layout, scale, physics and buffers are plain Kotlin with unit
   tests (`CrewRadarLayout`, `GlobeMath`, `WalkieRiverBuffer`, `LabelPlacer`). The canvas only draws.
3. **Animate by identity.** Between the data and the canvas sits a motion model keyed by person or place.
   Things enter, move and leave on their own; what is leaving is still drawn. The first values snap.
4. **Layer by how often things change.** Still structure, moving data and the ambient beam each get
   their own canvas or `graphicsLayer`. Turn or move the layer, do not redraw it.
5. **Own the clock.** A `withFrameNanos` loop runs only while something moves and ends at rest. At rest
   the display draws nothing. Limit a long frame, so a stall does not cause a leap.
6. **Allocate nothing per frame.** Reuse paths and arrays, keep measured text, cut geometry to the view.
7. **Structure is quiet, data is not.** Rings and ticks are a faint `instrument`. Hues belong to people
   and states. Glow only where `flatInstruments` is false.
8. **Labels never collide.** Place them by importance, keep the last slot on a tie so they do not flicker,
   give them a `card` patch and fade them. Leave one out before you let two overlap, and
   put none under a floating control.
9. **Size is relative, up to a limit.** Derive everything from the box; text keeps its sp. On a small
   phone the display shrinks before the controls do.
10. **It can be heard and operated without seeing it.** One spoken summary for the canvas, custom
    actions for its gestures, and the same facts in rows beside it.
11. **It degrades with grace.** Without a sensor, permission, data or animation there is still a true
    picture: north up without a compass, an idle sweep without people.

What follows is why each display is built the way it is. What it does is in
[`soft-paper-design.md`](soft-paper-design.md), and its measures are constants in its files.

### Crew radar

Question: where is my crew, and does anyone need me?

- **The order is the message.** An alert stands above everything, and the share control above the radar,
  because stopping has to be one tap away.
- **The beam is tied to the people**: it sets off a ping on everyone it passes. That makes it a radar
  rather than a spinner. It is a layer of its own that only turns.
- **Distance and direction are true.** Rings stand at round distances, the scale eases when someone
  moves out of it, and north is north.
- **Colour is people.** The dial is quiet, so a person's hue, red for urgent and orange for you stand out.

### Walkie-talkie

Question: who is talking, and do they hear me?

- **The hand stays on the key.** From the top: tuner, screen, key. Nothing further up is needed while
  talking, so level, time left, on air and cancel all show on the key itself.
- **One waveform for everybody** shows who talked when. It drains and rests when nobody speaks.
- **A tuner instead of tabs** takes any number of channels. A choice counts at once and the drawing
  catches up with it.
- **One layout, two materials**, made in one place: `WalkieDeckColors.of(palette)`.

### Globe and map

Question: where is something going on?

- **Full detail in every frame**, also while moving. It is smooth because it clips to the view and
  reuses its buffers, not because it draws less.
- **Area means people**, so a marker's radius is the square root of the count.
- **Travel shows distance**: long trips zoom out, travel and zoom in (`GlobeFlight`); short ones slide.
- Typing a geohash and moving the map are two views of one value.

### Tray, camera and video

Question: what am I about to send, and to whom? The name of the receiver is always on screen.

- **The picture is the screen.** `Darkroom` is black in every theme and its controls are translucent
  white, so on air can be the one strong colour.
- **One surface**: the tray's camera tile grows into the camera by one `progress`. There is no second
  sheet, and the keyboard does not make it jump.
- **One shutter** for photo, video and hands-free.
- **Taking is not sending.** A picture is reviewed and then waits above the composer. Only a live stream
  goes out directly, and it says so.

### Reactions

Question: which one? The message stays where it is while everything around it steps back behind a `paper`
scrim. The emoji bar and the menu come to it, and the list lifts if they would not fit. Hold, slide and
release is one movement.

### First Hop intro

It teaches by doing: you hold, and a "hi" hops from phone to phone until someone answers. One canvas
lives through all steps, and your dot becomes the middle of the radar. The copy says what the scene
shows, since the scene itself is silent for TalkBack. Skipping is always possible.

## 8. Words, languages, accessibility

**Words**
- Short, plain and from the reader's side. Say what happens, not how it works. Labels are 1 to 3 words,
  a line of explanation is one sentence, and most screens need none.
- Sentence case, no emoji. Buttons are verbs.
- Fixed words: geohash, teleport, PoW, npub, mesh, Tor, Nostr. Messages is the list of chats, Channels
  the places. Reach is always "Mesh over Bluetooth", "Mesh through other phones", "Over the
  internet" or "Not on the mesh".
  "Nearby" is only for what is physically close, such as the places around you. A video is "Video", a photo is "Photo".
- States are words ("Connecting 40%"), never only a colour or a dot. Times are words too: `24 min`.
- Private groups go by their name; `#` is for channels. Replies to typed commands are lowercase.
- Logs, raw errors, radio details and words like "APK" or "mesh islands" belong in Debug.

**Languages**
- Every text is a resource in every language, translated in the same change; unused ones are deleted from
  all files. `TranslationSyncTest` and lint check it. Outside of Compose use `Context.appStrings()`; a
  failure carries a `@StringRes`, never a sentence.
- Units, plurals and durations are resources. Tight spots (tabs, check-ins) need a word of about 11
  characters in every language.
- Use start and end, and mirror arrows and swipes. A message reads in the direction of its own language;
  codes, commands, amounts and `/@name` are left to right (`RtlBidiHelper`).

**Accessibility**
- Everything that can be tapped has a role and a spoken name; decorative glyphs have none. A row is one
  element. Counts and states are part of its description.
- Drags, holds and canvases have a `CustomAccessibilityAction` or a button that does the same.
- News that matters is a live region: one text that changes, not two that fade, or it is not read out.
- Containers grow with text: `heightIn(min = …)`, never a fixed height around text. Above font
  scale 1.3 a row of choices stacks two by two, and an action moves below its text.
- Colour is never the only sign. Pair it with a shape, a glyph or a word.

## 9. Watch

- One theme: `WearPaperPalette`, the phone's dark Paper on a true black page. No Matrix, no light theme,
  no shadows and no hairlines around cards. Take colours from `LocalPaperPalette`; Wear Material's
  `primary` is ink, as on the phone.
- Sans to read (`MessageBodyStyle` 14/18, names 13/15 SemiBold), mono for times, counts, durations and
  codes (`TimestampStyle` 10/12, `MonoValueStyle` 12/16).
- **No bubbles in a chat**: lines on black hold more. The name, its dot and the time stand above the first
  message of a run (`MessageRuns`, the same rule as on the phone), the rest follow without them.
- `PaperIcons` like the phone. Marks of 11 to 14 beside text come from `WearGlyphs`, with a heavier
  stroke.
- The app icon and the notification icon are the phone's BIT letters, ink on black, in the heavy cut of
  `ic_notification`.
- **Large areas stay dark at rest.** The walkie-talkie's key is a `card` disc, not a bright one, because
  its screen stays on. Red fills it, and the microphone of a voice note, only while on air.
- **The microphone works held or tapped.** Held, it records until the finger lifts. A tap opens the same
  view with the microphone off: a dark disc and "Tap to record". The next tap starts, and the one after
  sends. A cross closes it, as Back does. Too short to send never ends in nothing: it waits there again.
- **Canceling takes the red away**: the disc empties around a large cross and the rest turns grey.
- The same meaning of colours, the same people's hues and the same motion rule. Use `WearReveal`,
  `WearSwap` and `wearTween`, which respect the watch's reduced motion.
- Use Wear Material: `TransformingLazyColumn`, `EdgeButton`, rows of equal height. Keep its shape-aware
  padding (`withAdditionalPadding`, `withVerticalClearance`), and test round screens at 192.
- Header and action bar float over a list with constant padding and hide while reading back. Actions are
  48. One finger, a few seconds: main actions at the bottom. Text entry offers dictation when the watch
  has a speech recognizer, and typing remains available when it does not.
- Haptics are `WearHaptics`: `knock` started or received, `click` done, `reject` cancelled, `tick` small.

## 10. Working on UI

1. Look for the nearest existing screen and component, and copy its structure and wording.
2. Write down what the person wants at this moment and the one main action. Remove the rest.
3. List the states (section 5) and what changes between them. Each change gets its helper (section 6).
4. Build from the kit with tokens only. Keep state hoisted and pure logic testable.
5. Put texts into all languages, and add the screen's behaviour to `soft-paper-design.md`.

**Before you open a pull request**
- [ ] No hex colours, raw Material widgets, Material `Icons` or durations of your own.
- [ ] Every `if`, `?.let` and list on screen is eased; nothing jumps while loading, sending or failing.
- [ ] Every target is 48 or more; every hold and swipe has another way and one knock.
- [ ] Empty, loading, slow, offline, denied and failed all look right and lead on.
- [ ] Each fact is on screen once. No text could be cut without loss.
- [ ] Seen in all four palettes, on a small phone (360 × 640) and a large one, at the largest text, in a
      right-to-left language, and with animations off. TalkBack can do everything.
- [ ] Paper does not look like Matrix.
- [ ] Tests cover the logic and the motion (see `PaperMotionTest`, `ChatMotionTest`), and the contrast of
      new tokens. The pull request has before and after screenshots with made-up data.
