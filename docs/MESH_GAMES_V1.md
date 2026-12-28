# Mesh Games v1 Specification

Mesh Games lets BitChat users play classic turn-based games (such as Chess), local party games, and
mesh-native proximity/multi-hop games over Bluetooth mesh without cellular reception—such as on a
train moving between cell towers—while discovering and installing community game scripts over Nostr
or directly from nearby peers offline.

This document specifies the wire protocol, Nostr script format, content-hash pinning, four-tier
trust and warning model, deterministic JavaScript sandbox, declarative Soft Paper UI primitives,
privacy controls, and persistence invariants. It is designed for Android and iOS wire parity.

---

## 1. Design Principles & Non-Goals

1. **Offline-first & train-resilient:** Multiplayer matches run purely over Bluetooth Low Energy
   (and Wi-Fi Aware when available), auto-pause when links drop, and seamlessly resync missed moves
   via deterministic log-hash diffs on reconnect.
2. **Clear MPM vs. Non-MPM distinction:** Every game declares its supported modes and displays a
   distinct badge and filter:
   - **MPM (Multiplayer Mesh):** `MPM · 1v1`, `MPM · Room` (2–8 players), `MPM · Mesh-Native`
     (multi-hop / proximity mechanics).
   - **Non-MPM:** `Solo`, `Pass & Play` (single-device offline play).
3. **Zero WebView attack surface:** Game scripts are pure ES2020 deterministic JavaScript reducers
   rendering through native Compose/SwiftUI Soft Paper UI primitives. Scripts have zero access to
   networking, DOM, filesystem, contacts, chat history, clocks, or cryptographic keys.
4. **Privacy-preserving advertisement:** Passive `ANNOUNCE` frames never leak a user's list of
   installed games (which would fingerprint the device across journeys). Only an anonymous
   `MPM_GAMES` capability bit is advertised passively; specific games are advertised only via an
   opt-in, auto-expiring **Open to Play** beacon or an explicit on-demand peer query.
5. **Fail-closed security & anti-rugpull pinning:** Every third-party script is pinned by exact
   SHA-256 hash (no silent auto-updates), verified by Schnorr signature, classified into a four-tier
   trust model, and gated by a high-friction risk warning for unverified authors.
6. **Non-goals for v1:** Remote online multiplayer over Nostr relays, spectator streams, separate
   in-match chat drawers, local W/L leaderboards, and Cashu ecash wagers are intentionally excluded
   from v1 to keep the core protocol and UX focused. Wear OS relays game packets in v1 and defers
   watch-playable declarative games to v2.

---

## 2. Gameplay Modes & Fairness Models

### 2.1 Modes

| Mode ID | MPM? | Players | Transport | Example |
| --- | --- | --- | --- | --- |
| `mpm_1v1` | Yes | 2 | Noise-encrypted `GAME_SIGNAL` (`0x22`) | Chess |
| `mpm_room` | Yes | 2–8 | Noise invites + ChaCha20-Poly1305 `GAME_BROADCAST` (`0x2E`) | Liar's Dice |
| `mpm_mesh_native` | Yes | 2–8 | Encrypted `ROOM_FRAME` + scoped `PROXIMITY_PING` (`0x2E`) | Mesh Hot Potato, Signal Foxhunt |
| `pass_and_play` | No | 2+ | Local device only | Chess (Pass & Play) |
| `solo` | No | 1 | Local device only | 2048 Paper, Chess vs. Bot |

### 2.2 Anti-Cheat & State Authority

Every game manifest declares one primary fairness model (`fairness` tag), displayed in the match
header:

1. **`deterministic` (Peer-Validated Log):** Every player executes the identical content-hash-pinned
   JS reducer on the ordered, hash-chained move log (`prevHash = SHA256(prevEvent)`). Illegal moves,
   out-of-turn moves, or forged state transitions are rejected locally by every participant without
   needing a trusted server. Used by Chess.
2. **`commit_reveal` (Cryptographic Fairness for Randomness / Hidden Picks):** The host SDK provides
   a native Commit-Reveal RNG primitive. Each participant commits `SHA256(matchId || round || nonce)`
   before revealing `nonce`; the round seed is `SHA256(sorted reveals)` and is passed to the script
   via `ctx.rng`. Used by Liar's Dice, Battleship, and Mesh Hot Potato's hidden fuse duration.
