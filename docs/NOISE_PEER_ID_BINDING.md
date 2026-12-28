# Noise peer-ID binding

Mesh wire peer IDs are exactly 16 lowercase hexadecimal characters derived as
`hex(SHA-256(noiseStaticPublicKey)[0..<8])`. Android enforces that binding at
both identity entry points:

- A verified announcement must carry a 32-byte Noise static key whose derived
  ID matches both the packet sender and routed sender.
- A Noise XX initiator or responder must authenticate a remote static key whose
  derived ID matches the claimed session key before transport ciphers are
  exposed or an authentication callback runs.

Inbound rehandshakes use a separate responder candidate. An established
session remains active until the candidate completes and passes the binding;
failure or mismatch destroys only the candidate. BLE mappings, Wi-Fi socket
rebinds, gossip, sync, and peer-last-seen effects run only after announcement
validation succeeds. A Wi-Fi discovery identity is not destructively rebound
from a self-signed announce. A direct announce creates only a provisional claim
and starts a fresh replacement handshake on that exact transport generation.
The alias is promoted only when the same challenged, still-active socket
delivers the Noise frame that completes bound authentication. A peer-ID-only,
unsolicited, cross-link, or stale-socket callback cannot authorize that rebind;
the expected-socket comparison and alias mutation are atomic with socket
replacement.
Promotion also refuses to displace a different live socket already authenticated
under the canonical peer ID.

Leave packets use the existing signed wire format and are accepted only when
the signature matches the key learned from a verified announcement and the
timestamp is within the five-minute security window. Invalid, stale, future,
or unsigned leaves therefore cannot evict the claimed peer or be relayed. A
valid leave removes the peer through the normal peer-manager path, which also
clears its active Noise session.

Announcements no longer write fingerprint mappings. Those mappings are created
only by the authenticated Noise-session callback. A known peer's signing key
also cannot change based on an announcement or merely because some session for
that peer ID is active. Rotation requires an authenticated peer-state proof
tied to the exact Noise channel; ambient session presence is not enough.
The same authenticated callback restores any existing Noise-key-to-Nostr
relationship under the canonical 16-hex mesh ID; unproven announcements never
write that routing index.

Generation-sensitive consumers use the 32-byte Noise handshake hash as a local
session token. The hash is cloned before handshake-state zeroization, and
session lookup, decrypt, expected-token encrypt, and leased identity mutation
share the Noise manager lock. A same-static replacement therefore cannot reuse
the previous generation's proof or destroy a session while a bound mutation is
in progress.

## Transport replay protection

Each established Noise direction sends a four-byte unsigned big-endian nonce
followed by ChaCha20-Poly1305 ciphertext and its 16-byte tag. The cipher nonce
is four zero bytes followed by that nonce encoded as an eight-byte
little-endian integer. Associated data is empty.

The receiver retains a 1024-nonce sliding window per session generation. Bit
zero is the highest successfully authenticated nonce; increasing it by `d`
moves every retained bit from offset `o` to `o + d`, dropping offsets at or
above 1024. A jump of at least 1024 clears the bitmap. A nonce at most
`highest - 1024` is too old. Within the window, an unseen reordered nonce is
eligible once; a seen nonce is rejected. Nonce zero is eligible in a fresh
session. Authentication must succeed before the watermark or bitmap changes.
A new authenticated session resets both; replay state is not inherited.

`NoiseSessionReplayVectorTest` supplies independent literal transport frames
using synthetic key bytes `00..1f`, UTF-8 plaintext `synthetic`, and no
associated data, generated with JDK ChaCha20-Poly1305. It drives
`NoiseSession.decrypt`, not just the bitmap helper: first delivery, bit/byte
shifts, reordered delivery, duplicate rejection, offsets 1023/1024, and a bad
tag followed by the valid frame. For example nonce zero's complete frame is
`000000006bc12c45c583d2b8708b09291e7287cde40d0d3f5f16eb8ca5`.
These synthetic transport fixtures do not claim a physical interoperability
run or replace the separate Noise handshake vectors.

## Session recovery

All three behaviours follow the iOS client and use the ordinary XX wire messages.

- When an undecryptable `NOISE_ENCRYPTED` packet arrives from a verified peer
  with no established session, the mesh layer starts a fresh handshake (if one
  is not already in progress). Packets from unknown or unverified peers,
  packets carrying an invalid Ed25519 signature, and relayed/bridged packets
  (`ttl < MAX_TTL`) when another local transport already holds an established
  session for that peer are ignored.
- An initiator handshake started by the mesh layer owns one automatic retry. If
  it makes no progress for 10 seconds, the session manager expires it and
  raises a recovery request. The mesh layer sends the retry only while the
  transport is active and the peer is still active; otherwise the request is
  cancelled. The retry itself never retries. Establishment, a new handshake, or
  peer removal cancels a pending request, and a request that finds a handshake
  already in progress transfers its retry to that handshake.
- The BLE mesh records the exact direct link each handshake completed on while
  that link is current and not observed for a different peer, retiring proofs
  belonging to any previous session generation. When a verified direct announce
  arrives on a link that no current link proof covers and an established
  session exists, the session is revalidated with a fresh handshake. The
  replacement runs as a candidate beside the established session, which keeps
  encrypting and decrypting, and keeps its link proofs, until the replacement
  completes. A replacement that stalls expires after 10 seconds and leaves the
  established session in place.
  Revalidation runs at most once per link per minute; skipped, deferred, or
  unsent attempts release the cooldown reservation, and an attempt whose
  message 1 could not be sent is withdrawn so the next one can start at once.
  Link IDs are unique per connection.
