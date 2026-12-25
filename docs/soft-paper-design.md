# Soft Paper design language

Soft Paper is the unified visual architecture of the Android phone client. It ships with two
complete themes—**Paper** (warm neutral paper + monochrome ink) and **Matrix** (pure white or true
OLED black + emerald/phosphor green)—each with **Light** and **Dark** modes, for four palettes
sharing one modern bubble and card layout. Geist Mono stays as the voice of the machine: small
uppercase labels for times, states, and identifiers.

## Principles

1. **One architecture, two themes.** Paper and Matrix share every component, spacing rhythm, and
   bubble/card layout; theme differences flow exclusively through `PaperPalette` semantic tokens
   (`action`, `selfBubble`, `segmented*`, `composer*`, `sectionLabel`, `link`, `instrument`, `useCardHairline`,
   `flatInstruments`).
2. **Colour is information.** In Paper everything is ink until it has something to say: green when
   it is working or it worked, blue when it opens something, orange for you, red for failures, plum
   for the internet, and a peer's own hue for that peer. Matrix spends its green freely, on actions,
   links and instruments too; that is what sets the two apart.
3. **Metadata whispers.** Times, delivery states, hop counts, sizes and IDs are tiny uppercase mono
   labels *outside* the thing they describe (`09:16 · READ · 2 HOPS`), never inside the reading
   line.
4. **Soft depth.** Cards lift with a diffuse tinted shadow by day and a one-pixel hairline when
   `useCardHairline` is enabled (all dark palettes, plus `LightMatrixPalette` so `#F2F6F2` cards
   detach crisply from `#FFFFFF`).
5. **Calm, generous targets.** Primary actions are 48dp pills, icon buttons are 40dp circles
   centered in a 48dp touch target, rows are at least 56dp tall. Emoji tabs are the exception: they
   are 48dp tall but share the width of the screen.
6. **Sans to read, mono to label.** Both Paper and Matrix use the platform sans for readable prose
   and Geist Mono for labels and machine values.
