# Soft Paper design language

Soft Paper is the unified visual architecture of the Android phone client. It ships with two
complete themes—**Paper** (warm neutral paper + monochrome ink) and **Matrix** (pure white or true
OLED black + emerald/phosphor green)—each with **Light** and **Dark** modes, for four palettes
sharing one modern bubble and card layout. Geist Mono stays as the voice of the machine: small
uppercase labels for times, states, and identifiers.

## Principles

1. **One architecture, two themes.** Paper and Matrix share every component, spacing rhythm, and
   bubble/card layout; theme differences flow exclusively through `PaperPalette` semantic tokens
   (`action`, `selfBubble`, `segmented*`, `composer*`, `sectionLabel`, `useCardHairline`).
2. **Colour is information.** A peer's identity hue (a dot, a mention, a reply rail), green for
   links and "it worked" (and primary actions/own bubbles in Matrix), warm red for failures.
3. **Metadata whispers.** Times, delivery states, hop counts, sizes and IDs are tiny uppercase mono
   labels *outside* the thing they describe (`09:16 · READ · 2 HOPS`), never inside the reading
   line.
4. **Soft depth.** Cards lift with a diffuse tinted shadow by day and a one-pixel hairline when
   `useCardHairline` is enabled (all dark palettes, plus `LightMatrixPalette` so `#F2F6F2` cards
   detach crisply from `#FFFFFF`).
5. **Calm, generous targets.** Primary actions are 48dp pills, icon buttons are 40dp circles
   centered in a 48dp touch target, rows are at least 56dp tall.
6. **Sans to read, mono to label.** Both Paper and Matrix use the platform sans for readable prose
   and Geist Mono for labels and machine values.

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
| `accentGreen` | `#1B7E36` | `#5BC97A` | `#197E35` | `#32D74B` | Links, connected, success (`colorScheme.secondary`) |
| `accentRed` | `#C7320A` | `#FF7A59` | `#D70015` | `#FF453A` | Failures, destructive (`colorScheme.error`) |
| `accentOrange` | `#B54E08` | `#FF9F43` | `#B85000` | `#FF9F0A` | Self in mentions, unread DMs |
| `accentPurple` | `#7B42B5` | `#C08CF2` | `#7E3AF2` | `#BF5AF2` | Nostr reachability |

Every foreground/background pair across all four palettes—including `onAction`/`action`,
`onSelfBubble`/`selfBubble`, `onSegmentedThumb`/`segmentedThumb`, `sectionLabel`, and every accent
on `paper` and `card`—is verified to meet WCAG 2.1 AA (`>= 4.5:1`) in `PaperPaletteContrastTest`.

Type roles are in `ui/theme/Typography.kt`: the Material scale is sans; `PaperType.monoLabel`,
`monoSection` and `monoValue` are Geist Mono; `PaperType.title` and `display` are the headline
roles.

## Components

`core/ui/component/paper/` holds the modular kit (`PaperSurface.kt`, `PaperButtons.kt`,
`PaperLists.kt`, `PaperControls.kt`, `PaperOverlays.kt`). Prefer these over raw Material
components:

- `Modifier.paperCard()` / `paperSurface()`, `PaperCard`, `PaperCardSlice`, `PaperCallout`: lifted
  surfaces and sunken callouts.
- `PaperGroup` + `PaperRow` + `PaperToggleRow` + `PaperRowIcon` + `PaperDivider`: settings-style
  grouped lists.
- `PaperSectionHeader`, `MonoLabel`, `PaperRuleLabel`, `PaperBadge`: labels.
- `PaperButton` (`Primary`, `Secondary`, `Tonal`, `Destructive`, `Text`, with `loading`),
  `PaperIconButton` (40dp circle centered in a 48dp touch target).
- `PaperChip`, `PaperSegmented` (with `selectableGroup`/`selectable`), `PaperSwitch`,
  `paperTextFieldColors()`.
- `PaperProgressBar` (determinate or indeterminate), `PaperEmptyState` (with `loading`),
  `PaperDot`, `PaperDropdownMenu`, `PaperAlertDialog`.
- Sheets: `BitchatBottomSheet` (paper, grip, warm scrim), `BitchatSheetTopBar`,
  `BitchatSheetTitle(text, subtitle)`, `CloseButton`.
- Pages vs sheets: destinations pushed full screen (`BitchatScreenContainer`: network, private
  chat, about, channels, Place Feed, verification, debug) slide in from the side, so their header
  offers a `BackButton` at the start. Sheets (user actions, security check, walkie-talkie, group
  sheets, crew radar) keep the `CloseButton` at the end. `LocalPresentation` tells shared headers
  which one they are in; a sheet opened from inside a page still gets its close button.

## Chat transcript

- Other people: `card` bubbles, 22dp corners tightening to 8dp where cards of one run meet; a name
  with a peer-colour dot above the first card of a run.
- You: `selfBubble` cards (`ink` in Paper, emerald/phosphor green in Matrix) with `onSelfBubble`
  text, aligned to the end.
- Labels under the last card of a run: `09:16 ✓✓`. A failed send drops out of `selfBubble` onto a
  plain `card` with a red hairline, and its label turns red: `⚠ 09:16 NOT DELIVERED`.
- Images are framed figures with a caption line (`IMG · 1600×1200 · 184 KB`) and a thin progress
  bar while sending.
- Voice notes: a round play button, a bar waveform, and a mono duration.
- Ecash is a perforated ticket. Internet media is a dashed placeholder that never loads on its own.
- Chrome floats: the header is solid `paper` with a short fade under it, and the composer is its
  own `composerSurface` pill with the transcript fading out above it. Neither bar draws a rule.
