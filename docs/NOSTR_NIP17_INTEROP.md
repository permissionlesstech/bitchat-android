# Nostr NIP-17 / NIP-44 v2 & Kind 10050 Interoperability

This document specifies how BitChat Android interoperates with standard NIP-17 / NIP-44 v2 / NIP-59 Nostr clients (such as Damus, Amethyst, Primal, and 0xchat) while maintaining full backward compatibility with deployed BitChat iOS and Android clients and preserving strict isolation between account and geohash identities.

## 1. Cryptographic Wire Formats

BitChat Android supports two distinct private-envelope formats for kind-`1059` gift wraps and kind-`13` seals:

| Format | Prefix / Detection | Cipher & Key Schedule | Padding | Use Case |
| --- | --- | --- | --- | --- |
| `LEGACY_V2` | `v2:` + base64url | Compressed secp256k1 shared point, HKDF-SHA256 (`salt=""`, `info="nip44-v2"`), XChaCha20-Poly1305 (`NostrCrypto.encryptLegacyBitChatEnvelope`) | None | Deployed BitChat clients & geohash DMs |
| `NIP44_V2` | Standard Base64 starting with version `0x02` (`'A'` + `'g'..'v'`, never `v2:` or `#`) | secp256k1 x-only even-Y ECDH (`shared_x`), `HKDF-Extract(salt="nip44-v2", ikm=shared_x)`, `HKDF-Expand(prk, info=nonce, L=76)` -> ChaCha20 (RFC 8439, 12B nonce, counter 0) + HMAC-SHA256(hmacKey, nonce \|\| ciphertext) (`Nip44v2`) | Exact NIP-44 power-of-two padding (min 32B, max 65536B) | Standard NIP-17 clients & upgraded BitChat peers |

### Strict NIP-59 / NIP-17 Validation (Fail-Closed)

`NostrProtocol.decryptPrivateMessageDetailed` enforces all of the following before returning plaintext:

1. Outer ciphertext UTF-8 length `<= 87,472` bytes (the NIP-44 v2 maximum).
2. Outer event `kind == 1059` (`GIFT_WRAP`), exclusively addressed to the recipient's x-only public key via `p` tag(s), with a valid BIP-340 Schnorr signature.
3. Unwrapped inner seal has `kind == 13` (`SEAL`), empty `tags`, and a valid BIP-340 Schnorr signature.
4. Inner seal encryption format matches the outer gift-wrap encryption format (prevents downgrade or format-confusion attacks).
5. Decrypted inner rumor has `kind == 14` (`DIRECT_MESSAGE`), `sig == null` (unsigned), `rumor.pubkey == seal.pubkey` (case-insensitive), valid recipient `p` tag rules for its format, and a canonical NIP-01 `id` digest if an `id` field is present.
6. Inbound rumor timestamp is within the plausible clock/replay window (at most 10 minutes in the future and at most 48 hours + 15 minutes in the past).

## 2. Per-Peer Three-Mode Interoperability State Machine

`NostrPeerInteropStore` tracks each account-level peer's observed wire mode by normalized 64-character lowercase hex pubkey:

| Mode | Wire Value | Outbound Envelope | Outbound Rumor Content | BitChat ACKs / Controls / Remote Media |
| --- | --- | --- | --- | --- |
| `BITCHAT_LEGACY_V2` (or unknown/`null`) | `bitchatLegacyV2` | `LEGACY_V2` | `bitchat1:` packet | Enabled |
| `BITCHAT_NIP44_V2` | `bitchatNIP44v2` | `NIP44_V2` | `bitchat1:` packet | Enabled (in `NIP44_V2`) |
| `STANDARD_NIP17_PLAINTEXT` | `standardNIP17Plaintext` | `NIP44_V2` | Plain UTF-8 text | Suppressed (`DELIVERED`, `READ_RECEIPT`, favorite controls, and `[bitchat-media:v1:...]` are never sent) |

### Transition Rules

- **Never upgrade without observed evidence:** Unknown peers default to `LEGACY_V2` (`bitchat1:`).
- **Observed account-mailbox `bitchat1:` traffic (1:1 DM or private group state/message):**
  - Inside `NIP44_V2` -> records `BITCHAT_NIP44_V2`. Outbound 1:1 DMs, ACKs, and private group deliveries to that peer use `NIP44_V2`.
  - Inside `LEGACY_V2` -> records `BITCHAT_LEGACY_V2`. Outbound traffic stays on `LEGACY_V2`.