3. **`host_dealt` (Optional Room Host Authority):** For complex hidden-role party games (e.g., Mafia)
   where full mental-poker protocols are impractical over BLE, the match creator may send encrypted
   per-player private deal payloads over Noise `GAME_SIGNAL`. The match header prominently labels
   such sessions `HOST-DEALT` so players know the host holds hidden deal authority.

---

## 3. Wire Protocol (Cross-Client Android / iOS Contract)

### 3.1 Capability Bit (`ANNOUNCE` TLV `0x05` & Authenticated `PEER_STATE` `0x21`)

- **`PeerCapabilities.MPM_GAMES`:** bit `11` (`1L shl 11`, value `0x0800`, minimal little-endian
  bytes `00 08`).
- Bit 11 is a runtime phone capability (`MeshGamesTraffic.effectiveCapabilities(...)`), included in
  `PeerCapabilities.DYNAMIC_RUNTIME_MASK`.
- Phone clients with `MeshGamesRuntime` active set bit 11 in `ANNOUNCE` and `PEER_STATE`.
- Wear OS leaves `MeshGamesTraffic.handler == null` in v1, never sets bit 11, and relays valid
  broadcast `GAME_BROADCAST` frames transparently.

### 3.2 Directed Noise Payload: `NoisePayloadType.GAME_SIGNAL` (`0x22`)

Carried inside `MessageType.NOISE_ENCRYPTED` (`0x11`), addressed to a specific recipient peer over
an authenticated Noise session. Never broadcast.

Payload format: `version(1 byte = 0x01) || subtype(1 byte) || TLVs...`
Each TLV uses `type(1 byte) || length(2 bytes big-endian) || value(length bytes)`. Unknown TLVs are
skipped; duplicate known TLVs, unknown version, or truncated frames fail closed.

| Subtype | Name | Purpose |
| --- | --- | --- |
| `0x01` | `CATALOG_QUERY` | On-demand request for a peer's open-to-play / shareable MPM games |
| `0x02` | `CATALOG_REPLY` | Response carrying up to 16 `(gameSlug, sha256Prefix8, version, openToPlay)` entries |
| `0x03` | `CHALLENGE_OFFER` | 1v1 or Room invite: `matchId(16)`, `gameSlug`, `scriptSha256(32)`, `mode`, `fairness`, `commitment(32)`, optional `roomKey(32)`, optional `roster` |
| `0x04` | `CHALLENGE_ACCEPT` | Accepts `matchId(16)` with matching `scriptSha256(32)` and responder `commitment(32)` |
| `0x05` | `CHALLENGE_DECLINE` | Declines `matchId(16)` with optional reason (`declined`, `missing_script`, `version_mismatch`, `busy`) |
| `0x06` | `CHALLENGE_CANCEL` | Cancels an outstanding invite or resigns/leaves an active match |
| `0x07` | `GAME_EVENT` | Hash-chained deterministic move/turn/commit/reveal event (`matchId(16)`, `seq(u32)`, `prevHash(32)`, `eventJson`, optional `commitHash(32)`, optional `revealNonce(32)`, optional `privateDeal`) |
| `0x08` | `SYNC_REQUEST` | Reconnect catch-up: `matchId(16)`, `lastSeq(u32)`, `tipHash(32)` |
| `0x09` | `SYNC_RESPONSE` | Ordered batch of missing `GAME_EVENT` records from `lastSeq + 1` up to sender tip |
| `0x0A` | `SCRIPT_BEAM_OFFER` | Offline BLE "Share & Play" offer: `beamId(16)`, `gameSlug`, `scriptSha256(32)`, `totalBytes(u32)`, `totalChunks(u16)`, `authorPubkey(32)` |
| `0x0B` | `SCRIPT_BEAM_ACCEPT` | Receiver opts in to download the offered Nostr event chunks (`beamId(16)`, `accepted(1)`) |
| `0x0C` | `SCRIPT_BEAM_CHUNK` | Chunk of raw UTF-8 signed Nostr `kind 31995` event JSON (`beamId(16)`, `chunkIndex(u16)`, `totalChunks(u16)`, `chunkBytes <= 1024`) |

