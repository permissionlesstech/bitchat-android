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
2. For a compressed payload, the declared original size is checked against
   `cap(T)` before any output buffer is allocated.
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
| `ANNOUNCE`, `LEAVE`, `NOISE_HANDSHAKE`, `VOICE_FRAME`, board post, prekey bundle, ping, pong, announce v2 | `0x01`, `0x03`, `0x10`, `0x29`, `0x23`, `0x24`, `0x26`, `0x27`, `0x2C` | 4 KiB |
| Any other value | | 128 KiB decode bound; dropped, never relayed |

Types marked by name only (courier envelope, board post, prekey bundle, ping, pong,
announce v2) are iOS-only today. Android does not decode them; it lists them in
`RelayOnlyMessageTypes` and relays them under these caps, so iOS features keep
crossing Android hops.

Any other type is dropped on receipt and never relayed, on both platforms. An
unrecognized type is unauthenticated and opaque, so relaying it would let any peer
spend the mesh's airtime. A new type must therefore ship in every client's type
table (Android `MessageType` or `RelayOnlyMessageTypes`) before it can cross the
mesh.

Group messages are described in `PRIVATE_GROUPS.md`, and `NOSTR_CARRIER` is described
in `MESH_BRIDGE_AND_GATEWAY.md`.

A new type must be added to this table, on both platforms, before it ships, or
current receivers drop it.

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
  and the decode bound on unknown types).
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

iOS also gives the gossip stores byte budgets. Android bounds stored group messages
by size (4 MiB) and has not ported the rest of the gossip byte budgets yet.

## Tests

- `PacketPayloadLimitsWireContractTest`: literal frames with real DEFLATE
  bodies at and one byte past the announce and message caps, inside and past
  the media 32:1 expansion bound, and past the non-media 1032:1 bound.
- `PacketPayloadLimitsTest`: every capped type at and past its cap, compressed
  and uncompressed, exact 32:1 and 1032:1 ratio boundaries, and per-type
  `maxFrameBytes` limits.
- `BinaryProtocolTest`: media encoder behavior either side of the 32:1 ratio.
- `FragmentManagerTest` & `FragmentingPacketSenderTest`: >256-fragment (~1 MiB)
  reassembly and outbound sending, 10,000-fragment boundary, per-type frame caps,
  nested/spoofed inner types, 64-byte map-entry global budget, and sliding timeout.
