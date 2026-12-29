# Place Feed Specification (Android)

Place Feed replaces the legacy geohash Location Notes feature on Android with a full-featured, iOS-compatible per-place timeline backed by Nostr geo relays and routed through the shared Tor-aware transport.

## Protocol & Wire Format (iOS Parity)

All events use the shared Nostr wire format and are compatible with `permissionlesstech/bitchat` (iOS Place Feed):

- **Subscriptions** (all on the same relay sockets; nothing extra is opened per `REQ`):
  - Posts (`NostrFilter.placeFeedNotes`): `kinds: [1]`, `limit: 200`. Its EOSE completes the initial load.
  - Engagement (`NostrFilter.placeFeedEngagement`): `kinds: [7, 5]` (NIP-25 reactions, NIP-09 deletions), `limit: 500`. Separate from posts so a burst of reactions or deletions cannot crowd every post out of the backlog.
  - `#g` for both: `[centerGeohash]` plus its 8 same-precision neighbors when neighbor cells are enabled, or `[centerGeohash]` when disabled.
  - Missing targets (`NostrFilter.placeFeedNotesById`): at each posts or engagement EOSE (one per relay), thread roots and reacted-to posts that are referenced but not loaded are fetched by `ids` (`kinds: [1]`); only ids not yet requested in the session are asked for, at most 100 per request and 300 per session; the `REQ` stays open across relays and is closed once every requested id has arrived, or after 15 seconds (one relay's EOSE does not close it). After the backlog, a live reply or reaction pointing at an unloaded post triggers the same sweep after a 2-second delay.
  - Deletion watch (`NostrFilter.placeFeedDeletionsFor`): `kinds: [5]` with `#e` set to the loaded posts, replies and reactions (most recent 250 ids; notes first), since NIP-09 deletions from other Nostr clients need not carry a `g` tag. Refreshed at most every 3 seconds once the backlog is loaded; the new `REQ` opens before the previous one closes. Deletions still pass the same author checks. Fetched notes still must carry a subscribed `g` cell.
  - Opaque subscription IDs (`pfeed-<random>`) to avoid echoing geohashes in `REQ` IDs.
- **Posts & NIP-10 Threaded Replies (`kind 1`)**:
  - Required tag: `["g", "<lowercase-geohash>"]` (1–12 valid base32 characters).
  - Optional tags:
    - `["n", "<sanitized-nickname>"]` (control chars stripped, capped at 32 UTF-8 bytes)
    - `["expiration", "<unix-seconds>"]` (NIP-40; options `1h`, `6h`, `24h`, `7d`, or omitted for permanent `∞`)
    - `["t", "teleport"]` when published remotely
    - `["e", "<root-id>", "", "root"]`, `["e", "<reply-id>", "", "reply"]`, `["p", "<author-pubkey>"]` (NIP-10)
    - `["nonce", "<nonce>", "<target-bits>"]` (NIP-13 Proof of Work; `>= 8` committed & achieved leading zero bits qualifies for the verified PoW badge/filter)
    - `["imeta", "url https://...", "m image/...", "x <sha256-hex>", ...]` (NIP-92 Blossom image attachments, max 4 per post; public HTTPS + 64-hex SHA-256 + `image/*` MIME required; an optional `dim` is kept only as plain integers `WxH`, each 1–100000)
  - Inbound safety: Schnorr signature required, `content.length <= 16_000`, untrusted `["t", "urgent"]` ignored on public Nostr events, future `created_at` clamped to `now + 300s`, expired NIP-40 events dropped on ingest and pruned lazily every 60s.
- **Reactions (`kind 7`, NIP-25)**:
  - Tags: `["g", "<geohash>"]`, `["e", "<target-id>"]`, optional `["p", "<target-author-pubkey>"]`. Inbound reactions with several `e` tags target the last valid one (NIP-25).
  - Content: normalized single emoji grapheme (`<= 16` UTF-8 bytes); `""` and `"+"` map to `"❤️"`, `"-"` and arbitrary non-emoji text are ignored.
  - Toggling off emits a geohash-tagged NIP-09 deletion signed by whichever identity (per-place persona or public key) created the reaction.
- **Deletions (`kind 5`, NIP-09)**:
  - Tags: `["e", "<target-id>"]`, optional `["g", "<geohash>"]`.
  - Author-pubkey verified before removing a post, reply, or reaction.
  - Out-of-order deletions (common during descending relay backfill) are buffered per target ID (bounded LRU, capped at 64 `e` tags per deletion event) so delayed replays are suppressed on arrival.
- **Internet Gateway Carrier Interop (`0x28`)**:
  - When relays are disconnected, Place Feed posts/replies (`kind 1`), reactions (`kind 7`), and geohash-tagged deletions (`kind 5`) uplink to a reachable mesh peer advertising `PeerCapabilities.GATEWAY` via `TO_GATEWAY` carriers (respecting `LiveLocationPrivacyGate` tokens and never falling back to default relays when geo-relay lookup fails).
  - Enabled gateways with Place Feed open rebroadcast verified live relay events (and fresh `< 15m` backfill) with a canonical lowercase `g` tag as `FROM_GATEWAY` broadcasts. Offline peers passively inject verified `FROM_GATEWAY` Place Feed events only while Place Feed is explicitly open on a matching cell, through the same validation, expiration, dedup, and blocking pipeline as relay events. See `docs/MESH_BRIDGE_AND_GATEWAY.md`.

## Privacy & Identity Invariants

1. **Default unlinkable per-place persona**: Posts and reactions sign with the deterministic per-geohash key (`NostrIdentityBridge.deriveIdentity`) by default. The key is that of the cell the content is tagged with: a reply uses its thread's cell and a reaction uses the reacted-to post's cell, even when viewed from a neighboring center cell, so one cell's persona never appears in another cell. Such content is published to that cell's geo relays plus the center's, and the cell's relays are connected first (keeping the live-location token), since the session only connects the center's relays. Ownership is recognized across the center cell and its 8 neighbors. Persistent primary Nostr key posting is strictly opt-in and explicitly mirrored to default relays.
2. **Explicit activation only**: Place Feed never opens a live-location subscription passively from the chat timeline or channel sheet. Subscriptions start only when the user opens Place Feed from the top-bar button and stop when the sheet closes.
3. **Live location revocation**: Live-derived places require a valid `LiveLocationPrivacyGate` token and immediately close if live location access is disabled or revoked. Passive channel sampling (`GeohashNostrPrivacyPolicy.geohashesForSampling`) excludes `BUILDING` precision.
4. **Tor-routed, EXIF-stripped media**: Outbound images are decoded and re-encoded to JPEG to strip all EXIF/GPS metadata before uploading through the Tor-aware `BlossomClient`. Inbound images require an explicit tap to load by default (`PlaceFeedPreferences.autoLoadMedia = false`) and verify their SHA-256 digest before display.
5. **Panic wipe**: `PlaceFeedManager.resetForPanic()` cancels active subscriptions, stops timers, wipes all in-memory posts, replies, reactions, deletion caches, identity keys, `PlaceFeedPreferences`, and the `PlaceFeedMediaService` cache.

## UI Containment

All Place Feed UI is contained behind the top-bar Place Feed button (`PlaceFeedButton` in `ChatHeader.kt`). Opening it presents `PlaceFeedSheetPresenter`, where users can switch places, read, sort/filter/search, view and reply to threads, react, inspect/block authors, upload/view photos, and configure all Place Feed settings.

## Testing

Unit tests live under `app/src/test/kotlin/com/bitchat/android/nostr/placefeed/` and use only synthetic geohashes (`u4pruydq`) and synthetic identities.