**Common TLV Field Types:**

| TLV | Field | Encoding |
| --- | --- | --- |
| `0x01` | `matchId` / `beamId` | 16 raw bytes |
| `0x02` | `gameSlug` | UTF-8, `1..64` bytes (`[a-z0-9-]`) |
| `0x03` | `scriptSha256` | 32 raw bytes |
| `0x04` | `mode` | UTF-8 mode ID (`1..32` bytes) |
| `0x05` | `seq` | 4-byte unsigned big-endian integer |
| `0x06` | `prevHash` | 32 raw bytes (all-zero for `seq == 0`) |
| `0x07` | `payloadJson` / `chunkBytes` | UTF-8 JSON (`<= 4,096` B) or beam chunk (`<= 1,024` B) |
| `0x08` | `commitment` | 32 raw bytes |
| `0x09` | `revealNonce` | 32 raw bytes |
| `0x0A` | `roomKey` | 32 raw bytes (ChaCha20-Poly1305 symmetric key for `mpm_room`/`mpm_mesh_native`) |
| `0x0B` | `reason` / `version` | UTF-8 (`<= 64` bytes) |
| `0x0C` | `catalogEntries` | Repeated `[slugLen(1)][slug][shaPrefix(8)][flags(1)]` |
| `0x0D` | `chunkMeta` | `chunkIndex(2 BE) || totalChunks(2 BE) || totalBytes(4 BE)` |
| `0x0E` | `authorPubkey` | 32 raw bytes (x-only Nostr pubkey) |
| `0x0F` | `roster` | Repeated `[playerTokenLen(1)][playerToken][peerId(8)]` |

### 3.3 Broadcast Packet: `MessageType.GAME_BROADCAST` (`0x2E`)

Outer packet: broadcast (`recipientID == SpecialRecipients.BROADCAST`), Ed25519-signed by sender's
verified announcement key, TTL = `MESSAGE_TTL_HOPS`.

- **Payload cap (`PacketPayloadLimits`):** `4,096` bytes (`CONTROL_BYTES`), matching `VOICE_FRAME`,
  `VIDEO_FRAME`, and `BOARD_POST`.
- **Freshness:** Must be within `±30 seconds` of receiver wall clock. Stale or future packets are
  dropped and never relayed.
- **Gossip sync:** Explicitly excluded from `GossipSyncManager` and `SyncTypeFlags` (ephemeral
  beacons and live frames are never archived in gossip sync).

Payload format: `version(1 byte = 0x01) || kind(1 byte) || TLVs...`

| Kind | Name | Contents & Security |
| --- | --- | --- |
| `0x01` | `OPEN_TO_PLAY_BEACON` | Opt-in advertisement of up to 8 `(gameSlug, sha256Prefix8)` entries + `expiresAtMs(8 BE)`. Emitted only while user has Open to Play active. |
| `0x02` | `ROOM_FRAME` | `matchId(16)` + `seq(4 BE)` + `nonce(12)` + ChaCha20-Poly1305 ciphertext (`AAD = "bitchat-game-v1" || matchId || seq`) encrypting a `GAME_EVENT` TLV payload so relays cannot inspect moves or hidden state. |
| `0x03` | `PROXIMITY_PING` | `matchId(16)` + `opaquePlayerToken(8)` + `epochSec(8 BE)` + `mac(16)` (`HMAC-SHA256(roomKey, matchId || token || epochSec)[0..16]`). Relays forward the packet without seeing identities; participants compute hop count (`MAX_TTL - ttl`) and quantized BLE RSSI band. |

---

## 4. BLE Advertisement, Privacy & Anti-Spam

### 4.1 Hybrid Discovery Flow

1. **Passive baseline (Zero fingerprinting):** Normal `ANNOUNCE` packets set only bit 11
   (`MPM_GAMES`). Nearby observers can tell a peer runs a games-capable BitChat build, never which
   games are installed.
2. **Opt-in "Open to Play" Beacon:**
   - Off by default on every app launch and cleared on Panic Wipe.
   - User picks one or more installed MPM games and toggles **Open to Play**.
   - Auto-expires after **30 minutes** by default (configurable up to **2 hours**, or automatically
     stops when leaving the Games screen if "Only while in Games" is selected).
   - Broadcasts `OPEN_TO_PLAY_BEACON` every 20 seconds (capped at 8 game entries) while active.
