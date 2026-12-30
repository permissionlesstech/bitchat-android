# GCS Filter Sync (REQUEST_SYNC)

This document specifies the gossip-based synchronization feature for BitChat, inspired by Plumtree. It ensures eventual consistency of public packets across nodes via periodic type- and time-bounded sync requests containing a compact Golomb-Coded Set (GCS) of recently seen packets.

## Overview

- Each node maintains bounded rolling sets of public BitChat packets it has seen recently, separated by packet category:
  - Identity announcements (`MessageType.ANNOUNCE`): latest per sender peer ID, retained as live presence announcements for up to `STALE_PEER_TIMEOUT_MS` (3 minutes). When a sender has fresh 6-hour public `MESSAGE` packets, their latest verified `ANNOUNCE` is additionally retained as an offline historical key-bearing announcement (for up to 6 hours + 3 minutes grace) so peers catching up on departed senders can verify Ed25519 signatures without marking those senders online.
  - Public broadcast messages (`MessageType.MESSAGE` with broadcast/null recipient): retained for up to 6 hours (with 2-minute future-skew tolerance), bounded by `seenCapacity()` (default 500). Phone clients additionally archive fresh signed broadcast messages and their senders' latest signed announcements locally in `noBackupFilesDir/sync/public-messages.bin` (v2 format, backward-compatible with v1, capped at 500 messages / 4 MiB) so that they can keep serving peers after an app restart; Wear OS disables disk archiving by default. The archive is not the history of the chat, see [Local `#mesh` history](#local-mesh-history).
  - Private-group ciphertext (`MessageType.GROUP_MESSAGE` with broadcast/null recipient): retained for up to 6 hours (with 2-minute future-skew tolerance), bounded to 200 packets / 4 MiB.
  - Broadcast fragments (`MessageType.FRAGMENT`) and broadcast file transfers (`MessageType.FILE_TRANSFER`): retained for up to 15 minutes (with 2-minute future-skew tolerance), bounded to 600 fragments / 4 MiB and 200 file transfers / 4 MiB. Broadcast `FRAGMENT` packets are admitted only after decoding their 13-byte `FragmentPayload` header and verifying `originalType` is a syncable public type (`ANNOUNCE`, `MESSAGE`, `FILE_TRANSFER`, or `GROUP_MESSAGE`); fragmented `NOSTR_CARRIER`, `VOICE_FRAME`, nested `FRAGMENT`, non-syncable, or malformed fragments are rejected fail-closed.
