# GCS Filter Sync (REQUEST_SYNC)

This document specifies the gossip-based synchronization feature for BitChat, inspired by Plumtree. It ensures eventual consistency of public packets across nodes via periodic type- and time-bounded sync requests containing a compact Golomb-Coded Set (GCS) of recently seen packets.

## Overview

- Each node maintains bounded rolling sets of public BitChat packets it has seen recently, separated by packet category:
  - Identity announcements (`MessageType.ANNOUNCE`): latest per sender peer ID, retained for up to `STALE_PEER_TIMEOUT_MS` (3 minutes).
  - Public broadcast messages (`MessageType.MESSAGE` with broadcast/null recipient): retained for up to 6 hours (with 2-minute future-skew tolerance), bounded by `seenCapacity()` (default 500). Phone clients additionally archive fresh signed broadcast messages locally in `noBackupFilesDir/sync/public-messages.bin` (capped at 500 packets / 4 MiB) so 6-hour public history survives app restarts; Wear OS disables disk archiving by default.
  - Private-group ciphertext (`MessageType.GROUP_MESSAGE` with broadcast/null recipient): retained for up to 6 hours (with 2-minute future-skew tolerance), bounded to 200 packets / 4 MiB.
  - Broadcast fragments (`MessageType.FRAGMENT`) and broadcast file transfers (`MessageType.FILE_TRANSFER`): retained for up to 15 minutes (with 2-minute future-skew tolerance), bounded to 600 fragments / 4 MiB and 200 file transfers / 4 MiB.
- Nodes compute a GCS filter on demand when sending a `REQUEST_SYNC` rather than maintaining a rolling Bloom filter.
- Sync rounds are type-scoped so fragment bursts cannot crowd out public or group messages:
  - **Primary round**: `ANNOUNCE | MESSAGE | GROUP_MESSAGE` (sent every periodic tick and on initial per-peer sync).
  - **Media round**: `FRAGMENT | FILE_TRANSFER` (sent as a separate `REQUEST_SYNC` when fresh fragments/files are cached or every 3rd periodic tick).
- Every 30 seconds in foreground (scaled on battery/background power profiles), a node sends a `REQUEST_SYNC` packet to immediate neighbors (`TTL = 0`, local only; not relayed).
- After receiving a direct announcement from a peer, a node schedules an initial unicast `REQUEST_SYNC` to that peer (`TTL = 0`, local only; not relayed).
- The responder answers with missing packets within the requested type and `sinceTimestamp` bounds, pacing responses and enforcing per-peer rate limits.

This synchronization is strictly local (not relayed), ensuring only immediate neighbors participate and preventing wide-area flooding while converging content across the mesh.

## Packet ID

To compare packets across peers, a deterministic packet ID is used:

- ID = first 16 bytes of SHA-256 over: `[type | senderID | timestamp | payload]`
- This yields a 128-bit ID used in the filter.

Implementation: `com.bitchat.android.sync.PacketIdUtil`.

## GCS Filter (On-demand)

Implementation: `com.bitchat.android.sync.GCSFilter`.

- Parameters (configurable):
  - size: 128–1024 bytes (default 256 / 400 in debug preferences)
  - target false positive rate (FPR): default 1% (range 0.1%–5%)
- Derivations:
  - `P = ceil(log2(1/FPR))`, validated on wire decode to `1..GCSFilter.MAX_P` (`MAX_P = 32`).
  - Maximum number of elements that fit into the filter is estimated as: `N_max ≈ floor((8 * sizeBytes) / (P + 2))`.
  - The actual encoder trims further in 10% steps if needed to stay within `maxBytes`, and reports the exact `includedCount` of encoded input IDs in `GCSFilter.Params`.
- What goes into the set for a given `SyncTypeFlags`:
  - Collect fresh candidates matching the requested types and sort by packet timestamp descending (packet ID ascending breaks ties).
  - Select at most `min(N_max, capacity)` items. When `ANNOUNCE` is included, reserve each message's cached sender `ANNOUNCE` before admitting the message so every prefix stays dependency-closed under encoder trimming.
  - Compute the 16-byte Packet ID, then hash with `h64(id) = first 8 bytes of SHA-256(id)` (unsigned positive 63-bit integer).
  - Map each hash to `[1, M)` with `M = max(1, N * 2^P)` (`0` mapped to `1`), sort ascending, deduplicate, and encode deltas with Golomb-Rice parameter `P`.
