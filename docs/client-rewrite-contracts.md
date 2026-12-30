# Client rewrite compatibility contracts

This document defines the behavior a from-scratch BitChat client must preserve.
The executable source of truth is the JVM test suite under
`app/src/test/**/contracts`, together with the pre-existing protocol, security,
mesh, and state tests.

The remaining implementation work and milestone progress are tracked in
[test-implementation-plan.md](test-implementation-plan.md).

## Required contract layers

| Layer | Compatibility promise | Primary tests |
|---|---|---|
| Outer mesh packet | v1/v2 header widths, big-endian fields, flags, section order, route placement, signature placement, padding, compression, signing bytes, per-type payload caps ([PACKET_PAYLOAD_LIMITS.md](PACKET_PAYLOAD_LIMITS.md)) | `BinaryProtocolTest`, `ClientRewriteWireContractTest`, `PacketPayloadLimitsWireContractTest` |
| Chat payload | Flag bits, millisecond timestamp, UTF-8 byte lengths, encrypted-content substitution, optional-field order | `ClientRewriteWireContractTest` |
| Inner payloads | Noise type bytes, private-message TLVs, peer-state TLVs, file-transfer TLVs, live-voice bursts, fragment header, sync request TLVs | `ClientRewriteWireContractTest`, `AuthenticatedPeerStateTest`, `PrivateMediaTransferPreparerTest`, `VoiceBurstPacketTest`, `FragmentManagerTest` |
| Identity/security | Announcement extensions, capability bitfield endianness, Noise static-key binding, handshake identity binding, signatures | `IdentityAnnouncementTest`, `NoiseSessionManagerIdentityBindingTest`, `ClientRewritePrimitiveContractTest` |
| Sync/routing | Stable packet IDs, GCS bitstream, replay collapse, TTL handling, relay choice, confirmed graph edges | `ClientRewritePrimitiveContractTest`, `GCSFilterTest`, `PacketRelayManagerTest`, `MeshGraphServiceTest`, `TransportBridgeServiceTest` |
| Nostr | Bech32, secp256k1 key derivation, NIP-01 event IDs/signatures, NIP-44 authenticated encryption, NIP-13 PoW, authenticated NIP-17 seals, 22h outbound envelope randomization | `ClientRewriteNostrContractTest`, `NostrProtocolTest` |
| Remote media | Reference format, AES-256-GCM file layout, private-message TLV `0x02`, download address rules ([REMOTE_MEDIA_V1.md](REMOTE_MEDIA_V1.md)) | `RemoteMediaReferenceTest`, `RemoteMediaCipherTest`, `BlossomClientTest`, `PublicInternetTest` |
| Application state | Peer unions, canonical private conversations, chronological history, delivery/read behavior, media migration policy | `AppStateStoreTest`, `PrivateChatManagerTest`, `MediaSendingManagerMigrationTest` |

## Announcement admission

The wire format is unchanged. A verified announcement belongs to one received
packet and one claimed peer. The mesh checks that its signature, decoded payload
and signed bytes still match before applying the announcement. A mismatched
proof is rejected. Callers without a proof must perform full verification.
A public announcement alone cannot bind a Nostr alias. That update follows a
successful Noise handshake with the corresponding static key.
`SecurityManagerTest` covers proof binding alongside the wire contract tests.

## Nickname resolution

Nickname commands resolve only a unique identity. Case and NFC-normalized
base names use the same collision policy in command resolution, autocomplete,
and the people list. An abbreviated identity that still matches multiple
peers remains ambiguous and cannot select the first match.

A displayed or typed `#xxxx` suffix is derived from the actual mesh peer ID
(first four hex characters) or Nostr public key (last four). A suffix inside
an announced nickname is untrusted decoration. It cannot override the identity
suffix or grant self styling to a remote peer named `You`.

## Golden-vector policy

