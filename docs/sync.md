# GCS Filter Sync (REQUEST_SYNC)

This document specifies the gossip-based synchronization feature for BitChat, inspired by Plumtree. It ensures eventual consistency of public packets (ANNOUNCE and broadcast MESSAGE) across nodes via periodic sync requests containing a compact Golomb‑Coded Set (GCS) of recently seen packets.

## Overview

- Each node maintains a rolling set of public BitChat packets it has seen recently:
  - Broadcast messages (MessageType.MESSAGE where recipient is broadcast)
  - Identity announcements (MessageType.ANNOUNCE)
  - Default retention is 100 recent packets (configurable in the debug sheet). This value is the maximum number of packets that are synchronized per request (across both types combined).
- Nodes do not maintain a rolling Bloom filter. Instead, they compute a GCS filter on demand when sending a REQUEST_SYNC.
- Every 30 seconds, a node sends a REQUEST_SYNC packet to all immediate neighbors (local only; not relayed).
- Additionally, 5 seconds after the first announcement from a newly directly connected peer is detected, a node sends a REQUEST_SYNC only to that peer (unicast; local only).
- The receiver checks which packets are not in the sender’s filter and sends those packets back. For announcements, only the latest announcement per peerID is sent; for broadcast messages, all missing ones are sent.

This synchronization is strictly local (not relayed), ensuring only immediate neighbors participate and preventing wide-area flooding while converging content across the mesh.

## Packet ID

To compare packets across peers, a deterministic packet ID is used:

- ID = first 16 bytes of SHA-256 over: [type | senderID | timestamp | payload]
- This yields a 128-bit ID used in the filter.

Implementation: `com.bitchat.android.sync.PacketIdUtil`.

## GCS Filter (On-demand)

Implementation: `com.bitchat.android.sync.GCSFilter`.

- Parameters (configurable):
  - size: 128–1024 bytes (default 256)
  - target false positive rate (FPR): default 1% (range 0.1%–5%)
- Derivations:
  - P = ceil(log2(1/FPR))
  - Maximum number of elements that fit into the filter is estimated as: N_max ≈ floor((8 * sizeBytes) / (P + 2))
    - This estimate is used to cap the set; the actual encoder will trim further if needed to stay within the configured size.
- What goes into the set:
  - Combine the following and sort by packet timestamp (descending):
    - Broadcast messages (MessageType 1)
    - The most recent ANNOUNCE per peer
  - Select at most `min(N_max, maxPacketsPerSync)` items. Before admitting a message,
    insert its sender's cached ANNOUNCE if available and not already selected;
    admit the message only if both fit. Keep the prerequisite before its message
    so every prefix remains closed under encoder trimming.
  - Compute the 16-byte Packet ID (see below), then for hashing use the first 8 bytes of SHA‑256 over the 16‑byte ID.
  - Map each hash to [0, M) with M = N * 2^P; sort ascending and encode deltas with Golomb‑Rice parameter P.

Hashing scheme (fixed for cross‑impl compatibility):
- Packet ID: first 16 bytes of SHA‑256 over [type | senderID | timestamp | payload].
- GCS hash: h64 = first 8 bytes of SHA‑256 over the 16‑byte Packet ID, interpreted as an unsigned 64‑bit integer. Value = h64 % M.

## REQUEST_SYNC Packet

MessageType: `REQUEST_SYNC (0x21)`

- Header: normal BitChat header with TTL indicating “local-only” semantics. Implementations SHOULD set TTL=0 to prevent any relay; neighbors still receive the packet over the direct link-layer. For periodic sync, recipient is broadcast; for per-peer initial sync, recipient is the specific peer.
- Payload: TLV with 16‑bit big‑endian length fields (type, length16, value)
  - 0x01: P (uint8) — Golomb‑Rice parameter
  - 0x02: M (uint32) — hash range N * 2^P
  - 0x03: data (opaque) — GCS bitstream (MSB‑first bit packing)

Notes:
- The GCS bitstream uses MSB‑first packing (bit 7 is the first bit in each byte).
- Receivers MUST reject filters with data length exceeding the local maximum (default 1024 bytes) to avoid DoS.

Encode/Decode implementation: `com.bitchat.android.model.RequestSyncPacket`.

## Behavior