- If the filter's `includedCount` could not cover all fresh non-announce candidates for the requested type group, `sinceTimestamp` is set to the oldest included non-announce packet's timestamp (ms). Otherwise `sinceTimestamp` is omitted.

## REQUEST_SYNC Packet

MessageType: `REQUEST_SYNC (0x21)`

- Header: normal BitChat header with `TTL = 0` (local-only, never relayed). For periodic sync, recipient is broadcast; for per-peer initial sync, recipient is the specific peer.
- Payload: TLV with 16-bit big-endian length fields `(type: uint8, length: uint16 BE, value)`:
  - `0x01`: `P` (`uint8`) — Golomb-Rice parameter (`1..32`)
  - `0x02`: `M` (`uint32`, big-endian) — hash range `N * 2^P` (`> 0`)
  - `0x03`: `data` (opaque) — GCS bitstream (MSB-first bit packing, max accepted length `1024` bytes)
  - `0x04`: `types` (optional, 1..8 bytes little-endian bitfield) — `SyncTypeFlags` requested by sender:
    - bit 0 (`0x01`): `ANNOUNCE`
    - bit 1 (`0x02`): `MESSAGE`
    - bit 5 (`0x20`): `FRAGMENT`
    - bit 7 (`0x80`): `FILE_TRANSFER`
    - bit 10 (`0x0400`, LE `0x00 0x04`): `GROUP_MESSAGE`
    - Omitted by legacy peers (defaults to `ANNOUNCE | MESSAGE`). Unknown bits are ignored.
  - `0x05`: `sinceTimestamp` (optional, `uint64`, big-endian ms) — oldest non-announce packet timestamp included in the requester's filter.
  - Unknown TLVs (such as iOS `0x06` `fragmentIdFilter`) are safely skipped for forward compatibility.

Encode/Decode implementation: `com.bitchat.android.model.RequestSyncPacket` and `com.bitchat.android.sync.SyncTypeFlags`.

## Behavior

### Sender behavior

- Periodic: every 30 seconds by default in the foreground (60 s in foreground low-battery modes; 120–300 s while backgrounded), send a primary `REQUEST_SYNC` (`ANNOUNCE | MESSAGE | GROUP_MESSAGE`) when peers are connected. Send a separate `FRAGMENT | FILE_TRANSFER` `REQUEST_SYNC` when fresh fragments/files are cached or every 3rd periodic tick.
- Initial per-peer: upon observing a direct announcement from a peer, schedule a unicast primary `REQUEST_SYNC` to that peer (`TTL = 0`).
- Include TLV `0x05` (`sinceTimestamp`) whenever the built filter trimmed away older fresh non-announce packets, preventing peers with larger caches or filter budgets from repeatedly retransmitting older packets that cannot fit in the requester's filter.

### Receiver behavior

- Admit the request against the per-ingress budget described under “Validation and limits” before decoding anything; drop requests with no locally-assigned ingress link or over budget.
- Decode the `REQUEST_SYNC` payload (rejecting `P !in 1..32`, `M <= 0`, or `data.size > 1024`) and reconstruct the sorted set of mapped values.
- Determine `requestedTypes = request.types ?: SyncTypeFlags.PUBLIC_MESSAGES`.
- Build the bounded candidate snapshot for `requestedTypes`.
- For each candidate packet in that snapshot:
  - If `request.sinceTimestamp != null` and `packet.type != ANNOUNCE` and `packet.timestamp < request.sinceTimestamp`, skip it. Fresh `ANNOUNCE` packets remain exempt so signing keys are always delivered.
  - Compute `h64(ID) % M` (mapping `0` to `1`) and check membership in the reconstructed GCS set; if absent, queue it for transmission.
- Send missing `ANNOUNCE` packets before non-announce packets, ordered chronologically (ascending timestamp, packet ID breaks ties), with `TTL = 0` directly to the requester.
- Pace response packets at least 20 ms apart. Serve one response batch at a time; cancel active response work on `stop()` or `clear()`.

### Retention, Hygiene, and Age Bounds

- **Broadcast ingress bounds** (`BroadcastPacketPolicy`, enforced in `PacketProcessor`, `MessageHandler`, and `GossipSyncManager`):
  - Broadcast `MESSAGE` and `GROUP_MESSAGE`: drop packets older than 6 hours or more than 2 minutes in the future.
  - Broadcast `FRAGMENT` and `FILE_TRANSFER`: drop packets older than 15 minutes or more than 2 minutes in the future.
