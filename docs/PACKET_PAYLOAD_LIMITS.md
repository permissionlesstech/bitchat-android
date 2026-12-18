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
| courier envelope, Nostr carrier | `0x04`, `0x28` | 64 KiB |
| `REQUEST_SYNC` | `0x21` | 8 KiB |
| `FRAGMENT` | `0x20` | 1,280 B |
| `ANNOUNCE`, `LEAVE`, `NOISE_HANDSHAKE`, `VOICE_FRAME`, board post, prekey bundle, ping, pong | `0x01`, `0x03`, `0x10`, `0x29`, `0x23`, `0x24`, `0x26`, `0x27` | 4 KiB |
| Any other value | | 128 KiB (a v1 frame stays relayable) |

Types marked by name only (courier envelope, Nostr carrier, board post, prekey
bundle, ping, pong) are iOS-only today; Android caps them so it can still relay
them safely. Group messages are described in `PRIVATE_GROUPS.md`.

A new type that needs more than a v1 frame (65,535 bytes) must be added to this
table, on both platforms, before it ships, or current receivers drop it at
decode.

## Not covered here

iOS also bounds fragment reassembly by the frame its claimed type can fill and
gives the gossip stores byte budgets. Android bounds only stored group messages
by size (4 MiB) and has not ported the rest yet.

## Tests

- `PacketPayloadLimitsWireContractTest`: literal frames with real DEFLATE
  bodies at and one byte past the announce and message caps, inside and past
  the media 32:1 expansion bound, and past the non-media 1032:1 bound.
- `PacketPayloadLimitsTest`: every capped type at and past its cap, compressed
  and uncompressed, plus exact 32:1 and 1032:1 ratio boundaries.
- `BinaryProtocolTest`: media encoder behavior either side of the 32:1 ratio.