Sender behavior:
- Periodic: every 30 seconds by default in the foreground, send REQUEST_SYNC with a freshly computed GCS snapshot, broadcast to immediate neighbors, and mark as local‑only (TTL=0 recommended; do not relay). As local cadence policy (see "Consensus vs. Configurable"), clients may skip periodic sends when no peers are connected and scale the periodic interval on battery/background profiles (e.g., 60 s in foreground low-battery modes; 120–300 s while backgrounded), immediately restoring foreground cadence on return to the foreground.
- Initial per-peer: upon receiving the first ANNOUNCE from a new directly connected peer, send a REQUEST_SYNC only to that peer after ~5 seconds (unicast; TTL=0 recommended; do not relay).

Receiver behavior:
- Decode the REQUEST_SYNC payload and reconstruct the sorted set of mapped values using the provided P, M, and bitstream.
- Select the same bounded recent window used for local filter construction: newest timestamp first, packet ID as a stable tie-breaker, bounded by the configured packet count and the actual number encoded within the filter byte budget.
- Reserve each message's cached sender announcement before admitting the message;
  skip the message if the prerequisite and message do not both fit. Preserve
  this dependency order through any encoder trimming.
- For each public packet ID in that window:
  - Compute h64(ID) % M and check if it is in the reconstructed set; if NOT present, send the original packet back with `ttl=0` to the requester only.
  - For announcements, send only the latest announcement per (sender peerID).
  - For broadcast messages, send missing ones within the recent window.
- Send missing announcements before missing messages, and send messages in
  ascending timestamp order (packet ID breaks ties), so a joining peer sees
  chronological history and can authenticate senders first.
- Pace response packets at least 20 ms apart. Serve one response batch at a time; requests received during an active batch are left to the requester's next periodic retry. Cancel response work on stop or reset.
- This is a local recovery-window policy, not a wire-format change. Packets older than the recent window are not automatically recovered. Peers with different window settings may still produce bounded redundant responses.

Announcement retention and pruning (consensus targets; Android differs as noted below):
- Store only the most recent announcement per peerID for sync purposes.
- Age-out policy: announcements older than 60 seconds MUST be removed from the sync candidate set.
- Pruning cadence: run pruning every 15 seconds to drop expired announcements.
- LEAVE handling: upon receiving a LEAVE message from a peer, immediately remove that peer’s stored announcement from the sync candidate set.
- Stale/offline peer handling: when a peer is considered stale/offline (e.g., last announcement older than 60 seconds), immediately remove that peer’s stored announcement from the sync candidate set.

Important: original packets are sent unmodified to preserve original signatures (e.g., ANNOUNCE). They MUST NOT be relayed beyond immediate neighbors. Implementations SHOULD send these response packets with TTL=0 (local-only) and, when possible, route them only to the requesting peer without altering the original packet contents.

## Scope and Types Included

Included in sync:
- Public broadcast messages: `MessageType.MESSAGE` with BROADCAST recipient (or null recipient).
- Identity announcements: `MessageType.ANNOUNCE`.
- Both packets produced by other peers and packets produced by the requester itself MUST be represented in the requester’s GCS; the responder MUST track and consider its own produced public packets as candidates to return when they are missing on the requester.
- Consensus target: announcements included in the GCS MUST be at most 60 seconds old at the time of filter construction; older announcements are excluded by pruning. Android does not currently enforce this target (see below).

Not included:
- Private messages and any packets addressed to a non-broadcast recipient.

## Android receive and archive policy

Android's announcement retention differs from the consensus targets above.
`GossipSyncManager` rejects announcements older than 180 seconds when archiving
and uses the same threshold in its periodic cleanup. While announcements are
stored, the cleanup loop waits 60 seconds between sweeps; it sleeps while the
announcement store is empty. Sync snapshot construction excludes announcements
older than 180 seconds, and cached snapshots expire when their earliest
announcement exceeds that age. Expired announcements can remain stored until
cleanup or explicit removal, but are excluded when the next snapshot is built.

For signed MESSAGE, FILE_TRANSFER, VOICE_FRAME and LEAVE packets, Android uses the
live peer registry entry's signing key whenever the sender is present in the live
registry (including provisional entries that have not yet learned a signing key).
When the sender is absent from the live peer registry, broadcast MESSAGE,
broadcast FILE_TRANSFER, and LEAVE packets fall back to the signing key persisted
by a completed authenticated peer-state exchange over Noise; directed MESSAGE,
directed FILE_TRANSFER, and VOICE_FRAME packets remain restricted to live peers.
A signature must verify with the selected key. Packet-type checks still apply,
including LEAVE's age bound and the live-peer and age checks for public voice
frames. This fallback is not restricted to REQUEST_SYNC responses. Accepted
packets follow normal handling, including relay when TTL and existing relay rules
allow. The fallback adds no age limit for broadcast MESSAGE or FILE_TRANSFER
packets.

