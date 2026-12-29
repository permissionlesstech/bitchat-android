# Mesh Bridge and Internet Gateway

Wire-compatible with iOS `NostrCarrierPacket`, `GatewayService`, and `BridgeService`.

## Overview

A single opt-in switch (**Settings → Mesh bridge**, off by default) enables two related roles:

1. **Internet Gateway (`PeerCapabilities.GATEWAY`, bit 2):** While online, accepts locally signed
   geohash channel events (`kind 20000`) and geohash-tagged Place Feed events (`kind 1` posts/replies,
   `kind 7` reactions, `kind 5` deletions) from nearby offline mesh peers over directed `TO_GATEWAY`
   carriers and publishes them to the geohash's Nostr relays; rebroadcasts inbound relay events for
   the active geohash channel or open Place Feed session onto the mesh as `FROM_GATEWAY` broadcasts.
2. **Mesh Bridge (`PeerCapabilities.BRIDGE`, bit 7):** Stitches disjoint Bluetooth mesh islands in
   the same precision-6 (~1.2 km) geohash cell (and its 8 neighbors) using `kind 20000` / `20001`
   rendezvous events tagged with `r` (cell), `n` (nickname), and `m` (radio-copy dedup hint).

Offline or non-opted-in peers require **no toggle**:
- Sending in a location channel or Place Feed (posts, NIP-10 replies, NIP-25 reactions, and NIP-09
  deletions) while relays are disconnected automatically uplinks via any reachable peer advertising
  `PeerCapabilities.GATEWAY`.
- Receiving `FROM_GATEWAY` and `FROM_BRIDGE` broadcasts over Bluetooth is always active and passive
  (leaks nothing). Place Feed `FROM_GATEWAY` events are injected only while Place Feed is explicitly
  open on a matching cell (center or enabled neighbors).

## Wire Format

### Packet Type `0x28` (`MessageType.NOSTR_CARRIER`)

Outer packet is intentionally unsigned (payload cap: 64 KiB in `PacketPayloadLimits`). Authenticity
rests on the carried Nostr event's Schnorr signature. Carriers are never stored in gossip sync.

TLV payload uses 1-byte type + 2-byte big-endian unsigned length:

| TLV | Meaning | Constraints |
| --- | --- | --- |
| `0x01` | Direction (`1` byte) | `0x01` `TO_GATEWAY` (directed), `0x02` `FROM_GATEWAY` (broadcast), `0x03` `TO_BRIDGE` (directed), `0x04` `FROM_BRIDGE` (broadcast) |
| `0x02` | Geohash (UTF-8) | `1..12` lowercase base32 chars (`6` chars for bridge directions) |
| `0x03` | Signed Nostr event JSON | `1..16,384` bytes |

Unknown TLV types are skipped for forward compatibility. Duplicate known TLVs, truncated frames,
trailing bytes, or addressing mismatches (e.g. broadcast `TO_GATEWAY`) fail closed.

### Gateway Carried Event Kinds & Validation

`TO_GATEWAY` (`0x01`) and `FROM_GATEWAY` (`0x02`) carriers permit only signed events with an exact
lowercase `["g", <geohash>]` tag matching the canonical carrier geohash, JSON payload `<= 16,384`
bytes, and no expired NIP-40 `["expiration", <epoch-seconds>]` tag:

| Kind | Meaning | Structural & Freshness Rules |
| --- | --- | --- |
| `20000` | Geohash channel ephemeral chat | `\|now - created_at\| <= 15m` |
| `1` | Place Feed post / NIP-10 reply | `content.length <= 16,000`; `TO_GATEWAY` `\|now - created_at\| <= 15m`, `FROM_GATEWAY` up to `24h` past / `15m` future |
| `7` | Place Feed NIP-25 reaction | Valid normalized single emoji grapheme (`""` / `"+"` / emoji `<= 16` UTF-8 bytes) and valid `e` tag; same age bounds as `kind 1` |
| `5` | Place Feed NIP-09 deletion | At least one valid 64-hex `e` tag plus matching lowercase `g` tag (non-geohash deletions are excluded); same age bounds as `kind 1` |

