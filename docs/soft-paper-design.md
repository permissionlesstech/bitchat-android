# Soft Paper design language

Soft Paper is the visual language of the Android client. It replaces the green-on-black
terminal look with a calm, tactile surface: warm paper behind everything, white cards for other
people and for grouped controls, and solid ink for the user's own voice. Geist Mono stays as the
voice of the machine: small uppercase labels for times, states and identifiers.

## Principles

1. **Two tones.** Paper behind, cards or ink in front. Every screen should read correctly in
   grey-scale before any colour is added.
2. **Colour is information.** A peer's identity hue (a dot, a mention, a reply rail), green for
   links and "it worked", warm red for failures. Decoration never gets a hue.
3. **Metadata whispers.** Times, delivery states, hop counts, sizes and IDs are tiny uppercase mono
   labels *outside* the thing they describe (`09:16 · READ · 2 HOPS`), never inside the reading
   line.
4. **Soft depth.** Cards lift with a diffuse tinted shadow by day and a one-pixel hairline at
   night. No hard borders, no heavy fills, no gradients.
5. **Calm, generous targets.** Primary actions are 48dp ink pills, icon buttons are 40dp paper
   circles, rows are at least 56dp tall.
6. **Sans to read, mono to label.** Everything people read uses the platform sans; Geist Mono is
   for labels and machine values. The text-only Matrix transcript keeps mono throughout as an
   opt-in alternative.

## Tokens

All Soft Paper tokens live in `app/src/main/java/com/bitchat/android/ui/theme/PaperPalette.kt`
(`LocalPaperPalette`), kept separate from `:core:designsystem`'s cross-platform `BitchatPalette`
so Wear OS stays on its own true-black OLED theme. Material colour schemes live in
`ui/theme/Theme.kt`.

| Token | Day | Night | Use |
| --- | --- | --- | --- |
| `paper` | `#F4F2EE` | `#121110` | Screen and sheet background (`colorScheme.background`/`surface`) |
| `card` | `#FFFFFF` | `#1D1C1A` | Cards, other people's bubbles, grouped rows |
| `sunken` | `#EBE7DF` | `#282623` | Wells inside cards, tonal buttons, segmented tracks |
| `hairline` | `#E2DED6` | `#2E2B28` | Dividers, night card outlines |
| `ink` | `#141414` | `#F2EFEA` | Text, own bubbles, primary buttons (`colorScheme.primary`) |
| `onInk` | `#F4F2EE` | `#141414` | Content on ink |
| `inkMuted` | `#5C5850` | `#B5B0A8` | Secondary text |
| `inkFaint` | `#6B6760` | `#969188` | Mono labels, placeholders (WCAG AA across paper, card, sunken) |
| `accentGreen` | `#1B7E36` | `#5BC97A` | Links, connected, success (`colorScheme.secondary`) |
| `accentRed` | `#C7320A` | `#FF7A59` | Failures, destructive (`colorScheme.error`) |
| `accentOrange` | `#B54E08` | `#FF9F43` | Self in mentions, unread DMs |
| `accentPurple` | `#7B42B5` | `#C08CF2` | Nostr reachability |

Each accent is paired with an explicit `onAccent*` foreground token (verified by
`PaperPaletteContrastTest`). `colorScheme.primary` is **ink**, not a hue: Material switches,
progress indicators and cursors therefore draw in ink. Use `palette.accentGreen` (or
`colorScheme.secondary`) when something must read as positive.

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
  sheets) keep the `CloseButton` at the end. `LocalPresentation` tells shared headers which one
  they are in; a sheet opened from inside a page still gets its close button.

## Chat transcript

- Other people: white cards, 22dp corners tightening to 8dp where cards of one run meet; a name
  with a peer-colour dot above the first card of a run.
- You: solid ink cards with paper-coloured text, aligned to the end.
- Labels under the last card of a run: `09:16 ✓✓`. A failed send drops out of ink onto a plain
  card with a warm red hairline, and its label turns red: `⚠ 09:16 NOT DELIVERED`.
- Images are printed figures: a white frame, a caption line (`IMG · 1600×1200 · 184 KB`) and a
  thin ink progress bar while sending.
- Voice notes: a round play button, a bar waveform and a mono duration.
- Ecash is a perforated paper ticket. Internet media is a dashed placeholder that never loads on
  its own.
- Chrome floats: the header is solid paper with a short fade under it, and the composer is its
  own card with the transcript fading out above it. Neither bar draws a rule.
