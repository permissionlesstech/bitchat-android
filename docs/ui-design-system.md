# bitchat Android UI design system ("Polished")

This document is the source of truth for how bitchat's phone UI looks and behaves. It
replaces the terminal-era styling (monospace everywhere, flat black, alpha-washed outlines)
with a modern messenger standard while keeping bitchat's identity: the green, the
privacy-first tone, and Geist Mono for the things that are genuinely technical.

## Principles

1. **Read like a messenger, not a log.** Body copy, titles, buttons and labels use the
   system sans (Roboto Flex / device default). Geist Mono is reserved for *data*:
   timestamps inside bubbles, `#abcd` peer suffixes, fingerprints, geohash codes, peer IDs,
   byte sizes in technical rows, and the debug sheet.
2. **Solid surfaces, no outlines.** Containers are separated by fill, not by hairlines.
   Bubbles, cards, fields and chips have no border. Use a divider only between rows inside
   a grouped card (inset to the text start).
3. **Colour means something.** bitchat green is the one brand accent: primary buttons, your
   own bubbles, active states, read receipts. A peer's stable colour appears in their name,
   avatar and mention chips, never as a wash over a whole surface. Orange stays reserved
   for "you / mentions of you"; purple for Nostr reachability; red only for errors and
   destructive actions.
4. **Grouped, iOS-quality settings.** Every sheet that lists options uses grouped sections:
   a muted section title, then a rounded card of rows with leading icon tiles.
5. **Calm motion, physical feedback.** Short springs (`BitchatMotion`), scale-on-press for
   icon buttons, no ripple on small glyphs. Nothing animates longer than 240 ms unless it
   represents real progress.
6. **Accessible by default.** 48 dp minimum touch targets, text contrast ≥ 4.5:1 for body
   copy (≥ 3:1 for large text and icons), content descriptions on every icon-only control,
   and layouts that survive 200% font scale.

## Tokens

All tokens live in `app/src/main/java/com/bitchat/android/ui/theme/`. Never hard-code a
colour, radius or font family in a screen; if a token is missing, add it there.

### Colour (`Theme.kt`, `BitchatPalette.kt`)

| Role | Dark | Light | Use |
|---|---|---|---|
| `background` | `#0B0D0C` | `#FFFFFF` | Chat canvas, full-screen pages |
| `palette.groupedBackground` | `#0B0D0C` | `#F2F4F3` | Sheet and settings background |
| `palette.card` (`surfaceContainer`) | `#161A18` | `#FFFFFF` | Grouped cards, list cards |
| `surfaceContainerHigh` | `#1C201E` | `#EEF1EF` | Incoming bubbles, fields, chips |
| `surfaceContainerHighest` | `#262B28` | `#E3E8E5` | Pressed / selected fills, tonal buttons |
| `onSurface` | `#F2F4F3` | `#0F1311` | Primary text |
| `onSurfaceVariant` | `#8F9A93` | `#5E6A63` | Secondary text, icons |
| `palette.textTertiary` | `#66716A` | `#8A948E` | Timestamps, placeholders, disabled |
| `outlineVariant` | `#222725` | `#E4E8E6` | Row dividers only |
| `primary` | `#32D74B` | `#198737` | Brand green: buttons, active, links to actions |
| `onPrimary` | `#04140A` | `#FFFFFF` | Text on primary |
| `palette.bubbleOwn` | `#32D74B` | `#34C759` | Your bubbles |
| `palette.onBubbleOwn` | `#04140A` | `#04140A` | Text on your bubbles |
| `palette.link` | `#5AC8FA` | `#0A66D6` | URLs in text |
| `error` | `#FF453A` | `#D70015` | Errors, destructive |

Peer colours keep the iOS-identical hue hash (`colorForPeer`); only saturation and value
change per theme. Avatars render the peer colour as a gradient disc with dark initials.

### Type (`Typography.kt`, `ChatVisualTokens.kt`)

