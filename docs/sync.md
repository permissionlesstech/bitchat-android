# GCS Filter Sync (REQUEST_SYNC)

This document specifies the gossip-based synchronization feature for BitChat, inspired by Plumtree. It ensures eventual consistency of public packets (ANNOUNCE and broadcast MESSAGE) across nodes via periodic sync requests containing a compact Golomb‑Coded Set (GCS) of recently seen packets.

## Overview

- Each node maintains a rolling set of public BitChat packets it has seen recently:
  - Broadcast messages (MessageType.MESSAGE where recipient is broadcast)
  - Identity announcements (MessageType.ANNOUNCE)
  - Default retention is 100 recent packets (configurable in the debug sheet). This value is the maximum number of packets that are synchronized per request (across both types combined).
- Nodes do not maintain a rolling Bloom filter. Instead, they compute a GCS filter on demand when sending a REQUEST_SYNC.
- By default in the foreground, Android sends a REQUEST_SYNC to each known direct neighbor every 30 seconds (local only; not relayed). Background and low-battery profiles use longer intervals; periodic sends are skipped without peers.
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

- Header: normal BitChat header with TTL indicating “local-only” semantics. Implementations SHOULD set TTL=0 to prevent any relay; neighbors still receive the packet over the direct link-layer. The recipient may be broadcast or a specific peer. Android targets each known direct neighbor for periodic sync and the specific peer for per-peer initial sync; discovery requests may use broadcast.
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
- Periodic: every 30 seconds by default in the foreground, send REQUEST_SYNC with a freshly computed GCS snapshot, directed to each known immediate neighbor on Android, and mark as local‑only (TTL=0 recommended; do not relay). As local cadence policy (see "Consensus vs. Configurable"), clients may skip periodic sends when no peers are connected and scale the periodic interval on battery/background profiles (e.g., 60 s in foreground low-battery modes; 120–300 s while backgrounded), immediately restoring foreground cadence on return to the foreground.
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

Announcement retention and pruning (consensus):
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
- Announcements included in the GCS MUST be at most 60 seconds old at the time of filter construction; older announcements are excluded by pruning.

Not included:
- Private messages and any packets addressed to a non-broadcast recipient.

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
- `BluetoothMeshService` wires and starts the sync manager, schedules per-peer initial and periodic directed syncs, and forwards seen public packets (including our own) to the manager.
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
- Sync cadence: how often to send REQUEST_SYNC and initial delay after new neighbor connection; whether periodic requests use per-peer unicast or broadcast. The number of packets included is bounded by the debug setting and filter capacity.

Validation and limits (recommended):

- Reject malformed REQUEST_SYNC payloads (e.g., P < 1, M <= 0, or data length too large for local limits).
- Practical bounds: data length in [0, 1024]; P in [1, 24]; M up to 2^32‑1.

Versioning:

- This document defines a fixed GCS hashing scheme (“v1”) with no explicit version field in the payload. Changing the hashing or ID recipe would require a new message or an additional TLV in a future revision; current deployments must adhere to the constants above.

## Android public-message receive policy

Public broadcast MESSAGE packets normally need a timestamp within 120 seconds
of the receiver's clock. A marked response needs both TTL=0 (original inner and
outer fragment TTL for reassembled packets) and an open request to the neighbor
that delivered it, and may carry a message up to six hours old. The future bound
remains 120 seconds for requested history too. The signature must verify against
the author's live signing key; Android does not fall back to persisted-key lookup
for senders absent from the live peer registry here.

Requests stay open for 60 seconds, measured with a monotonic elapsed clock.
Periodic requests target known direct neighbors on the power-aware sync cadence:
30 seconds by default in the foreground, 60 seconds in foreground low-battery
modes, and 120–300 seconds in the background. Periodic and untargeted initial requests are skipped
when no peers are connected; explicitly scheduled per-peer requests still run. A discovery broadcast does not open a response window.
Repeated requests can keep a neighbor's response window continuously open.
The registry records a request when it is handed to the send delegate; it does
not acknowledge delivery or bind replies to a particular filter or request ID.
Matching uses the current transport-to-peer mapping, not proof of authenticated
link ownership. Reassembled packets use the completing fragment's ingress source;
this does not establish that every fragment arrived from that neighbor.
Reassembly suppresses relaying and records the maximum of inner and outer
fragment TTL locally for sync-response classification; completing outer fragments
for rejected or RSR-marked inner packets are not relayed.

Older clients omit the RSR flag. An unmarked TTL-zero message from a requested
neighbor is eligible for the same age exception. Other unmarked public messages
use the two-minute window. A marked public message without a matching request or
with non-zero TTL is rejected, including when its timestamp is recent.
`PacketRelayManager` also suppresses relaying packets carrying the RSR flag
regardless of TTL.

The request check uses the delivering neighbor, which can differ from the author.
Bluetooth resolves the incoming device address through its peer map. Wi-Fi Aware
resolves the socket's peer alias. The shared MeshCore also requires that resolved
peer to be direct. A missing binding prevents the history exception.

This policy leaves private packets, ANNOUNCE, LEAVE, FILE_TRANSFER, and
VOICE_FRAME on their existing SecurityManager validation paths (while
PacketRelayManager still suppresses relaying any packet carrying the RSR flag).
It can reject live messages when clocks differ by more than two minutes and
history received after a request expires. A requested neighbor can still replay
signed messages within the accepted age range.

The packet codec recognizes and preserves the RSR header bit (`0x10`) for
received packets, and gossip archive ingestion strips per-hop RSR and
reassembly-TTL metadata before storing packets. Outgoing sync-response marking
and persisted-identity history recovery are outside this receive policy.