3. **On-Demand Peer Query:**
   - Opening a peer's profile or tapping **Nearby** inside Games sends `CATALOG_QUERY` over Noise to
     connected peers advertising `MPM_GAMES`.
   - The peer responds with `CATALOG_REPLY` listing only games they marked shareable / open-to-play
     (or their built-in MPM games when queried by a Favorite/Verified contact).

### 4.2 Challenge Spam Protection

- **Blocked peers:** All `GAME_SIGNAL` and `GAME_BROADCAST` packets from blocked fingerprints/peers
  are silently dropped before parsing game payloads.
- **Nearby strangers:** Rate-limited to at most **3 challenges per minute per peer** and **10 total
  pending stranger challenges**. Stranger invites surface as a quiet, dismissible banner inside
  Games / Nearby chat (never an intrusive modal interruption).
- **Verified / Favorite contacts:** Surface immediately as an interactive in-chat Challenge Card
  with **Accept** and **Decline** actions.

---

## 5. Nostr Script Distribution, Offline BLE Beaming & Security

### 5.1 Nostr Event Format (`kind 31995`)

Game scripts are distributed as Nostr parameterized replaceable (addressable) events using
**`kind 31995`** (`APP_GAME_SCRIPT`), fetched over BitChat's existing Tor-aware `NostrRelayManager`
only when the user explicitly opens **Games → Discover** (mirroring `PlaceFeedManager` privacy
containment).

```json
{
  "kind": 31995,
  "pubkey": "<64-hex-author-pubkey>",
  "created_at": 1766918400,
  "tags": [
    ["d", "chess"],
    ["name", "Chess"],
    ["summary", "Classic 8x8 chess over BLE mesh or pass-and-play"],
    ["version", "1.0.0"],
    ["mpm", "true"],
    ["modes", "mpm_1v1,pass_and_play,solo"],
    ["players", "1-2"],
    ["caps", "mesh_1v1"],
    ["fairness", "deterministic"],
    ["runtime", "bitchat-js-v1"],
    ["icon", "chess"],
    ["sha256", "<64-hex-sha256-of-content>"],
    ["t", "bitchat-game"]
  ],
  "content": "// Pure ES2020 deterministic JS script (<= 64 KiB UTF-8)\n..."
}
```

**Mandatory Ingest Validation (Fail-Closed):**
1. Valid BIP-340 Schnorr signature (`event.isValidSignature()`).
2. `content.toByteArray(UTF_8).size in 1..65_536`.
3. `SHA256(content)` equals the lowercase 64-hex `sha256` tag.
4. `runtime == "bitchat-js-v1"`.
5. `d` tag matches `^[a-z0-9][a-z0-9-]{1,62}$`; `name` sanitized (control chars stripped, `<= 48` chars).
6. All declared `caps` and `modes` are recognized allowlisted values.
7. Script passes static sandbox parse check before installation.

### 5.2 Offline BLE "Share & Play" Beaming

When Player A challenges Player B to an MPM game on a train without internet and Player B lacks the
script (or has a different pinned `sha256`):
1. Player B replies `CHALLENGE_DECLINE(reason = "missing_script" | "version_mismatch")`.
2. Player A can tap **Beam game over BLE**, sending `SCRIPT_BEAM_OFFER` over Noise.
3. Player B sees an explicit offer ("Alice wants to share **Liar's Dice** (14 KB)") and taps
   **Download & Review** (`SCRIPT_BEAM_ACCEPT`).
4. Player A streams the exact signed Nostr `kind 31995` JSON event in `<= 1,024 B` Noise chunks
   (hard cap: 64 KiB / 64 chunks; built-in games are never beamed since both builds bundle them).
5. Player B verifies the Schnorr signature + `sha256` + static parse, evaluates the **Four-Tier Trust
   Model**, and displays the **exact same pre-install security warning** before installing and
   resuming the challenge.

### 5.3 Anti-Rugpull Content-Hash Pinning