- **Announcement staleness**:
  - Store only the most recent `ANNOUNCE` per peer ID within `STALE_PEER_TIMEOUT_MS` (3 minutes).
  - Pruning or removing a stale `ANNOUNCE` does **not** delete that peer's 6-hour public `MESSAGE` history, allowing peers to catch up on recent public mesh messages after brief disconnects.
- **User hygiene & panic wipe**:
  - Blocking a peer calls `removePublicMessagesFrom(peerID)`, removing their cached public messages, fragments, file transfers, and announcement and persisting the pruned archive immediately.
  - `/clear` on the main mesh timeline calls `removeAllPublicMessages()`, clearing cached public messages and wiping the archive file immediately.
  - Ordinary service shutdown (`MeshForegroundService` stop / `MeshServiceHolder.clear()`) persists dirty public messages and drops in-memory caches (`GossipSyncManager.clear(wipeArchive = false)`) without deleting the on-disk archive, so 6-hour history survives background-mode toggles and restarts.
  - Panic wipe clears all in-memory sync caches and wipes the archive (`GossipSyncManager.clear(wipeArchive = true)` and `GossipMessageArchive.wipeDefault(context)`), contributing to `wipeComplete`.
- **Archive persistence**:
  - Phone clients restore fresh archived signed public broadcast messages asynchronously on `ioDispatcher` at startup, coalesce writes on periodic maintenance ticks, and flush via `persistNow()` on stop or power-profile/background transitions.

## Android Integration

- Wire & filter types:
  - `MessageType.REQUEST_SYNC` (`0x21`) in `protocol/BinaryProtocol.kt`
  - `RequestSyncPacket` in `model/RequestSyncPacket.kt`
  - `GCSFilter`, `PacketIdUtil`, `SyncTypeFlags`, `GossipMessageArchive`, `GossipSyncManager` in `sync/`
  - `BroadcastPacketPolicy` in `mesh/BroadcastPacketPolicy.kt`
- `BluetoothMeshService` wires `GossipSyncManager` with `GossipMessageArchive(context)` on phone; Wear OS uses `archive = null`.
- `PacketProcessor` and `MessageHandler` enforce broadcast age limits before accepting, storing, or relaying packets.

## Consensus vs. Configurable

Items requiring cross-client consensus:

- Packet ID recipe: first 16 bytes of `SHA-256(type | senderID | timestamp | payload)`.
- GCS hashing function and mapping to `[1, M)` with MSB-first Golomb-Rice bitstream (`P in 1..32`).
- Payload TLV layout (16-bit big-endian lengths): `0x01 = P (uint8)`, `0x02 = M (uint32 BE)`, `0x03 = data`, `0x04 = types (LE bitfield)`, `0x05 = sinceTimestamp (uint64 BE)`, skipping unknown TLVs (`0x06`, etc.).
- Packet type and scope: `REQUEST_SYNC = 0x21`; local-only (`TTL = 0`, never relayed).

Requester-defined / local policy:

- GCS parameters (`P`, `M`, `maxBytes`, FPR) and local storage capacity.
- Sync cadence, power-profile scaling, and per-ingress responder budgets.
- Optional local archive persistence (enabled on phone under `noBackupFilesDir`, disabled on Wear OS).

Validation and limits (recommended):

- Reject malformed `REQUEST_SYNC` payloads (e.g., `P !in 1..32`, `M <= 0`, or `data.size > 1024`).
- Rate-limit how often a `REQUEST_SYNC` is serviced, and bound how many packets one requester can pull. A filter that claims to hold nothing is a few bytes, and answering it costs a filter decode, a packet-ID hash over every stored candidate, and up to `seenCapacity()` transmissions — so an unbounded responder amplifies a trivial request into the whole retention set, repeatedly. The admission check MUST run before decoding or hashing, so a shed request costs only the check.
- Key that budget on a **locally-assigned ingress identity** (the link or connection the request arrived on), never on the sender ID in the packet. `REQUEST_SYNC` carries no signature that receivers verify, so the sender ID is free to rotate: budgeting by it lets one neighbor mint a fresh allowance per request, and lets it spend another peer's. Bookkeeping keyed on ingress identities MUST itself be bounded (e.g., LRU), or the limiter becomes a memory-exhaustion vector.
- Suggested shape (Android): one serviced request per 5 s with a burst of 2, so the scheduled first sync and a periodic or media sync both land, plus a response allowance refilling to `seenCapacity()` over the 30 s periodic interval — the most a peer can legitimately be missing in one round. These are local policy; they need no cross-implementation agreement, but every implementation needs some equivalent.