Golden vectors compare literal externally visible bytes or hashes. Do not update
them merely because an implementation changed. Update a vector only when the
wire protocol is intentionally versioned and interoperating clients are updated
together.

Round-trip tests remain useful but are not sufficient on their own: an encoder
and decoder can share the same defect. Each critical wire format therefore has
at least one literal vector.

NIP-17 receivers should reserve safety slack beyond the maximum timestamp
randomization used by senders. Android caps outbound seal and gift-wrap
randomization at 22h, leaving 2 hours of slack inside iOS's 24-hour
subscription window. Inbound Android rumors retain a 48-hour lookback plus
15 minutes of clock skew so the timestamp policy does not shorten offline
delivery to one day. Outer receive filters also reserve the sender's full
two-day randomization allowance; see [NIP17_TIMESTAMP_POLICY.md](NIP17_TIMESTAMP_POLICY.md).

Geohash (recipient-less) `bitchat1:` envelopes and their acks carry 8 fresh
random bytes in the embedded packet's sender field, never the mesh peer ID,
which would link a geohash identity to the device. Receivers key these
conversations on the Nostr sender pubkey and must not read the field
(`NostrEmbeddedBitChatTest`).

Bech32 byte decoding must reject nonzero discarded bits and a residual whole
five-bit symbol. A valid checksum alone does not make byte padding canonical.
Human-readable prefixes contain 1–83 characters; Nostr's extended data payloads
are not subject to Bitcoin address length limits. `Bech32PaddingTest` pins these
rules with literal checksum-valid positive and negative vectors.

## Rewrite acceptance gate

From a configured Android development environment, run:

```sh
./gradlew clientRewriteContractTest
```

The task runs the new golden vectors and the complete existing unit suite. A
rewrite is compatible only when this gate passes. Tests should be ported
unchanged when package boundaries change; adapter façades are preferable to
weakening assertions.

## Device-only acceptance

Local JVM tests cannot prove Android radio and lifecycle behavior. Before
shipping a rewrite, run the following on at least two physical devices:

1. BLE discovery, connection, disconnect, reconnect, and multi-hop relay.
2. Runtime permission denial/retry for Bluetooth, location, notifications, and
   microphone.
3. Foreground-service survival with the screen off and after process recreation.
4. Cross-client Android/iOS exchange for announce, public/private text, delivery
   and read receipts, image/audio/file transfer, sync replay, and Nostr fallback.
5. Corrupt, duplicated, reordered, delayed, and partially delivered fragments.
6. Identity rotation, verification continuity, downgrade rejection, and recovery
   after stale Noise sessions.

Those scenarios belong in instrumented tests or a two-device interoperability
harness; they must not be represented as passing JVM mocks.

### Geohash subscription tag matching

Geohash `g` tag names and values in `NostrFilter.matches` tolerate case to match
iOS and `PlaceFeedManager` tag handling. Other Nostr tag filters retain exact
names and values; this exception must not change recipient or address-tag
matching. Relay-side filtering is unchanged, so this only covers events delivered
to the client. `LocationNotesCaseAndExpiryTest` covers these boundaries with
synthetic fixtures.

### Embedded Nostr frame bound

The embedded Base64 decoder bounds the complete wire frame before allocation,
including v2 headers, identifiers, route hops, signature and padding. The
binary parser separately enforces the unchanged 10 MiB payload cap. Framing
allowance must not cause a valid maximum payload to be rejected, or let an
oversized declared payload through. `NostrEmbeddedPacketDecoderTest` covers
both cases with synthetic frames.

### Tor fail-closed routing

Tor routing defaults fail-closed before initialization completes, remains
fail-closed if initialization fails, and stays fail-closed during application
shutdown so in-flight HTTP or WebSocket callers cannot silently fall back to
direct connections. Route waiters must check `awaitSelectedRoute` and abort the
request when it returns `false`. `ArtiTorManagerFailClosedRobolectricTest` and
`OkHttpProviderTest` cover these invariants.