- Every installed script is keyed and pinned by `(authorPubkey, dTag, sha256)`.
- **Zero silent auto-updates:** If an author publishes a newer `kind 31995` event with the same `d`
  tag and a different `sha256`, the existing pinned installation keeps running untouched. The UI
  shows an **Update available** badge; updating requires explicit user action and re-runs the full
  trust/permission review.
- **MPM exact hash match:** Two peers can play an MPM match only when both hold the exact same
  `scriptSha256`, preventing state divergence and silent rule tampering.

### 5.4 Four-Tier Trust Model & Mandatory Pre-Install Warning

| Tier | Criteria | Install Experience |
| --- | --- | --- |
| **1. Built-in** | Bundled inside app assets; maintainer-audited exact `sha256` | Pre-installed; no warning |
| **2. Reputable** | Signed by a maintainer-curated key, **OR** signed by a locally Verified/Favorite contact (`PlaceFeedTrustResolver`), **OR** carrying `>= 2` valid NIP-32 audit attestations (`kind 1985`, namespace `bitchat.game.audit`, label `pass`) from trusted pubkeys for that exact `sha256` | Compact trust card showing trust source, declared permissions, and `sha256` prefix |
| **3. Unknown / Unverified** | Valid Nostr signature, author not in Tiers 1–2 | **Mandatory high-friction security warning:** warns that unverified Nostr scripts are untrusted community code that may contain bugs or misleading UI text; displays full `npub`, exact `sha256`, every requested capability permission (`mesh_1v1`, `mesh_proximity`, etc.), collapsible plaintext JS source viewer, and an explicit **"I understand the risks"** checkbox required to enable Install |
| **4. Blocked / Revoked** | Author pubkey is locally blocked OR `sha256` appears on maintainer revocation list | Hard blocked; cannot be installed, beamed, or launched |

---

## 6. Sandboxed JS Runtime (`bitchat-js-v1`) & Declarative UI

### 6.1 Script Entry Points

Every script defines three pure top-level functions:

```js
// Called once when a match starts
function init(ctx) {
  return { /* JSON-serializable state */ };
}

// Called deterministically for every validated local/remote event
function reduce(state, event, ctx) {
  return {
    state: nextState,        // JSON-serializable state
    effects: [ /* optional host effects: commit, reveal, ping */ ]
  };
}

// Called locally to project state into native Soft Paper UI primitives
function render(state, ctx) {
  return {
    header: { title: "...", subtitle: "...", status: "...", turnBadge: "..." },
    banners: [],
    blocks: [ /* typed primitives */ ],
    actions: [ /* bottom action bar buttons */ ],
    log: [ /* recent move/event strings */ ]
  };
}
```

### 6.2 Sandbox Bounds & Capability Isolation

| Guard | Limit / Policy |
| --- | --- |
| Instruction steps per call | `250,000` steps (`init` / `reduce` / `render`) |
| Call-stack recursion depth | `64` frames |
| Heap allocations per call | `16,384` objects/arrays, `512 KiB` total string bytes |
| Non-determinism | `Math.random()`, `Date.now()`, `setTimeout`, `fetch`, `XMLHttpRequest`, `WebSocket`, `eval`, `Function` are absent/blocked |
| Deterministic RNG | `ctx.rng.nextInt(bound)` / `ctx.rng.nextFloat()` backed by SHA-256 counter mode seeded from match/commit-reveal entropy |
| Network / FS / Keys | Completely inaccessible |

**Implementation note:** `GameScriptRuntime` defines this ES2020 deterministic subset cleanly so iOS
(QuickJS / JavaScriptCore) and Android run identical scripts. `bitchat-android` implements the
runtime with a zero-dependency, memory-safe pure-Kotlin ES2020-subset VM (`SandboxedJsEngine`),
preserving strict Gradle dependency locks, reproducible builds, and exact instruction-step metering
without introducing native C/JNI attack surface. A native QuickJS-NG backend can be swapped behind
`GameScriptRuntime` in the future if desired.

### 6.3 Scoped Mesh Sensor Permissions

Scripts declare required capabilities in `["caps", ...]`. Undeclared APIs return `null` / empty:

- `mesh_1v1`: 1v1 Noise-encrypted event channel with opponent (`p1`, `p2`).
- `mesh_room`: 2–8 player encrypted broadcast room (`p1..p8`).
- `mesh_hops`: Coarse integer hop distance (`0` = direct, `1..7` = relayed) per opaque match player
  token, strictly for opted-in match participants.