| Style | Size / line | Weight | Use |
|---|---|---|---|
| `headlineLarge` | 30 / 36 | Bold | Onboarding titles |
| `headlineSmall` | 22 / 28 | SemiBold | Empty states, large sheet titles |
| `titleLarge` | 20 / 26 | SemiBold | Sheet titles |
| `titleMedium` | 17 / 22 | SemiBold | Chat header title, card titles |
| `titleSmall` | 15 / 20 | SemiBold | Row titles with emphasis |
| `bodyLarge` | 16 / 22 | Regular | Long-form copy, fields |
| `bodyMedium` | 15 / 20 | Regular | Row titles, message bodies |
| `bodySmall` | 13 / 18 | Regular | Row subtitles, captions |
| `labelLarge` | 15 / 20 | SemiBold | Buttons |
| `labelMedium` | 13 / 16 | SemiBold | Section titles, chips |
| `labelSmall` | 11 / 14 | Medium | Badges, tiny meta |
| `ChatVisualTokens.MetaStyle` | 11 / 14 mono | Medium | In-bubble time, sizes |

`BitchatFontFamily` is the sans UI family. `BitchatMonoFontFamily` is Geist Mono — use it
only for the data listed in principle 1.

### Shape

Material shapes: `extraSmall` 8, `small` 12, `medium` 16, `large` 20, `extraLarge` 28.
Bubbles 18 (6 on the joined side of a run, 4 at the tail). Sheets 28 on top. Buttons and
chips are fully rounded. Icon tiles 8. Cards 16.

### Spacing

4-pt grid. Screen and sheet horizontal margin 16. Card inner padding 16 horizontal,
row min height 52 (56 with a subtitle). Section gap 24, section title to card 8.

## Components (`core/ui/component/`)

| Component | Purpose |
|---|---|
| `BitchatAvatar` | Gradient disc with initial; sizes 26 / 30 / 40 / 56 |
| `GroupedSection` + `GroupedRow` | Settings and list cards with icon tiles, subtitles, trailing content |
| `IconTile` | 30 dp rounded tile with a white glyph on a semantic colour |
| `BitchatPrimaryButton` / `BitchatTonalButton` / `BitchatTextButton` | 50 dp pill buttons |
| `CircleIconButton` | 36 dp tonal circle for close, back and secondary actions |
| `BitchatTextField` | Filled, borderless, 14 dp radius field |
| `StatusPill` | Small rounded status/label chip |
| `EmptyState` | Icon, title and body for empty lists |
| `BitchatBottomSheet` / `BitchatSheetTopBar` | Sheet chrome: grabber, 28 dp corners, title + circular close |

## Chat surface

- **Bubbles.** Incoming: `surfaceContainerHigh`, onSurface text. Yours: solid
  `palette.bubbleOwn` with `palette.onBubbleOwn` text. No border, no alpha wash. Max width
  78% of the row. Runs from the same author merge: joined corners tighten to 6 dp, the
  last bubble of a run gets a 4 dp tail corner.
- **Attribution.** In group/public chats the author's name (peer colour, 13 sp semibold)
  heads the first bubble of a run with the `#abcd` suffix in mono at 55%; a 30 dp avatar
  sits beside the *last* bubble of a run. Your bubbles never show a name or avatar.
  Private 1:1 chats show neither (the header already says who it is).
- **Meta.** Time (mono 11 sp) and delivery ticks float at the bottom-right of the last
  line when it fits, otherwise on their own line. Over media they sit in a frosted pill.
- **Media.** Photos are frameless with 16 dp corners and the time pill overlaid; a sending
  photo keeps the block reveal and adds a progress ring with cancel. Voice notes: 40 dp
  round play button, rounded waveform bars, mono duration, playback speed chip. Files:
  coloured type tile, name, size, download/open button. Remote media: blurred placeholder
  card with a load button. Ecash: gold card with amount, mint and a Redeem button.
- **Reactions** sit as pills overlapping the bubble's bottom edge, cut out from the canvas.
- **System lines** are centred, muted, 12 sp, with an optional leading glyph.
- **Failure** is a red line under the bubble: "Not delivered · Retry".
- **Header**: translucent bar, back affordance, avatar(s), title (titleMedium), status line
  (bodySmall, muted) with a live dot, trailing circular actions.
- **Composer**: round attach button, filled pill field (`surfaceContainerHigh`, no border)
  with inline emoji/command affordance, and a 40 dp green mic / send button.

The terminal-style transcript remains available as the "Matrix" chat style in settings;
it keeps Geist Mono for the transcript only and uses the new colours and chrome.