On gateways with Place Feed open, feed/engagement relay events older than 15 minutes are not
rebroadcast (preventing slow-relay historical backfill from flooding BLE airtime even after a faster
relay's EOSE), while fresh events (`<= 15m`), live missing-target root fetches (within `24h`), and
cached top-level thread roots referenced by a live reply or reaction (forwarded once within `24h`
and NIP-40 expiry bounds) rebroadcast within the shared 30/min downlink budget. All other event
kinds (DMs, metadata, presence, Blossom auth, etc.) fail closed.

### Announcement TLV `0x06`

When Mesh Bridge is enabled and has an active precision-6 rendezvous cell, `IdentityAnnouncement`
includes TLV `0x06` containing the 6-character UTF-8 cell so nearby mesh-only devices without GPS
can join the same rendezvous cell.

### Bridge Rendezvous Identity & Events

- Per-cell key derivation matches iOS: `NostrIdentityBridge.deriveIdentity("bridge|" + cell)`.
- Messages: `kind 20000`, tags `["r", cell]`, optional `["n", nickname]`, optional
  `["m", MeshMessageIdentity.stableID(sender, tsMs, content), sender, tsMs]`.
- Presence heartbeats: `kind 20001`, tags `[["r", cell]]`, empty content, sent every 4 minutes
  (throttled to ≥30 seconds).

## Loop Prevention & Resource Bounds

Enforced centrally in `CarrierRelayEngine`:

1. **Rule 1 (`meshBroadcastEventIds`, 512):** Events learned from `FROM_*` mesh broadcasts are
   never re-published to relays, re-uplinked, or re-broadcast. Marked only *after* Schnorr
   verification so forged copies cannot poison the cache.
2. **Rule 2 (`publishedEventIds`, 512):** Events this device published or uplinked are never
   re-published or downlink-rebroadcast (prevents self-echo doubling BLE airtime).
3. **Rule 3 (`rebroadcastEventIds`, 512):** Relay events are rebroadcast at most once, marked
   *after* broadcast so queue-overflow evictions remain retryable.
4. **Cheap-before-crypto gating:** Structural validation → dedup → bounded rate limit → Schnorr
   signature verification (`720/min` token bucket).
5. **Multi-gateway suppression:** Bridge downlinks wait a random `200..1500 ms` jitter window so
   multiple online gateways on the same island hear each other's broadcast and stand down.
6. **Authenticated-radio-wins reconciliation:** Bridge rows are keyed by Nostr event ID; `m` tags
   are untrusted hints only. When an authenticated radio copy arrives, `AppStateStore` removes any
   matching bridged alias and `BridgeEngine` cancels pending jittered downlinks.

## Privacy & Wear OS

- All Nostr relay traffic goes through `NostrRelayManager` (Tor-aware) and never falls back to
  default relays when a geo-relay lookup returns empty. Gateways publish accepted `TO_GATEWAY`
  events exclusively to geo relays (`includeDefaults = false`, `fallbackToDefaults = false`) and
  never mirror persistent-key Place Feed posts to default relays on a peer's behalf.
- Revoking live location (`LiveLocationPrivacyGate`) immediately tears down any live-derived cell,
  rendezvous subscription, active Place Feed gateway session, and pending live-derived gateway
  uplinks/downlinks.
- Outgoing `#mesh` sends capture an immutable `BridgeOutboundPolicy` synchronously so toggling
  bridge/nearby-only mid-send cannot leak radio-only messages.
- Panic wipe (`BridgeRuntime.wipe()`) synchronously revokes policy, clears preferences and caches,
  and closes subscriptions.
- Wear OS leaves `MeshBridgeTraffic.handler == null`: watches never advertise `GATEWAY` or `BRIDGE`
  bits or TLV `0x06`, while still relaying valid broadcast `0x28` carriers.