- `mesh_proximity`: Quantized proximity band per opted-in match player token:
  - `NEAR`: direct 1-hop AND smoothed RSSI `>= -62 dBm`
  - `WARM`: direct 1-hop AND `-78 <= RSSI < -62 dBm`, or 2 hops
  - `FAR`: RSSI `< -78 dBm` or `>= 3` hops
  - `UNKNOWN`: no recent signal (`> 15s`)
  - **Privacy invariant:** Raw dBm values, Bluetooth MAC addresses, Noise/Ed25519 keys, peer IDs,
    and non-participant mesh neighbors are **never** exposed to scripts.
- `commit_reveal`: Host cryptographic commit-reveal round support.
- `host_dealt`: Host private deal envelope delivery (forces `HOST-DEALT` badge).

### 6.4 Native Soft Paper UI Primitive Kit

All UI blocks inherit BitChat's four Soft Paper palettes (`Paper Light/Dark`, `Matrix Light/Dark`),
Geist Mono metadata labels, WCAG AA contrast, haptics, and accessibility:

| Primitive | Purpose |
| --- | --- |
| `grid_board` | `rows x cols` interactive board (Chess 8x8, 2048 4x4, Minesweeper) with cell tones, piece/icon pack glyphs, selection/last-move/alert highlights, and tap action payloads |
| `dice_tray` | Tactile dice row with pip faces (1–6), hidden/revealed state, and Commit-Reveal badge |
| `card_hand` | Selectable horizontal card fan with suit/rank built-in packs |
| `proximity_radar` | Soft Paper concentric radar rings (`NEAR` / `WARM` / `FAR`) plotting opaque player tokens and hop badges |
| `stat_row` | Compact key/value mono metric strip (score, fuse, alive count, captured pieces) |
| `text` | Calm prose paragraph or monospace readout |
| `button_row` | Primary / Secondary / Tonal / Destructive action pills |
| `svg_sprite` | Strictly sanitized monochrome vector path sprite (viewBox `<= 256`, path-only commands `M/L/H/V/C/S/Q/T/A/Z`, `<= 24` paths, `<= 4,096` chars; rejects `<script>`, CSS, `<style>`, `url()`, external refs, and event handlers) |

**Allowlisted Procedural Sound Effects (`effects: [{ type: "sound", id, delayMs? }]`):**
Scripts may emit only allowlisted sound IDs (`chess_select`, `chess_move`, `chess_capture`,
`chess_castle`, `chess_check`, `chess_game_over`, `ui_click`), synthesized locally in memory with a
one-tap mute toggle in the match top bar (zero arbitrary audio assets or external URLs).

---

## 7. Default Built-in Starter Catalog

All five built-in games ship as real `bitchat-js-v1` scripts executed by the exact same sandbox as
third-party Nostr scripts:

1. **Chess (`chess`)** — `MPM · 1v1`, `Pass & Play`, `Solo vs Bot` | `deterministic`
   - Complete 8x8 board, legal move generation for all pieces (pawns with double-step/captures/queen
     promotion, knights, bishops, rooks, queens, king, castling), check/checkmate/stalemate
     detection, algebraic move log, and deterministic local bot.
2. **Liar's Dice (`liars-dice`)** — `MPM · 2–6 Room`, `Pass & Play` | `commit_reveal`
   - Secret 5-dice cups seeded via Commit-Reveal RNG, ascending bids (`qty x face`, wild 1s),
     `Call Liar!` full reveal showdown, die loss, last player standing wins.
3. **Mesh Hot Potato (`mesh-hot-potato`)** — `MPM · Mesh-Native` (`mesh_room`, `mesh_hops`, `commit_reveal`)
   - Hidden commit-reveal fuse ticks down as players pass the live potato across connected BLE
     players (displaying hop badges); whoever holds it when the fuse hits zero is eliminated.
4. **Signal Foxhunt (`signal-foxhunt`)** — `MPM · Mesh-Native` (`mesh_room`, `mesh_proximity`, `mesh_hops`)
   - One player is the hidden Fox emitting scoped `PROXIMITY_PING`s; Seekers use the Soft Paper
     `proximity_radar` (`NEAR / WARM / FAR` + hop count) to track and tap **Tag Fox** at `NEAR`.
