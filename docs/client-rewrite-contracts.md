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
| Application state | Peer unions, canonical private conversations, chronological history, delivery/read behavior, media migration policy | `AppStateStoreTest`, `PrivateChatManagerTest`, `MediaSendingManagerMigrationTest` |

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
subscription window, while retaining its 48-hour receive lookback.

Geohash directory downloads and the weekly bundled-asset update use
`relays/online_relays_gps.csv` from the bitchat repo, the source used by iOS
`GeoRelayDirectory`. Android deduplicates accepted rows by a lowercase endpoint
key, omits port 443, retains other accepted ports in 1 through 65535, and breaks
distance ties by that key. `RelayDirectoryTest` covers endpoint normalization,
duplicate deduplication, conflicting-duplicate rejection and distance ties.
`RelayDirectoryAddressTest` covers whole-directory rejection for invalid
addresses, coordinate bounds and invalid ports, along with host/IP rules and
the shared address parity vectors. Shared synthetic selection and address
vectors and the Android/Swift check commands are documented in
[the relay-selection test guide](../tools/relay-selection/README.md).
Matching selections also depend on the loaded entries; source alignment does not
guarantee matching snapshots or delivery.

`RelayDirectory` rejects the file when a row fails its host, remote-IP,
coordinate or field-count checks, or when duplicate endpoints have conflicting
coordinates. It accepts two header forms after trimming and lowercasing:
`Relay URL,Latitude,Longitude` and `Relay URL,Lat,Lon`. The limits are 512 KiB,
5,000 nonblank data rows and 5,000 distinct entries. Downloads require at least
50 entries and retention of at least half the loaded entries, comparing endpoint
and coordinates. Bundled and cached startup loads use a one-entry floor without
an overlap baseline.

The weekly asset-update job validates a temporary download with
`RelayDirectoryAssetUpdateTest` before replacing `nostr_relays.csv`. The test
uses the production validator with the download entry minimum and the current
bundled asset as the retention baseline. A failed download or validation leaves
the bundled asset unchanged.

Directory addresses follow iOS `GeoRelayDirectory.validatedDirectoryAddress` and
`NostrProtocol.isDisallowedRemoteHost`: bare multi-label ASCII hostnames (with
optional port) or `wss`/`https` URLs with an empty or root path, rejecting
userinfo, queries, fragments, non-root paths, unsupported schemes, percent
escapes, trailing dots, single-label/local/special-use hosts (`localhost`,
`.localhost`, `.local`, `.internal`, `.home.arpa`), malformed DNS labels,
IPv4/IPv6 literals, and non-global legacy IPv4 forms. U+001C through U+001F are
rejected before whitespace trimming, ASCII control characters in coordinates are
rejected, and Java numeric type suffixes are rejected after decimal numbers and
hexadecimal exponents while hexadecimal mantissa digits remain supported. Minor
platform whitespace differences remain (for example, Android rejects
zero-width-space padding that Foundation trims). `RelayDirectoryValidationTest`
and `RelayDirectoryBoundaryTest` cover these checks; they do not establish
acceptance parity for arbitrary inputs.

At startup, a cache with a missing or different source URL is excluded from
loading, even when deletion returns false. An invalid or oversized
current-source cache falls back to the bundled asset.
`RelayDirectoryStartupRobolectricTest` tests this loading decision with
synthetic files and injected deletion/size failures. Remote downloads refuse
HTTP redirects and enforce the 512 KiB limit on both `Content-Length` and
streamed bytes; a download rejected by validation preserves the loaded list and
leaves the update timestamp unchanged. One refresh worker sleeps until the next
staleness boundary after a successful update. Failed downloads or rejected
directories use retry delays of 5, 15, 45, 120 and then 360 minutes, capped at
360 minutes. Refresh attempts depend on staleness and the running process; their
success and adoption by existing subscriptions are not guaranteed here.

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
