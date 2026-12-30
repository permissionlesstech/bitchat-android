# Packet payload limits

Receive-side admission rules for the decoded payload of a mesh packet. They
match iOS `PacketPayloadLimits` (bitchat iOS #1719). The wire format is
unchanged; media senders use the same ratio table so receivers do not reject
their frames.

Implementation: `app/src/main/java/com/bitchat/android/protocol/PacketPayloadLimits.kt`,
enforced in `BinaryProtocol` on encode and decode.

## Why per type

A compressed frame declares its original size, and raw DEFLATE lets about 1 KB
on air stand for about 1 MB decoded. Fragment reassembly lets a large
uncompressed frame arrive as a stream of small fragments. Accepted packets are
held at their decoded size, relayed, and re-served by gossip sync, so a single
frame-wide ceiling turns airtime into memory on every node.

## Rules

1. The decoded payload of a packet of type `T` may be at most `cap(T)` bytes,
   whether it arrived compressed or not.
2. For a compressed payload, both the declared original size and the compressed
   wire byte length are checked against `cap(T)` before any buffer is allocated
   or inflated (matching iOS).
3. For a compressed payload, a declared original size greater than
   `ratio(T) × compressedBytes` is rejected before inflating. For
   `FILE_TRANSFER` and `NOISE_ENCRYPTED`, `ratio(T)` is 32, matching iOS:
   legitimate media is already compressed and Noise ciphertext is
   incompressible. For every other type it is 1032, raw DEFLATE's hard
   expansion ceiling (every 258-byte match costs at least two bits), so no
   real stream can exceed it.
4. A media encoder leaves a payload uncompressed when compression would
   exceed the 32:1 receiver cap, again matching iOS. Compression at exactly
   the cap remains allowed.
5. A frame that breaks a rule fails to decode and is dropped like any other
   malformed frame: it is not relayed or stored for sync.

## Caps

Caps are at least twice the largest payload any shipping iOS or Android encoder
produces for the type. Only media-carrying types keep the framed-file ceiling.

| Type | Value | Cap |
|---|---|---|
| `FILE_TRANSFER`, `NOISE_ENCRYPTED` | `0x22`, `0x11` | `MAX_PAYLOAD_LENGTH` (10 MiB) |
| `MESSAGE`, `GROUP_MESSAGE` | `0x02`, `0x25` | 128 KiB |
| `NOSTR_CARRIER`, courier envelope | `0x28`, `0x04` | 64 KiB |
| `REQUEST_SYNC` | `0x21` | 8 KiB |
| `FRAGMENT` | `0x20` | 1,280 B |
| `ANNOUNCE`, `LEAVE`, `NOISE_HANDSHAKE`, `VOICE_FRAME`, `VIDEO_FRAME`, `BOARD_POST`, `CREW_BEACON`, prekey bundle, ping, pong | `0x01`, `0x03`, `0x10`, `0x29`, `0x2D`, `0x23`, `0x2E`, `0x24`, `0x26`, `0x27` | 4 KiB |
| Any other value | | 128 KiB (a v1 frame stays relayable) |

Types marked by name only (courier envelope, prekey bundle, ping, pong) are iOS-only
today; Android caps them so it can still relay them safely. Group messages are
described in `PRIVATE_GROUPS.md`, `NOSTR_CARRIER` in `MESH_BRIDGE_AND_GATEWAY.md` and
`BOARD_POST` in `MESH_NOTICES.md`.

A new type that needs more than a v1 frame (65,535 bytes) must be added to this
table, on both platforms, before it ships, or current receivers drop it at
decode.

## Fragment reassembly limits

Fragment reassembly (`FragmentManager`) and non-prepared outbound planning
(`FragmentingPacketSender`) enforce the same per-type frame bounds as iOS
`BLEFragmentAssemblyBuffer` and `PacketPayloadLimits.maxFrameBytes(forType:)`:

- **Count ceiling:** at most **10,000** fragments per stream (matching iOS
  `BLEFragmentHeader`). Private media v1 outbound sends retain the **256**-fragment
  compatibility cap (`PRIVATE_MEDIA_V1.md`).
- **Per-type frame ceiling (`maxFrameBytes(T)`):** `payloadCap(T) + 2,396` bytes
  (v2 header, sender, recipient, 255-hop route, compressed size, signature, and max
  padding). For `FILE_TRANSFER` and `NOISE_ENCRYPTED`, `payloadCap` is iOS's
  `FileTransferLimits.maxFramedFileBytes` (`1,179,760` B), giving a `1,182,156` B
  frame ceiling (comfortably fitting a 1 MiB file plus metadata and framing). Non-media
  types use their `cap(T)` from the table above (`6,492` B for control packets,
  `10,588` B for `REQUEST_SYNC`, `67,932` B for envelopes, `133,468` B for messages
  and unknown types).
- **Global buffer & map overhead:** at most **64** active sets and **4 MiB** total
  buffered bytes across all streams. Each distinct retained fragment index charges
  **64 bytes** of map overhead in addition to its data bytes so tiny-fragment floods
  stay bounded; identical duplicates add no charge.
- **Sliding inactivity timeout & max lifetime:** assemblies expire **30 seconds**
  after the last newly stored fragment index (not the first fragment) or **5 minutes**
  after the first fragment (measured on a monotonic clock), so multi-second transfers
  near 1 MiB complete while stalled streams, duplicate replays, and slow-loris drips
  cannot pin reassembly slots indefinitely.
- **Type integrity:** nested fragments (`originalType == FRAGMENT`) are rejected on
  arrival, and a completed reassembly whose decoded packet type differs from the
  claimed `originalType` is dropped and immediately freed.

## Not covered here

iOS also gives every gossip store a byte budget. Android bounds stored
`groupMessages`, `fragments`, and `fileTransfers` (4 MiB each) in
`GossipSyncManager` and pending packets in `PacketProcessor` (8 MiB) using
`BitchatPacket.retainedPayloadBytes` (decoded payload plus preserved compressed
wire bytes). Public `messages` remains count-bounded, and Android has not ported
the remaining iOS gossip byte budgets yet.

## Tests

- `PacketPayloadLimitsWireContractTest`: literal frames with real DEFLATE
  bodies at and one byte past the announce and message caps, compressed wire
  payloads at and one byte past the announce cap, inside and past the media
  32:1 expansion bound, and past the non-media 1032:1 bound.
- `PacketPayloadLimitsTest`: every capped type at and past its cap, compressed
  (decoded and wire byte length) and uncompressed, exact 32:1 and 1032:1 ratio
  boundaries, and per-type `maxFrameBytes` limits.
- `BinaryProtocolTest`: media encoder behavior either side of the 32:1 ratio.
- `GossipSyncGroupTest` & `PacketProcessorLoadTest`: retained compressed wire
  byte accounting and oversized-entry non-eviction against store and ingress
  byte budgets.
- `FragmentManagerTest` & `FragmentingPacketSenderTest`: >256-fragment (~1 MiB)
  reassembly and outbound sending, 10,000-fragment boundary, per-type frame caps,
  nested/spoofed inner types, 64-byte map-entry global budget, and sliding timeout.