5. **2048 Paper (`2048-paper`)** — `Solo` (**Non-MPM**) | `deterministic`
   - Classic 4x4 sliding-tile puzzle demonstrating offline non-MPM solo play with crisp tonal cards.

---

## 8. Disconnect Resilience, Persistence & Panic Wipe

- **Encrypted local store (`GameEncryptedStore`):** Installed third-party Nostr scripts (content-hash
  pinned) and active/paused match logs are encrypted at rest via AndroidX Security Crypto / Tink
  under `no_backup/` / encrypted preferences.
- **Auto-pause & reconnect resync:**
  - When a match opponent disconnects from BLE, the match transitions to `PAUSED · RECONNECTING`
    without losing moves.
  - When `MeshGamesTraffic.handler.onPeerReady(peerID)` fires upon reconnection (e.g., after walking
    back to the same train car or BLE link recovery), both peers exchange `SYNC_REQUEST(lastSeq,
    tipHash)` / `SYNC_RESPONSE` and replay missing events through the deterministic reducer.
  - Inactive paused matches expire automatically after 24 hours.
- **Panic Wipe (`PanicClear`):**
  - `MeshGamesRuntime.suspendForPanic()` immediately stops outbound beacons, rejects new game
    packets, and cancels active Nostr discovery subscriptions.
  - `MeshGamesRuntime.wipe()` deletes all installed third-party scripts, active/paused match logs,
    pending challenges, trust caches, and preferences before `SandboxWipe` finishes.

---

## 9. UI Placement & Navigation

- **Channels (`LocationChannelsSheet`):** A **Games** row sits directly under **Notices** in the
  `Nearby` card, showing active match / incoming challenge count.
- **Nearby Chat Header (`ChatHeader`):** A compact Games icon action sits in the Nearby top bar
  with a live indicator dot when an Open-to-Play beacon is active or a challenge is waiting.
- **Games Hub (`GamesRoute`):** Three Soft Paper segments (`PaperSegmented`):
  - **Installed:** Filter chips (`All`, `MPM`, `Solo`), clear MPM vs. Non-MPM badges, active/paused
    matches strip, quick launch / challenge actions.
  - **Nearby:** **Open to Play** opt-in beacon switch (with game picker & auto-expiry countdown),
    incoming challenges, and nearby MPM-capable peers with shared games & **Challenge** buttons.
  - **Discover:** Tor-routed Nostr `kind 31995` discovery feed, `naddr` / event JSON import, pending
    BLE beamed scripts, trust tier badges, and the mandatory pre-install security warning sheet.
- **Peer List & Peer Profile (`MeshPeerListSheet`, `ConversationInfoScreen`):** Connected mesh peers
  advertising `MPM_GAMES` show a subtle MPM badge and a **Challenge to game** action row.
- **In-Chat Challenges & `/play`:** `/play <game> [@peer]` in Private DMs or Private Groups sends an
  MPM challenge and posts an inline **Challenge Card** with **Accept / Decline / Open** controls.

---

## 10. Verification & Testing

- **Wire contract tests:** Round-trip + malformed/oversized/fail-closed vectors for
  `PeerCapabilities.MPM_GAMES`, `NoisePayloadType.GAME_SIGNAL`, `MessageType.GAME_BROADCAST`,
  `PacketPayloadLimits`, and `GameWirePackets`.
- **Sandbox & built-in game tests:** Step/memory/depth limit enforcement, non-determinism blocking,
  SVG sanitizer XSS/CSS rejection, plus real end-to-end move/win/loss tests for Chess, Liar's Dice,
  Mesh Hot Potato, Signal Foxhunt, and 2048 Paper executed inside `SandboxedJsEngine`.
- **Security & trust tests:** Nostr `kind 31995` Schnorr + SHA-256 verification, anti-rugpull
  content-hash pinning, 4-tier trust evaluation, blocked/revoked refusal, BLE beaming verification,
  and Panic Wipe erasure.
- **Match resilience tests:** Deterministic log-hash resync after disconnect, Commit-Reveal cheating
  rejection, quantized proximity privacy (verifying raw dBm/keys never reach scripts).