- Nodes compute a GCS filter on demand when sending a `REQUEST_SYNC` rather than maintaining a rolling Bloom filter.
- Sync rounds are type-scoped so fragment bursts cannot crowd out public or group messages:
  - **Primary round**: `ANNOUNCE | MESSAGE | GROUP_MESSAGE` (sent every periodic tick and on initial per-peer sync). Devices that keep notices add `BOARD_POST` when one filter holds everything (see [MESH_NOTICES.md](MESH_NOTICES.md#sync)).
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
    - bit 8 (`0x0100`, LE `0x00 0x01`): `BOARD_POST` (see [MESH_NOTICES.md](MESH_NOTICES.md))
    - bit 10 (`0x0400`, LE `0x00 0x04`): `GROUP_MESSAGE`
    - Omitted by legacy peers (defaults to `ANNOUNCE | MESSAGE`). Unknown bits are ignored.
  - `0x05`: `sinceTimestamp` (optional, `uint64`, big-endian ms) — oldest non-announce packet timestamp included in the requester's filter.
  - Unknown TLVs (such as iOS `0x06` `fragmentIdFilter`) are safely skipped for forward compatibility.

Encode/Decode implementation: `com.bitchat.android.model.RequestSyncPacket` and `com.bitchat.android.sync.SyncTypeFlags`.

## Behavior

### Sender behavior

- Periodic: every 30 seconds by default in the foreground (60 s in foreground low-battery modes; 120–300 s while backgrounded), send a primary `REQUEST_SYNC` (`ANNOUNCE | MESSAGE | GROUP_MESSAGE`) when peers are connected. Send a separate `FRAGMENT | FILE_TRANSFER` `REQUEST_SYNC` when fresh fragments/files are cached or every 3rd periodic tick. If notices do not fit the filter of the primary request, send a separate `BOARD_POST` one every 2nd tick.
- Initial per-peer: upon observing a direct announcement from a peer, schedule a unicast primary `REQUEST_SYNC` to that peer (`TTL = 0`), followed by one for `BOARD_POST` if notices do not fit it.
- Include TLV `0x05` (`sinceTimestamp`) whenever the built filter trimmed away older fresh non-announce packets, preventing peers with larger caches or filter budgets from repeatedly retransmitting older packets that cannot fit in the requester's filter.

### Receiver behavior

- Per-peer rate limiting: allow at most **8 sync responses per 30 seconds** per requesting peer ID so a noisy peer cannot starve sync responses for other peers.
- Decode the `REQUEST_SYNC` payload (rejecting `P !in 1..32`, `M <= 0`, or `data.size > 1024`) and reconstruct the sorted set of mapped values.
- Determine `requestedTypes = request.types ?: SyncTypeFlags.PUBLIC_MESSAGES`.
- Enumerate all fresh servable candidates matching `requestedTypes` up to each store's own category capacities — **not** truncated by the responder's own local GCS filter budget (`gcsMaxBytes` / `gcsTargetFpr`) and without building a GCS filter for the response.
- For each candidate non-announce packet:
  - If `request.sinceTimestamp != null` and `packet.timestamp < request.sinceTimestamp`, skip it.
  - Compute `h64(ID) % M` (mapping `0` to `1`) and check membership in the reconstructed GCS set; if absent, queue it for transmission.
  - If `requestedTypes` includes `ANNOUNCE` and a missing `MESSAGE` has no cached sender `ANNOUNCE` available on the responder (e.g. legacy v1 archive), cap unannounced retries per `(requesterPeerID, packetId)` to 2 until an `ANNOUNCE` for that sender is observed.
- For `ANNOUNCE` packets (when `requestedTypes` includes `ANNOUNCE`):
  - Include missing fresh live announcements (`<= STALE_PEER_TIMEOUT_MS`) that either fall within `request.sinceTimestamp` (`sinceTimestamp == null || timestamp >= sinceTimestamp`) or belong to a sender with a missing `MESSAGE` being served in this response.
  - Include missing historical key-bearing announcements (`> STALE_PEER_TIMEOUT_MS`, up to 6 hours + 3 minutes grace) **only** when at least one `MESSAGE` from that sender is missing and being served in this response.
- Send missing `ANNOUNCE` packets before non-announce packets, ordered chronologically (ascending timestamp, packet ID breaks ties), with `TTL = 0` directly to the requester. Android sets header flag `0x10` (`isSyncReply`, iOS `isRSR`) on `MESSAGE`, `GROUP_MESSAGE`, `FILE_TRANSFER`, `BOARD_POST`, and cached fragments of eligible non-`ANNOUNCE` types. Live and historical `ANNOUNCE` replies and their fragments remain unmarked (flag `0x10` clear) so they retain the ordinary timestamp checks on iOS. Invalid fragments are rejected before caching.
- On the receiver, a `TTL = 0` `ANNOUNCE` older than `STALE_PEER_TIMEOUT_MS` (up to 6 hours + 3 minutes grace) undergoes full Ed25519 signature, Noise-key-to-peerID, and key-conflict validation and records the sender's verified key and nickname only in an offline historical key store (never marking the departed peer online, never updating the active peer roster, and never re-broadcasting).
- Pace response packets at least 20 ms apart, and no faster than the link to the requester carries them, so that a response never fills the send queue that live traffic (handshakes, DMs) shares. Over BLE that means 100 ms of air time per frame and no response packet while the link has a backlog. Serve one response batch at a time per requesting peer, so a slow link delays only its own responses; cancel active response work on `stop()` or `clear()`.

### Retention, Hygiene, and Age Bounds

- **Broadcast ingress bounds** (`BroadcastPacketPolicy`, enforced in `PacketProcessor`, `MessageHandler`, and `GossipSyncManager`):
  - Broadcast `MESSAGE` and `GROUP_MESSAGE`: drop packets older than 6 hours or more than 2 minutes in the future.
    - The spam filter judges mesh messages up to 6 hours old on their own time, so that synced history does not count as one burst. The sender chose that time, so messages over 1 hour old also spend from per-sender budgets counted on arrival: 30 messages, 12,000 characters and 10 links at once, then 30, 6,000 and 10 every 10 minutes. Of near-copies of one text, however far apart they claim to be, 3 are shown. Geohash and bridge messages are trusted for 1 hour only.
  - Broadcast `FRAGMENT` and `FILE_TRANSFER`: drop packets older than 15 minutes or more than 2 minutes in the future. Fragments of a `BOARD_POST` may be up to 7 days and 1 hour old.
- **Announcement staleness & historical key retention**:
  - Store the most recent live `ANNOUNCE` per peer ID within `STALE_PEER_TIMEOUT_MS` (3 minutes).
  - Pruning or removing a stale `ANNOUNCE` does **not** delete that peer's 6-hour public `MESSAGE` history; instead, their latest verified `ANNOUNCE` is retained as a historical key-bearing prerequisite while any fresh 6-hour `MESSAGE` from that peer remains cached, allowing peers to verify departed senders' public history without resurrecting offline peers in the online roster.
- **User hygiene & panic wipe**:
  - Blocking a peer calls `removePublicMessagesFrom(peerID)`, removing their cached public messages, fragments, file transfers, and live/historical announcements and persisting the pruned archive immediately.
  - `/clear` on the main mesh timeline calls `removeAllPublicMessages()`, clearing cached public messages and historical sender announcements and wiping the archive file immediately.
  - Ordinary service shutdown (`MeshForegroundService` stop / `MeshServiceHolder.clear()`) persists dirty public messages and sender announcements and drops in-memory caches (`GossipSyncManager.clear(wipeArchive = false)`) without deleting the on-disk archive, so 6-hour history survives background-mode toggles and restarts.
  - Panic wipe clears all in-memory sync caches and wipes the archive (`GossipSyncManager.clear(wipeArchive = true)` and `GossipMessageArchive.wipeDefault(context)`), contributing to `wipeComplete`.
- **Archive persistence**:
  - Phone clients store v2 archives (`public-messages.bin`) containing fresh signed broadcast `MESSAGE` packets and their senders' latest signed `ANNOUNCE` packets (backward-compatible reader for v1 archives).
  - At startup, phone clients load the archive asynchronously on `ioDispatcher`, verify every announcement and message signature fail-closed (checking Noise-key-to-peerID bindings, persisted authenticated keys, and the blocked-user list), record offline historical sender keys in `PeerManager`, and admit verified packets into `GossipSyncManager`. Writes coalesce on periodic maintenance ticks and flush via `persistNow()` on stop or power-profile/background transitions.

### Local `#mesh` history

What the phone shows in `#mesh` ("Nearby") after a restart comes from its own history, not from the sync archive. The archive holds signed packets for peers and therefore only text; the history holds what was on screen. None of it changes what is sent or served to peers.

- **What is stored**: every message, incoming and outgoing alike: text (with replies and reactions, which are text on the wire), photos, voice notes, videos, files, the recordings that live voice and live video leave behind, and messages that arrived over a bridge. Sender, order of arrival, time, and delivery status come back with them. Notices of the app itself are not stored. A stream that is still running is stored once it ends.
- **Where**: `NearbyHistory`, in separate tables of the encrypted conversation database, so that public traffic can never push out a private message. Message contents and file paths are encrypted with a key that the key of the conversation database protects, so a start has to unlock one key only. IDs, times, sizes, and a hash of the file path are not encrypted. Media files lie in the private storage of the app, as before. Incoming media stays in the cache directory, which Android may empty when storage runs low.
- **How long**: one rule for all types. A message is kept for 6 hours after it was sent (`PUBLIC_MESSAGE_MAX_AGE_MS`), for at most 1,000 messages and 256 MB of media, oldest first out. The file goes with the message. Expired messages are deleted on start and every 15 minutes while the app runs. A message that expires while it is on screen stays there until the app ends, and so does its file. If the app is not running, deletion waits for the next start.
- **Repetitions**: messages that a peer or a bridge sends again are recognised by packet ID and by a digest of sender, time, type, and content. A stream keeps the place in the order where it began, and once its finished recording is there, late packets do not show it again. What the user cleared, what blocking deleted, or what was dropped to stay within the limits is remembered as an encrypted list of IDs and digests for as long as peers may repeat it. A transport waits for the history to load before it admits a message.
- **Interrupted transfers**: a transfer lives in memory. An outgoing file that was under way when the app ended comes back as failed and can be sent again.
- **Removal**: `/clear` deletes the history and its files. Blocking somebody deletes what they sent and refuses what they send from then on, streams included, while packets are still relayed. Unblocking does not bring back what was deleted. A message hidden by the spam filter is never stored and its file is deleted. A file that another message uses stays. If the database refuses a removal, the next start deletes the whole history before it shows anything. Panic wipe destroys the key and deletes the database and all files.
- **Unreadable history**: if the key cannot be unlocked, nothing is deleted before its time, as the next start may succeed. Until then the text messages of the archive are shown.
- **Update from versions without this history**: the verified text messages of the archive that are older than the update are taken over once, silently.
- Wear OS has no conversation database and keeps `#mesh` in memory only. Named channels and location channels are also kept in memory only.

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
- Sync-reply header flag: bit 4 (`0x10`, `isSyncReply` / iOS `isRSR`). Each newly generated outer fragment inherits the original packet's sync-reply flag. The flag is unsigned, excluded from packet identity, and ignored by Android on receive.

Requester-defined / local policy:

- GCS parameters (`P`, `M`, `maxBytes`, FPR) and local storage capacity.
- Sync cadence, power-profile scaling, and per-peer response rate limiting (default 8 responses / 30s).
- Optional local archive persistence (enabled on phone under `noBackupFilesDir`, disabled on Wear OS).