The broadcast message handler can display an absent sender under its cached
nickname, or peer ID, when authenticated signing state is persisted. A present
peer with an unverified nickname remains rejected by that handler.

For archiving another sender's broadcast MESSAGE, the shared gossip manager
checks the registered transport lookups; a standalone MeshCore, as used by Wear,
checks its own peer registry. If the applicable lookup does not report that
sender present, the message is not archived for later sync. Own broadcasts
bypass this check; ANNOUNCE retention is unchanged. This is a presence check at receipt time, not a
permanent marker of departure: a returning sender can be archived again. After
an announcement is purged, its age can no longer trigger removal of messages
inserted later; capacity eviction and explicit removal remain available.

Android emits REQUEST_SYNC and its responses with TTL=0. Relay suppression relies
on TTL; the relay manager does not independently exclude REQUEST_SYNC or its
responses.

## Configuration (Debug Sheet)

Exposed under “sync settings” in the debug settings sheet:
- Max packets per sync (default 100)
- Max GCS filter size in bytes (default 256, min 128, max 1024)
- GCS target FPR in percent (default 1%, 0.1%–5%)
- Derived values (display only): P and the estimated maximum number of elements that fit into the filter.

Backed by `DebugPreferenceManager` getters and setters:
- `getSeenPacketCapacity` / `setSeenPacketCapacity`
- `getGcsMaxFilterBytes` / `setGcsMaxFilterBytes`
- `getGcsFprPercent` / `setGcsFprPercent`

## Android Integration

- New/updated types and classes:
  - `MessageType.REQUEST_SYNC` (0x21) in `BinaryProtocol.kt`
  - `RequestSyncPacket` in `model/RequestSyncPacket.kt`
  - `GCSFilter` and `PacketIdUtil` in `sync/`
  - `GossipSyncManager` in `sync/`
- `BluetoothMeshService` wires and starts the sync manager, schedules per-peer initial (unicast) and periodic (broadcast) syncs, and forwards seen public packets (including our own) to the manager.
- `PacketProcessor` handles REQUEST_SYNC and forwards to `BluetoothMeshService` which responds via the sync manager with responses targeted only to the requester.

## Compatibility Notes

- GCS hashing and TLV structures are fully specified above; other implementations should use the same hashing scheme and payload layout for interoperability.
- REQUEST_SYNC and responses are local-only and MUST NOT be relayed. Implementations SHOULD use TTL=0 to prevent relaying. If an implementation requires TTL>0 for local delivery, it MUST still ensure that REQUEST_SYNC and responses are not relayed beyond direct neighbors (e.g., by special-casing these types in relay logic).

## Consensus vs. Configurable

The following items require consensus across all implementations to ensure interoperability:

- Packet ID recipe: first 16 bytes of SHA‑256(type | senderID | timestamp | payload).
- GCS hashing function and mapping to [0, M) as specified above (v1), and MSB‑first bit packing for the bitstream.
- Payload encoding: TLV with 16‑bit big‑endian lengths; TLV types 0x01 = P (uint8), 0x02 = M (uint32), 0x03 = data (opaque).
- Packet type and scope: REQUEST_SYNC = 0x21; local-only (not relayed); only ANNOUNCE and broadcast MESSAGE are synchronized; ANNOUNCE de‑dupe is “latest per sender peerID”.

The following are requester‑defined and communicated or local policy (no global agreement required):

- GCS parameters: P and M are carried in the REQUEST_SYNC and must be used by the receiver for membership tests. The sender chooses size and FPR; receivers MUST cap accepted data length for DoS protection.
- Local storage policy: how many packets to consider and how you determine the “latest” announcement per peer.
- Sync cadence: how often to send REQUEST_SYNC and initial delay after new neighbor connection; whether to use unicast for initial per-peer sync versus broadcast for periodic sync. The number of packets included is bounded by the debug setting and filter capacity.

Validation and limits (recommended):

- Reject malformed REQUEST_SYNC payloads (e.g., P < 1, M <= 0, or data length too large for local limits).
- Practical bounds: data length in [0, 1024]; P in [1, 24]; M up to 2^32‑1.

Versioning:

- This document defines a fixed GCS hashing scheme (“v1”) with no explicit version field in the payload. Changing the hashing or ID recipe would require a new message or an additional TLV in a future revision; current deployments must adhere to the constants above.