- **Observed account-mailbox non-`bitchat1:` plaintext traffic:**
  - Drops `verify:` prefixes, blank bodies, or bodies exceeding `16,384` UTF-8 bytes.
  - Records `STANDARD_NIP17_PLAINTEXT` and maps `nostr_<16hex> -> <64hex>` as an account DM alias.
  - Delivers the message with stable ID (`rumorId` when 64-hex, else deterministic SHA-256 fallback) and sends no BitChat receipts.
  - Attempting to send private media to a `STANDARD_NIP17_PLAINTEXT` peer is blocked cleanly so BitChat remote-media markers and keys are never leaked to external clients.

## 3. Account vs. Geohash Identity Isolation

- A `nostr_<16hex>` conversation is routed as a **geohash DM** if and only if `GeohashConversationRegistry.get(convKey)` holds a source geohash.
- Account-mailbox DMs (`geohash.isEmpty()`) never write to `GeohashConversationRegistry` or `GeohashAliasRegistry`. External NIP-17 peers without a local Noise key or favorite entry are stored in `NostrPeerInteropStore` and routed via `NostrTransport.sendAccountDirectMessage` using the account identity.
- Geohash DMs (`geohash.isNotEmpty()`) accept both `LEGACY_V2` and `NIP44_V2` outer envelopes for `bitchat1:` payloads, drop non-`bitchat1:` plaintext and private-group payloads, always reply with the derived per-geohash identity, and **never** read from or write to `NostrPeerInteropStore`.

## 4. Kind 10050 DM Relay Lists & Fan-Out

### Publishing Our Own Kind 10050 Event

`DmRelayListPublisher` mirrors iOS `DMRelayListPublisher`:

- Computes `SHA-256("<pubkeyHex>|<relay1,relay2,...>")` over validated public `wss://` default DM relays.
- Publishes via `NostrRelayManager.sendEventConfirmed` only when the account identity or relay list changes and at least one default DM relay is connected.
- Persists the digest **only** after a relay confirms NIP-01 `OK` and the account identity is still current (protecting against stale writes across panic wipes). If no relay confirms, nothing is persisted and the next connection attempt retries.
- **Stealth Mode hook:** Publishing is gated by `allowPublish` (`NostrBackgroundRuntime.allowDmRelayListPublish`, wired for Stealth Mode). When `allowPublish()` returns `false`, no kind-`10050` event is published or cached.

### Resolving Recipient Kind 10050 Relays & Fan-Out

- `NostrProtocol.normalizeRelayUrl` validates every relay URL via `PublicInternet.httpsUrl` (converting `wss://` to `https://`), rejecting non-`wss://` schemes, credentials, queries, fragments, localhost, `.local`, `.internal`, `.home.arpa`, `.onion`, and private/link-local/reserved IP addresses, deduplicating, and capping at `8` relays per peer.
- `DmRelayListResolver` performs a bounded, deduplicated one-shot subscription (`NostrFilter.dmRelayListsFor`) on default relays with a per-pubkey cooldown and short timeout, unsubscribing on the first verified newer kind-`10050` event or on timeout.
- `NostrRelayManager.ensureDirectMessageRelays` and `sendEventToDirectMessageRelays` fan out outbound account DMs to `DEFAULT_RELAYS + verifiedPeerDmRelays` (capped at `32` extra DM relays) strictly through the existing Tor-aware WebSocket client (`OkHttpProvider.webSocketClient()`), never bypassing Tor.

## 5. Encrypted Persistence & Panic Wipe

- `NostrPeerInteropStore` persists account-level peer modes, account DM aliases, and kind-`10050` relay hints encrypted at rest in `noBackupFilesDir/nostr_interop/peer_interop.bin` using AES-256-GCM via Android Keystore (`AndroidConversationStorageCipher("bitchat_nostr_interop_v1")`) with atomic file replacement.
- During panic wipe (`ChatViewModel.performPanicClearAllData` and `GeohashViewModel.panicReset`):
  - `NostrPeerInteropStore.shared.resetForPanic()` clears in-memory state, destroys the Android Keystore alias, deletes the sealed file and any temporary file, and reports wipe confirmation into `wipeComplete`.
  - `DmRelayListPublisher.clear()` clears the confirmed digest and in-flight state.
  - `DmRelayListResolver.clear()` cancels active lookups and clears query history.
  - `NostrRelayManager.clearAllOnPanic()` drops all extra DM relays along with session relays.