- Whenever a completed handshake replaces an established session, on either
  side, the replaced session is kept for 30 seconds to decrypt packets that were
  already in flight under it, like WireGuard's "previous" session. Nothing is
  encrypted under it. A packet it decrypts carries the replaced generation's
  binding, so generation-bound state (authenticated peer state) rejects it.
  Removing a peer's session also removes the replaced one.
- When both peers start a handshake at once, the lower peer ID keeps its own and
  refuses the other's message 1, unless its own has already made no progress
  for 10 seconds: a timed-out handshake always yields, even before the sweep
  removes it.
- Handshake timeouts, the replaced session's lifetime and rekey age are measured
  on the monotonic elapsed-realtime clock, so a wall-clock change neither
  extends nor shortens how long a handshake or key is kept.
- Because local transports (`BLE`, `WIFI`) hold independent Noise session
  managers under the same peer ID, a transport does not forward bridged locally
  originated `NOISE_HANDSHAKE` or `NOISE_ENCRYPTED` packets directly to a peer
  it already has a direct connection to. Third-party relayed packets continue
  to bridge across transports normally.

## Remaining TOFU boundary

The first public announcement is still self-signed trust-on-first-use. An
attacker can copy a public Noise key and self-sign an announcement, but cannot
complete the bound Noise handshake for that ID. Public-mesh identity admission
is intentionally not gated behind an automatic handshake in this change; doing
so is a separate availability/protocol decision.

Consequently, discovery metadata or capability bits in an announcement are
hints, not proof of Noise-key possession. Security-sensitive capabilities must
be confirmed inside the authenticated Noise channel before they are pinned or
used to authorize a downgrade-sensitive behavior.

## Verification QR freshness

Verification QR timestamps are signed Unix seconds. The scanner accepts a
validly signed QR only when its timestamp is within 300 seconds of the local
clock in either direction (inclusive), unless the caller supplies a different
age limit. Future dating does not extend this window. An absolute timestamp
difference larger than `Long.MAX_VALUE` saturates to `Long.MAX_VALUE`; signed
subtraction or absolute-value overflow must never produce a small accepted age.

Fixed freshness vectors at synthetic receiver time `1700000000` seconds:

| QR timestamp | Absolute skew | Default freshness result |
|---|---:|---|
| `1699999700` | 300 | accept |
| `1700000300` | 300 | accept |
| `1699999699` | 301 | reject |
| `1700000301` | 301 | reject |
| `-9223372036854775808` | saturated | reject |
| `9223372036854775807` | greater than 300 | reject |

Signature and key validation still apply after this freshness check.

## Verification challenge and response TLVs

Inside an established Noise session, `VERIFY_CHALLENGE` (`0x10`) encodes two
sequential TLVs (`0x01` UTF-8 `noiseKeyHex`, `0x02` `nonceA`) and
`VERIFY_RESPONSE` (`0x11`) appends a third (`0x03` Ed25519 signature). Each
TLV header is one unsigned type byte followed by one unsigned 8-bit length byte
(`0..255`), matching the iOS `UInt8` wire layout.

Decoders must treat length bytes as unsigned integers (`0..255`) and return
`null` fail-closed whenever fewer than two header bytes remain, the TLV type
does not match, or the remaining payload is shorter than the declared length.
High-bit lengths (`0x80..0xFF`) must never sign-extend into negative slice
bounds.

Fixed TLV vectors (hex):

| Payload (hex) | Parser | Expected result |
|---|---|---|
| `0104616263640202cafe` | challenge | `noiseKeyHex = "abcd"`, `nonceA = cafe` |
| `0104616263640202cafe0303010203` | response | `noiseKeyHex = "abcd"`, `nonceA = cafe`, `signature = 010203` |
| `01046162` | challenge | reject (`null`, truncated value) |
| `0204616263640202cafe` | challenge | reject (`null`, wrong type) |
| `0104616263640202cafe` | response | reject (`null`, missing TLV `0x03`) |
| `018000` | challenge / response | reject (`null`, unsigned length 128 exceeds remaining bytes) |

## Verification deep-link confirmation

External `bitchat://verify` deep links never auto-start QR verification on
arrival, and QR verification never mutates cached peer identity metadata before
challenge-response verification succeeds. After signature and freshness
validation, the client resolves the currently connected mesh peer matching the
QR Noise key and fails closed if no matching peer is connected or if the peer
is blocked by Noise fingerprint or Nostr public key. Otherwise, it presents a
confirmation dialog and verification status cards (`Checking`, `NoAnswer`,
`Verified`) show the matched connected peer's trimmed live announced nickname
(`PeerInfo.nickname`), never `state.peerNicknames`, saved contact/history names,
the untrusted QR nickname, or an internal peer ID, falling back to the localized
Unknown label when blank, `"Unknown"` (case-insensitive), or equal to the peer
ID. The dialog also shows the formatted Noise fingerprint and whether the peer
is on a direct nearby connection or a relayed path. QR challenge-response
verification begins only after explicit user confirmation, and blocked peers
are also rejected across inbound verification challenges, deferred challenge
delivery, and response processing.

Pending QR challenges track elapsed monotonic time separately from wall-clock
QR freshness (300 seconds). Matching camera rescans within 20 seconds reattach
status feedback without sending another challenge, and matching retries are
allowed after 20 seconds elapsed. Conflicting challenges for the same peer are
rejected until 300 seconds elapsed from challenge creation; reaching 300
seconds does not delete the original challenge, so a late response to its nonce
still completes verification until a fresh validated replacement overwrites it
(after which the old nonce cannot complete the new challenge).