7. **Glyphs are flat.** An icon sits directly on its page or card, never on a tile or disc of its
   own: the card is already the container. See [Icons](#icons).

## Themes & Tokens

All four palettes live in `app/src/main/java/com/bitchat/android/ui/theme/PaperPalette.kt`
(`LocalPaperPalette`), selected by `paperPaletteFor(darkTheme, mode)` where brightness comes from
`ThemePreferenceManager` (`System | Light | Dark`) and style comes from `ChatUiModeManager`
(`Paper | Matrix`, backwards-compatible with the persisted `"chat_ui_mode"` SharedPreferences key).
Tokens remain separate from `:core:designsystem`'s cross-platform `BitchatPalette` so Wear OS stays
on its own true-black OLED theme with zero diff. Material colour schemes live in
`ui/theme/Theme.kt`.

| Token | Paper Light | Paper Dark | Matrix Light | Matrix Dark (OLED) | Use |
| --- | --- | --- | --- | --- | --- |
| `paper` | `#F4F2EE` | `#121110` | `#FFFFFF` | `#000000` | Screen & sheet background (`colorScheme.background`/`surface`) |
| `card` | `#FFFFFF` | `#1D1C1A` | `#F2F6F2` | `#0E150E` | Cards, other people's bubbles, grouped rows |
| `sunken` | `#EBE7DF` | `#282623` | `#E7EDE7` | `#182118` | Wells inside cards, tonal buttons |
| `hairline` | `#E2DED6` | `#2E2B28` | `#D5E0D5` | `#263626` | Dividers, card outlines (`useCardHairline`) |
| `ink` | `#141414` | `#F2EFEA` | `#131A13` | `#F5F5F5` | Primary text |
| `onInk` | `#F4F2EE` | `#141414` | `#FFFFFF` | `#000000` | Content on `ink` |
| `inkMuted` | `#5C5850` | `#B5B0A8` | `#4C574C` | `#9AA69A` | Secondary text |
| `inkFaint` | `#6B6760` | `#969188` | `#616E61` | `#7E8E7E` | Mono labels, timestamps, placeholders |
| `action` | `#141414` | `#F2EFEA` | `#197E35` | `#32D74B` | Primary buttons, send, switches, chips, cursor, brand mark (`colorScheme.primary`) |
| `onAction` | `#F4F2EE` | `#141414` | `#FFFFFF` | `#000000` | Content on `action` |
| `selfBubble` | `#141414` | `#F2EFEA` | `#197E35` | `#32D74B` | Own chat bubbles & own reaction chips |
| `onSelfBubble` | `#F4F2EE` | `#141414` | `#FFFFFF` | `#000000` | Content on `selfBubble` |
| `segmentedTrack` | `#EBE7DF` | `#171614` | `#E7EDE7` | `#080C08` | Segmented control track |
| `segmentedThumb` | `#FFFFFF` | `#34312D` | `#FFFFFF` | `#163D1D` | Active segmented thumb |
| `onSegmentedThumb` | `#141414` | `#F2EFEA` | `#14692C` | `#B8F5C1` | Active segmented label |
| `composerSurface` | `#FFFFFF` | `#1D1C1A` | `#FAFAFA` | `#0B0B0B` | Floating composer pill fill |
| `composerBorder` | `#E2DED6` | `#2E2B28` | `#CBD6CB` | `#2C392E` | Floating composer pill border |
| `sectionLabel` | `#6B6760` | `#969188` | `#197E35` | `#32D74B` | Uppercase mono section headers |
| `accentGreen` | `#2F7A45` | `#7DC493` | `#197E35` | `#32D74B` | Working or worked: online, connected, delivered, verified, sharing (`colorScheme.secondary`) |
| `link` | `#2A549E` | `#93B4E8` | `#197E35` | `#32D74B` | Links, typed commands, "Redeem in wallet", the flash on a quoted message |
| `instrument` | `#6B6760` | `#969188` | `#197E35` | `#32D74B` | Radar beams, rings and ticks |
| `accentRed` | `#B3261E` | `#F0806E` | `#D70015` | `#FF453A` | Failures, destructive (`colorScheme.error`) |
| `accentOrange` | `#B54E08` | `#E9A45B` | `#B85000` | `#FF9F0A` | You: self in mentions, on air, unread DMs |
| `accentPurple` | `#83407E` | `#D69BD0` | `#7E3AF2` | `#BF5AF2` | Nostr reachability |

Every foreground/background pair across all four palettes—including `onAction`/`action`,
`onSelfBubble`/`selfBubble`, `onSegmentedThumb`/`segmentedThumb`, `sectionLabel`, and every accent
on `paper` and `card`—is verified to meet WCAG 2.1 AA (`>= 4.5:1`) in `PaperPaletteContrastTest`.

Type roles are in `ui/theme/Typography.kt`: the Material scale is sans; `PaperType.monoLabel`,
`monoSection` and `monoValue` are Geist Mono; `PaperType.title` and `display` are the headline
roles.

## Components

`core/ui/component/paper/` holds the modular kit (`PaperSurface.kt`, `PaperButtons.kt`,
`PaperLists.kt`, `PaperIcons.kt`, `PaperControls.kt`, `PaperOverlays.kt`). Prefer these over raw Material
components:

- `Modifier.paperCard()` / `paperSurface()`, `PaperCard`, `PaperCardSlice`, `PaperCallout`: lifted
  surfaces and sunken callouts.
- `PaperGroup` + `PaperRow` + `PaperToggleRow` + `PaperRowIcon` + `PaperDivider`: settings-style
  grouped lists.
- `PaperSectionHeader`, `MonoLabel`, `PaperRuleLabel`, `PaperBadge`: labels.
- `PaperButton` (`Primary`, `Secondary`, `Tonal`, `Destructive`, `Text`, with `loading`),
  `PaperIconButton` (40dp circle centered in a 48dp touch target).
- `PaperChip`, `PaperSegmented` (with `selectableGroup`/`selectable`), `PaperSwitch`, `PaperSlider`,
  `paperTextFieldColors()`.
- `PaperProgressBar` (determinate or indeterminate), `PaperEmptyState` (with `loading`),
  `PaperDot`, `PaperDropdownMenu`, `PaperAlertDialog`.
- Every menu is a list of `PaperMenuAction`s: a glyph and a label per line with hairlines between
  them, red for what destroys, a check in a menu that picks one of several. A menu's shadow is at
  most 8dp tall, which is all the room a popup window has for it.
- `PaperAlertDialog` starts at one edge: title, text, then the buttons. It has no icon, which would
  centre its title and make dialogs differ.
- Focused fields share the message field's outline: `action` at 35% (50% at night). Every search
  field is `SearchField`, a white pill with a button that empties it. A field in a form or dialog is
  `PaperShapes.CardSmall`.
- Sheets: `BitchatBottomSheet` (paper, grip, warm scrim), `BitchatSheetTopBar`,
  `BitchatSheetTitle(text, subtitle)`, `CloseButton`.
- Pages vs sheets: destinations pushed full screen (`BitchatScreenContainer`: messages, private
  chat, the overview of a person or group, what was shared in a chat, profile, settings, channels, Place Feed, notices, verification, debug) slide in from the side, so their header
  offers a `BackButton` at the start. Sheets (user actions, security check, walkie-talkie, new
  group, adding members, crew radar) keep the `CloseButton` at the end. `LocalPresentation` tells shared headers
  which one they are in; a sheet opened from inside a page still gets its close button.
- Every header, the chat's included, is `PageHeaderHeight` (52dp) tall, so the way back stays in one
  place from page to page. A second line under a title (a group's member count, how a person can be
  reached) is `bodySmall` in `inkMuted`, so a narrow screen cuts the name, never the count. A chat's
  header grows with large text and the transcript starts below its measured height.
- Pages, sheets and the chat start at `WindowInsets.pageTop`: the status bar, or the camera cutout
  where that reaches lower.
- Lists in pages and sheets run on behind the navigation bar and fade under the header once scrolled
  (`rememberTopBarAlpha`). Only a composer or a pinned button stays above the bar.
- A choice from a long list (the app language) is a page of its own with a trailing check, not a
  menu over the screen.
- Pages and the chat are at most `ContentMaxWidth` (600dp) wide and centred on the paper
  (`Modifier.readableContentWidth()`), so a tablet does not stretch a row across the screen.
- An off `PaperSwitch` draws its knob and outline in `inkMuted`, at least 3:1 against its track and
  the card in every palette. A switch on a green card turns green when on (`checkedColor`).
- `PaperSegmented` slides its thumb between options instead of jumping, and has no press ripple.

## Motion

Whatever can appear, disappear, change its size or change its position is animated. Nothing pops in
or out. The helpers are in `PaperMotion.kt` in `:core:designsystem`, for phone and watch, and use the times of `BitchatMotion`.

| Instead of | Use |
| --- | --- |
| `if (visible) { … }` | `PaperReveal(visible) { … }` |
| `value?.let { … }`, `if (value == null) return` | `PaperReveal(value) { … }`, which keeps the last value until it has left |
| `if (isLoading) A() else B()` | `PaperSwap(state) { … }` |
| `items.forEach { Row(it) }` in a card | `PaperRevealRows(items, key) { … }`, or `PaperRevealEach` in another layout |
| Text that may wrap to more lines | `Modifier.easedTextHeight()` |
| A lazy list | A key and `Modifier.animateItem()` on every item, its labels included |
| A lazy list whose items also change their own height | `itemMotion()` with `rememberArrangedItems()` (`PaperLazyItems.kt`) |
| `if (showsSheet) Sheet()` closed from code | `BitchatBottomSheet(isOpen = …)` |

- `PaperRevealStyle` says how room is made: `Row` in a column, `Inline` in a row, `Bar` for a bar
  under a header, `Overlay` where nothing else has to move.
- Padding and gaps belong inside what is revealed. Outside it, or from `spacedBy`, they snap.
- What is on its way out goes on showing what it showed.
- What the eye follows on a canvas (dots, names, frames) is eased by key, like `GlobeMarkerAnimator`.
- Times follow the system's animation speed. With animations off, everything changes at once.

At once on purpose: the first load of a chat and more than six messages arriving together, the jump
to the newest message from far up, the hint of the message field once typing starts, and what follows
a finger.

## Icons

Every glyph is an open outline from one family, `PaperIcons` (`PaperIcons.kt`, drawn from Lucide on a
24 grid with a 1.5 stroke and round ends). The `ic_spec_*` drawables are drawn at the same weight,
so the two mix in one list. Do not add Material `Icons`: their heavier stroke and filled variants
read as a second family.

| Where | How |
| --- | --- |
| List and settings rows | `PaperRowIcon`: 22dp glyph in a 24dp slot, 14dp before the text. Dividers start at `PaperRowIconInset`. |
| Middle or head of a page | `PaperHeroIcon` at `PaperHeroIconSize` (56dp) |
| Empty and loading states | `PaperEmptyState`: `PaperHeroIcon` at `PaperEmptyIconSize` (36dp); the spinner takes the same box |
| Buttons inside a card or composer | `PaperIconButton(flat = true)`: a bare glyph, still a 48dp target |
| Header buttons, floating controls, armed send | `PaperIconButton`: a disc, because nothing else contains them |

- **Stroke.** `PaperHeroIcon` holds its stroke at 1.9dp, so a large glyph stays as fine as a small one.
- **Colour.** `ink`, or `inkMuted` when the row is quiet. An accent only when it says something: red
  for destructive or failed, green for live or verified. Work still in progress is not green yet:
  an upload bar is `action`.
- **Selection.** A trailing check, with the row's glyph in `ink` and its title bold. Never an inverted
  tile.
- **One glyph per concept.** The mesh, its links and the mesh bridge are `Mesh`, staying in radio range
  is `RadioTower`, Tor and privacy are `ShieldCheck`, proof of work is `Gauge`, a place is `MapPin`, a
  group is `Users`, a channel is `Hash`, a notice is `Megaphone` (`Pin` is a pinned chat).
- **Solid shapes** are kept for state and playback: small verified badges, favourites, bookmarked,
  play and pause, and the bearing arrow in Crew Radar.
- **Avatars** keep their tinted disc: it is the person's identity, not an icon's container.
- **The mark** is `BitChatIcon`: the filled chat bubble with BIT cut out of it, tinted `action`. It
  stands before the wordmark on the card at the top of settings and in the First Hop welcome,
  and on the hotspot download page.

## Permissions, startup and recovery

- A fresh install opens on the First Hop welcome, once: a held "hi" hops across phones while the
  bitchat mark nods along, then a name, then **Turn on nearby chat**, which lands in chat with
  Android's dialog over the nearby card. Skipping lands there too, without the dialog. Updates never show it.
- There are no permission steps: each permission is asked for where it is used. Nearby chat is a
  `card` in the empty timeline with a hero glyph, then a slim row under the header. The other
  prompts are cards above the composer, with **Not now** as a text button before the ink pill.
- A row for something that is off (people list, walkie-talkie, groups, the Permissions group in
  settings) has a muted line glyph and a compact tonal pill, which moves below the text when it
  would not fit beside it.
- `OnboardingPrompt` remains for full-screen states: a `PaperHeroIcon`, a headline and one short
  explanation below the bitchat wordmark, with the primary pill last. While a request is in flight
  the pill keeps its place and shows a spinner.
- The startup error and wipe recovery screens are that prompt with a red glyph; the wipe one has a
  destructive pill.

## Crew Radar

- The order is alert, sharing, radar, crew. An alert or a running share is a tinted card with a
  hairline in its accent (red or green); everything else is a plain `card`.
- The beam and rings use `instrument` and the compass `action`, so in Paper the only colours on the
  dial are people: their own hue, `accentRed` when urgent, `accentOrange` for ourselves.
- Share durations and the four check-ins (Safe, Moving, Meetup, Need help) are segmented tracks. In
  large type the check-ins stand two by two, so no word breaks apart.
- **SOS** is one solid red button. It sends after a hold of 1.5 seconds, which fills it; a tap does
  nothing. The hold is real time: it ignores the system's animation speed, so a touch does not send
  with animations off. TalkBack asks for a confirmation instead of a hold.
- When the radar is centered on someone else, "Distances from linus" says so once, under the dial.
- The three rings stand at round distances, such as 200, 400 and 600 m (`radarScaleMeters`).
- Names and ring distances sit on a small `card` patch, so the rings and the beam never run through
  them. The Compass toggle is solid `action` when on.
- An SOS or a call for help shows in the group chat too: the radar icon turns red with a dot, and a
  red bar under the header names who asked and opens the radar. In Messages its group comes first, in
  red with a siren and what was asked, and the header's Messages button carries a red `!`. All of
  this lasts until it ends, also in a muted group. Our own call shows none of it.

## Header and profiles

- The main header has three targets: your avatar (your profile), the current channel with an arrow
  and its people count (Channels) and Messages, a paper disc like every header button, with an
  orange dot while something is unread, or the red `!` of a call for help. Muted conversations never
  raise the dot. The avatar opens the profile at once. Two more quick taps on the same spot ask to
  erase everything (`QuickTaps`), whatever page has opened there.
- **Your profile** holds your nickname, your QR code, the scanner and Settings. A tap on the code
  fills the screen with it on white, at full brightness, in every theme. "Erase everything" is
  the last row of Settings, in red.
- **The scanner always answers.** A code that is not ours, has expired, is your own or belongs to
  someone who is not around says so in a card (`QrScanCard`), as do the check of a good one, its
  result, and 20 seconds without an answer. A camera or hotspot permission that Android no longer
  asks for leads to the system settings.
- In a private chat the avatar and name are one target, which reaches to the actions on the right.
  It opens the overview, a page of its own: a large avatar, the name and one line of state
  (`OverviewHero`), then round buttons for what to do now (`OverviewActions`): Message (a person
  only), Walkie-talkie and Mute, which is filled with `action` while on. The chat stays open behind
  it. Actions that cannot work are left out and the rest stay centred: Walkie-talkie needs someone
  on the mesh, Favorite needs more than a Nostr key.
- **A person** goes on with Verify and Favorite, Shared, the groups in common and Block. **A group**
  goes on with Crew radar, Shared, its members and Leave. Members lead to their profile, whose
  Message opens a chat; admins also get the ⋮ menu to manage them. Going back retraces the pages.
- **Shared** is one line of the latest photos, videos and files (`SharedMediaStrip`). When there are
  more, its label leads to all of them: photos and videos as a grid, files as a list. A video tile
  carries its length. Sections with nothing in them
  are not shown.
- The Crew radar row says the one thing that matters now: who asked for help (red), then our own
  sharing, then how many others share. It never reads the location itself.
- A chat is encrypted unless the header says otherwise: a lock appears only when the secure session
  failed, open and red. A failed session is red everywhere, even for a verified person.
- Blocking covers every identity we know, mesh and Nostr, and closes the chat. It asks first, from a
  message as from the profile, and works on someone who has left.
  Everyone blocked is listed in Settings, with a button to unblock them. Their profile and their row
  in Messages offer it too.
- Removing a verification asks too: it takes meeting again to undo.

## Conversation

- **Arrival.** A new message rises from behind the composer and pushes the conversation up ahead of
  it, as one movement on one spring. A time label that moves on to the next
  message folds away within that movement. This happens only while the reader rests on the newest
  message. Someone reading further up is never moved, except by sending: then the chat glides down
  to the new message in one go, or jumps there from far up.
- **Reply.** Dragging a message to the left, wherever in its row, replies to it. The arrow behind it
  turns to ink, with a knock, once letting go is enough. The long-press menu offers the same.
- **Knock.** Every long press that opens something knocks once (`HapticFeedbackType.LongPress`).
  `combinedClickable`, `Modifier.onHold`, `Modifier.onHoldAnywhere` and `AnnotatedClickableText` do
  this themselves, so callers add none. Where a long press would open nothing, there is none.
- **Composer.** Every chat has the same `ChatInputSection`: `@` suggests who can be mentioned there
  and `/` the commands that work there (`ComposerSuggestions.kt`). A chat passes who can be
  mentioned; it keeps no suggestions of its own. "+" and microphone are missing only where no
  media can be sent: location channels, people met in one, and contacts on plain Nostr clients.
  Every chat, public or private, keeps its own unsent text. It never shows in another chat.
  Messages shows "Draft: …" in orange on everyone whose chat has some.
- **Attaching.** The "+" beside the field opens the tray with the camera, the gallery and files (see
  "Tray, camera and video"); it turns into a × while the tray is open. Holding it opens the camera
  at once. It stays there while text is typed. File and video are missing where only photos and
  voice notes arrive: groups, and people out of range. A photo, video or file waits above the field in a card that
  names who will see it, until Send, whether it was picked or just taken with the camera. Text goes out after it as its own message. Every chat keeps its
  own attachment, and none shows in another chat.
- **Nothing sends itself.** A voice note goes out only when the finger lifts. A red ring around the
  microphone fills over the 10 seconds, the last three count down ("3 s left"), and then the field
  says "Full. Let go to send", except over the cancel button. Sliding away still cancels. With large text the word "Cancel" gives way
  first, so the time never wraps. A tap where there is no walkie-talkie shows "Hold to record".
- **Nothing fails silently.** What went wrong with a picked photo, video or file or the microphone shows in a
  card above the field, and what is wrong with the camera in place of its picture, with "Open settings" where only the system settings help. A first private photo
  says "Connecting to …" while it waits, and returns above the field if that fails. "Tap to retry" is under what failed in every chat. What nobody nearby can take is not a
  failure in a public chat: like text, the mesh keeps it for those who come near, and its card stops loading.
- **Replying from a notification** that fails turns the notification into "Reply to alice not
  sent" with the text. It opens the chat, where the message can be sent again, or waits in the
  message field below what was typed there. The conversation stays unread.
- **Seen.** Sending anything, not only text, brings the chat to its end. The arrow that leads back
  there counts what others wrote since the newest message that was on screen (`countUnseenBelow`).
- **Bridge.** While the mesh bridge is on, the button at the start of the composer shows how far a
  message goes and opens a menu that names both choices in a few words.
- **Press.** Round buttons dip under the finger instead of showing a ripple. A ripple is always
  clipped to the shape it is in, never a bare rectangle.

## Channels

- "Nearby" with its transport comes first, then one card with a row for each place around you, wider
  with every row. A row shows the level and the name of the place, or the geohash while the name is
  unknown. A people count is shown only when there is one.
- **Teleport** opens the map. Its geohash is a text field, so a place can also be typed.
  Any other move of the map replaces the typed text, so the button always names the place shown.
- Place Feed is a row of this page, not a header button. Notices is one too, in the card of "Nearby",
  because it is about the same people.
- **No endless spinner.** A search for the location says after 15 seconds that it found nothing yet
  and offers "Try again" (`LocationSearchRow`). Without internet, Place Feed says "You're offline"
  instead of "Connecting…" (`Waiting.kt`).
- On the map, city names keep clear of each other, of every city dot, activity circle and control,
  of the crosshair and of the selected cell's frame: the more important city keeps its name. A name
  that has no room on the right of its dot goes to its left. The zoom buttons move up above the
  card where it would cover them.
- An area's activity on the map counts the smaller areas inside it, so a region is not "quiet" while
  one of its cities is busy.
- Times are words: `24 min`, `Disappears in 22 h`. The line under a name is sentence case in the sans;
  proof of work stays on it as `PoW 16`.
- The identity chip opens a menu with "Anonymous here" and "My public profile". One tap never
  switches identity.
- A post has one left edge: the identity dot, the line under the name, the text and the reactions
  start at the same point. Reactions are the chat's `ReactionChip`, sunken on the white card.
- Holding a post anywhere, also on a link, opens the menu behind its "⋯" (`Modifier.onHoldAnywhere`).
  Links open the browser, a loaded photo opens full screen, and "Copy text" is in the menu.
- Every place keeps its unsent post and every thread its unsent reply until they are sent, and a
  panic wipe clears them. What went wrong shows in a card above the field, in the feed and in a
  thread.
- The message field is the chat's: centred text, the same focus outline, a shadow nothing clips.
- Filters scroll clear of the sort button; "teleported" is never the part of the title that gets cut.

## Notices

- The page uses Place Feed's cards, menu, chips and field (`PostField`, `ChoiceChip`, `PostMenuButton`).
  What differs is that a notice has no thread, and that "Urgent" is a chip beside the lifetime.
- New notices are announced by one line under the header of the nearby chat, in semibold, with a red
  "Urgent" where it applies and a count from two on. It is there only until the page was opened.
- Hiding is a plain menu row. Blocking and deleting are red and ask first.

## Walkie-talkie

- `WalkieDeckColors.of(palette)` picks its materials. In Matrix it is lit hardware: a phosphor
  screen with scanlines, glass chips and a glowing key in the channel's colour.
- In Paper (`flatInstruments`) it is stationery: a plain `card`, a solid `action` chip and key, no
  glow and no rules on the screen. The key turns `accentRed` while you talk, the same red as a
  voice note recording in the message field.
- Names and statements use the sans in Paper; times and hints stay mono.
- The composer's microphone opens it: a tap opens the walkie-talkie, a hold records a voice note.
  The microphone fills with `accentOrange` while someone is talking live in the conversation, and
  with `accentRed` while it records. Recording shows "Cancel ›" beside the waveform; slide to it.
- Its header is the one every sheet has.
- Nearby and private groups share the `action` colour, people keep their own. Anything but Nearby
  carries a padlock.

## Chat transcript

- Other people: `card` bubbles, 22dp corners tightening to 8dp where cards of one run meet; a name
  with a peer-colour dot above the first card of a run.
- You: `selfBubble` cards (`ink` in Paper, emerald/phosphor green in Matrix) with `onSelfBubble`
  text, aligned to the end.
- Files show a `File` outline in their type's colour beside the name and a `PDF · 180 KB` line.
- Labels under the last card of a run: the time and one mark. Its shape says the state: a clock while
  sending, one check when sent, two when delivered, two green ones when read. While a file is going
  out the label also shows how far along it is, `09:16 · 42%`, with the clock. A failed send drops out of
  `selfBubble` onto a plain `card` with a red hairline, and its label turns red and sends it again
  on tap: `⚠ NOT DELIVERED · TAP TO RETRY`. A failed check-in opens Crew Radar instead, because it
  has to go out with its status and a fresh position.
- System lines ("Joined the local mesh") are plain centred `inkMuted` text with no dot; a tap shows
  their time beneath, a long press offers Copy and nothing else.
- Mentions are coloured text in the person's colour. Only a mention of you also gets a soft rounded
  `accentOrange` background, drawn behind the text (`ROUNDED_HIGHLIGHT_TAG`) and kept inside the
  spaces around the name.
- `/hug` and `/slap` read as a centred line without a bubble. Only those exact sentences do, so
  nobody can write a line that looks like an announcement of the app.
- Times follow the phone's clock setting: `21:05` or `9:05 PM`.
- A private chat opens complete and at its newest message. Its history loads before the screen is
  pushed; a slow one leaves the page empty until it is all there, never showing a part of it. The
  messages stay in place while the page slides away.
- Leaving a chat goes back to where it was opened from: Messages, or the channel behind it.
- Holding a message near the composer lifts the conversation, so the menu always fits below it.
- Images are framed figures without a caption, and a thin progress bar while sending.
- **Full screen**, a photo names its sender and time at the bottom, and can be shared or saved. Two
  fingers or a double tap zoom. While zoomed in, one finger moves the photo, and turns the page only
  from its edge (`PhotoZoom`). Shared copies lie in the cache, which a panic wipe clears.
- **A file** opens on tap in whatever app handles it. "Save file" is in its menu.
- The menu of a message leads to "View profile" where the chat does not already.
- Day labels name today and yesterday. Older ones are a date: "Fri, Dec 18".
- A message of up to six emoji is large and has no bubble.
- Names appear only where more than two people can write, never in a private chat.
- An empty chat says one thing: "No messages yet", or the person's avatar and name with "Say hi".
  Where the reader has to do something first, it says what: "No one nearby yet" goes on with how to
  change that and a button to the channels, and the walkie-talkie does the same in one line. It is
  set like every `PaperEmptyState`. Reactions whose message is gone do not count as messages.
- Typing `/` lists one plain line per command. A chosen command shows its next step. Commands that
  also have a button still work but are not listed.
- Voice notes: a round play button, a bar waveform, and a mono duration. One plays at a time in the
  whole app (`VoiceNotePlayback`). It plays on while the chat scrolls, and stops when the reader
  leaves the chat, records, or opens the walkie-talkie. A paused one goes on where it stopped.
- Links, names and channels inside a text are links for TalkBack too (`AnnotatedClickableText`
  marks them). Tapping a sender's name says "Mention …" there.
- Ecash is a perforated ticket. Internet media is a dashed placeholder that never loads on its own.
- Chrome floats: the header is solid `paper` with a short fade under it, and the composer is its
  own `composerSurface` pill with the transcript fading out above it. Neither bar draws a rule.
- Lists run behind the navigation bar and end with room for it. Only the top bar covers content,
  with the same short fade.
- Work in progress (a handshake, Tor connecting) is a thin turning arc around its icon, never a
  glow.

## Tray, camera and video

- The composer's "+" opens a tray: a live camera tile beside `card` tiles for Gallery and Go live,
  with a line for File below. The tile grows into the camera without a second sheet. Gallery and File
  close the tray and open the phone's own pickers; what is picked waits above the field.
- The top of the camera names who gets the picture, in the words of the attachment card. That matters
  most for a live stream, which is seen at once and goes out as it stops.
- The tray is paper. The camera, the live viewer and the players are a `Darkroom`, like the photo
  viewer: black in every theme, translucent white controls, and accents from the night palette of the
  current style.
- One shutter does both. A tap takes a photo, a hold records and sliding to the lock keeps recording.
  In VIDEO a tap starts and stops. Without a camera it is dimmed.
- PHOTO and VIDEO are a `PaperSegmented` under the shutter, with no line of text below it.
- Video is private until the user says otherwise. "Live broadcast" is a switch on the picture that is
  off, and on only for who came by way of Go live; even then nothing goes out before the shutter is
  pressed. Switched on, it shows the quality above it, or why there will be a clip instead of a stream.
- The shutter is felt each time it does something: a photo, a start and a stop, also one at the time
  limit. So are the switches around it: mode, lens, quality and microphone.
- The backdrop around the picture is the scene, blurred. It follows the scene slowly and never pulses.
- A photo or a clip is looked at before it is kept. "Retake" goes back, the check puts it above the
  field, exactly where the shutter was. It is not the send arrow, because nothing is sent yet.
- A clip rests on its first picture until a tap plays it, over and over. Its timeline lies between it
  and the check; where there is too little room the picture gets smaller, never the check lower. The
  yellow frame (`TrimYellow`) holds what is kept: an end that is dragged shows its picture and its time
  in tenths, and stops one second from the other with a tick. Anywhere else moves the white playhead.
- On air is one strong red in every theme, the darkroom's `accentRed`: the frame around the picture,
  its glow, the shutter and the dot beside `LIVE`. On another person's stream the whole badge is red,
  also in the chat. Nothing else on a live picture is coloured until the signal
  gets weak: then the bars turn orange, then red.
- A video in the chat is the same framed figure as a photo, with a play button and its length. While
  it is sent it has the photo's cancel button and a white progress bar. Its player names the sender
  and the time and can share and save, as the photo viewer does.
- Text on a picture sits on a dark pill. Times are mono; "Reconnecting…" is a sentence, so it is sans.
- Where video cannot be delivered (private groups, contacts off the mesh) the tray and the camera only
  offer photos. There is no disabled button to explain.
- In previews and replies a video is called "Video", as a photo is "Photo".

## Messages

- People and groups share one card: a group with a call for help, then pinned, then newest first. Favorites we have not
  written with follow in the same card; channels, people nearby and bridged people get a card each.
- Every row starts with a 44dp avatar slot, so names line up across the whole screen. People are
  round. Groups are a rounded square that shows their first four members, us last and in orange.
- Someone out of range has a grey avatar and a muted name. Green marks a mesh link, purple Nostr.
- Swipe toward the end to mark as read (ink on sunken), the other way to delete or leave (red).
  A long press offers the same actions, plus pin and mute.
- Deleting a chat happens at once and offers "Undo" for 10 seconds, or longer if Android asks for
  it. The offer survives a rotation or theme change. The chat's photos, voice notes and files are
  deleted when it ends. Leaving a group cannot be undone, so it asks. Leaving a channel
  deletes its messages, so it asks as well.
- An unread count is orange, or grey in a muted conversation.
- A preview names a photo or voice message in words, without an emoji, and times read as they do in
  the chat. A group goes by its plain name everywhere: `#` is for channels.
- "New group" is an ink pill that floats over the list and shrinks to its plus while scrolled.

## Text and languages

- Every text exists in every language. A new or changed English text is translated in the same
  change, and one that is no longer used is removed from all files. `TranslationSyncTest` checks
  names and placeholders; lint reports what is missing.
- No English in the code. What has no composable, such as `CommandProcessor`, takes `Context.appStrings()`;
  a state that can fail carries a `@StringRes`, never a finished sentence or an exception's message.
  Replies to commands are lowercase, like the commands.
- Titles, labels and buttons are in sentence case. Only names keep their capitals: Place Feed, Tor,
  Nostr, Wi-Fi Aware.
- Settings say what something does for the reader, without "APK", "ARM64" or "mesh islands". A state
  is written out ("Connecting 40%"), never only a coloured dot.
- How a person can be reached is said in the same words everywhere: "Nearby over Bluetooth", "Nearby
  through other phones", "Over the internet", "Not nearby".
- Units and lengths of time come from the strings too: `41/h` and `~5000 km` are `41/ч` in Russian.
- Texts in tight spots (segmented tabs, check-ins, compass letters) need a short word, about 11
  characters. Private groups go by their name, without `#`.
- Each message reads in the direction of its own language, whatever the app's language is.
  Commands, codes, amounts and `/@name` are always left to right (`RtlBidiHelper`).
- Scripts that join their letters, such as Arabic and Devanagari, get no letter spacing. Use
  `PaperType` and the theme typography, which handle this.
- Colours that animate use `animatePaperColorAsState`, so switching theme repaints at once instead
  of fading through mixed colours.
