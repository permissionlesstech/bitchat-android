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

1. Outer ciphertext UTF-8 length is bounded per format, and the same bound applies to each decrypted inner layer:
   - `NIP44_V2`: `<= 87,472` bytes, the NIP-44 v2 maximum.
   - `LEGACY_V2` (`v2:` prefix): `<= 655,360` bytes (640 KiB). The largest legacy envelope the sender produces is a maximum-length private-group message, about 573 KB, so the receiver is never stricter than the sender.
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
    - A BitChat payload too large for a NIP-44 v2 layer (more than 65,535 plaintext bytes, e.g. a maximum-length group message) is sent as `LEGACY_V2` instead, which BitChat receivers still accept. The receiver then records `BITCHAT_LEGACY_V2` for that sender until its next `NIP44_V2` envelope.
  - Inside `LEGACY_V2` -> records `BITCHAT_LEGACY_V2`. Outbound traffic stays on `LEGACY_V2`.
- **Signed invites:** every app that makes a friend or group invite reads `NIP44_V2`, so a valid one records `BITCHAT_NIP44_V2`, unless the peer was seen to use `LEGACY_V2`.
- **Favorites:** a peer in `BITCHAT_NIP44_V2` gets the signed `[FAVORITED]` message, others the plain `[FAVORITED]:<npub>`. Android up to 2.2.0 drops private messages over 255 bytes, which the signed one is. Accepting an invite always sends the signed one.
- **Observed account-mailbox non-`bitchat1:` plaintext traffic:**
  - Drops `verify:` prefixes, blank bodies, or bodies exceeding `16,384` UTF-8 bytes.
  - Records `STANDARD_NIP17_PLAINTEXT` and maps `nostr_<16hex> -> <64hex>` (or collision-fallback `nostr_<64hex> -> <64hex>`) as an account DM alias.
  - Delivers the message with stable ID (`rumorId` when 64-hex, else deterministic SHA-256 fallback) and sends no BitChat receipts.
  - Outgoing messages to a `STANDARD_NIP17_PLAINTEXT` peer obey the same `16,384`-byte limit: `MessageRouter` refuses a longer one (`DROPPED`, shown as failed) and `NostrTransport` publishes nothing for it.
  - Attempting to send private media to a `STANDARD_NIP17_PLAINTEXT` peer is blocked cleanly so BitChat remote-media markers and keys are never leaked to external clients.
  - BitChat reactions are disabled in that chat (the message menu opens without the emoji bar, and `ChatViewModel.toggleReaction` refuses), since the other client would receive the encoded reaction as a text message.
- **NIP-17 self-copies (`rumor.pubkey == our account pubkey`):** another client on this account wrapped a copy of its own outgoing DM to us.
  - Never treated as a DM from a peer, and never records a mode for our own pubkey. Geohash self-copies are dropped.
  - Plain-text copies are stored as outgoing history (`Sent`, never unread, no receipts) in the conversation with the first `p`-tag recipient that is not us, with this device's peer ID as sender, so they stay outgoing after a nickname change. `bitchat1:` copies are dropped.
  - Records the recipient's account DM alias and, if the recipient has no mode and is not a BitChat favorite, `STANDARD_NIP17_PLAINTEXT`, so a reply from Android reaches them the way the other client did.
- **Outgoing self-copies:** every plain-text message to a `STANDARD_NIP17_PLAINTEXT` peer is sent with a copy of the same rumor gift-wrapped to our own account and published to our own inbox (the default relays our kind-`10050` list advertises), so other clients on this account show it as sent.
  - The rumor ID is recorded in `NostrPeerInteropStore` before publishing. When the relays echo that copy back to this device, it is ignored, because the message is already in the conversation; the record survives restarts and is kept for 72 hours, so the 48-hour history replay does not duplicate it either. Gift wraps are only ever backdated, so a copy cannot be replayed later than that.
  - BitChat-framed (`bitchat1:`) traffic gets no self-copy.
- **Distinct rumor IDs:** a rumor ID hashes only author, `created_at` (whole seconds), tags and text, so identical texts sent to the same peer within one second would collide and receivers would drop the repeat. `NostrTransport` remembers the last rumor second per hashed recipient and text (at most `64` entries, in memory) and moves a repeat to the next free second. No extra tags are added.

## 3. Account vs. Geohash Identity Isolation

- Geohash DMs use a self-describing, disjoint conversation key `nostr_geo_<geohash>_<64hex>` (`ContactIdentityResolver.geohashDmConversationId`), encoding both the lowercase base32 source geohash and the peer's full 64-hex Nostr pubkey. `GeohashConversationRegistry.get` and `GeohashConversationRegistry.pubkey` resolve `nostr_geo_<geohash>_<64hex>` directly without writing to SharedPreferences, and `ContactDirectory.canonicalConversationId` never merges geohash DMs into saved `contact_…` conversations.
- Unambiguous pre-upgrade legacy `nostr_<16hex>` geohash DM records in `GeohashConversationRegistry` (not explicitly owned as an account alias in `NostrPeerInteropStore`) canonicalize onto `nostr_geo_<geohash>_<64hex>`: `ConversationRepository` retires unverified short `nostr_<16hex>` aliases pointing to `contact_…` rows and re-keys legacy geohash SQLite history transactionally during initial snapshot load without leaving `nostr_<16hex>` in `conversation_aliases`, `ConversationListPreferences` loads before `retainStored` and persists re-keyed mute, pin, and draft preferences immediately while reporting its migrated raw legacy aliases (or `null` on preference load or migration-write failure, which defers `retainStored` while still restoring SQLite history), and `AppStateStore.initializeConversationPersistence` unions those migrated preference aliases into `GeohashConversationRegistry.retainStored` (which drops deleted or account-owned legacy records) while immediately retiring stale pre-upgrade `nostr_<16hex>` notifications and OS shortcuts for retained preference-only aliases without duplicating SQLite re-key cleanups. If `NostrPeerInteropStore` fails a recoverable ownership read or Keystore decryption at startup, legacy `nostr_<16hex>` migration, short-alias retirement, eager preference loading, `retainStored` pruning, and legacy-mapping removal on delete defer cleanly without blocking SQLite restore while legacy registry isolation and notification-only legacy mute suppression remain intact, and `persistLocked` reloads and merges `peer_interop.bin` before writing (aborting if reload still fails so unread aliases are never overwritten). Once migrated preferences persist, a subsequent cold start prunes unused legacy mappings that have no SQLite history; legacy entries for re-keyed or SQLite-backed threads are removed once deletion finalizes (preserving Undo). New incoming or user-initiated geohash DMs never write `nostr_<16hex>` into `GeohashConversationRegistry`.
- Ambiguous pre-upgrade `nostr_<16hex>` keys that are explicitly recorded as a 1:1 account DM alias in `NostrPeerInteropStore` stay on the account route and are never migrated onto `nostr_geo_…` or routed under a geohash identity; any new geohash DM from that peer opens cleanly under `nostr_geo_<geohash>_<64hex>`.
- A saved contact's account conversation is keyed by its `contact_…` ID. `AccountNostrConversations.pubkeyHex` reaches it through the contact's Nostr key whenever an account alias (`nostr_<16hex>` or collision-fallback `nostr_<64hex>`) was recorded for that exact 64-hex key, so a non-mutual favorite who sent an account DM gets the reply on the account route even if a pre-upgrade legacy `nostr_<16hex>` geohash thread exists.
- Account-mailbox DMs (`geohash.isEmpty()`) never write to `GeohashConversationRegistry`. Saved favorites resolve directly by full 64-hex pubkey (`FavoritesPersistenceService.findNoiseKey`) without a 16-hex prefix scan. Non-favorites default to `nostr_<16hex>` and fall back to sticky disjoint `nostr_<64hex>` whenever an unambiguous legacy `nostr_<16hex>` geohash entry or another account peer already claims that 16-hex prefix (so Friend Invite acceptances, plain NIP-17 DMs, bitchat account DMs, and self-copies are never dropped or locked out). External NIP-17 peers without a local Noise key or favorite entry are stored in `NostrPeerInteropStore` and routed via `NostrTransport.sendAccountDirectMessage` using the account identity.
- Geohash DMs (`geohash.isNotEmpty()`) accept both `LEGACY_V2` and `NIP44_V2` outer envelopes for `bitchat1:` payloads, drop non-`bitchat1:` plaintext, private-group, and unsupported control payloads, always reply with the derived per-geohash identity, **never** read from or write to `NostrPeerInteropStore`, omit long-lived Android `ShortcutManager` dynamic shortcuts so location geohashes are not persisted in system shortcut storage, and redact `nostr_geo_…` IDs from runtime logs.

## 4. Kind 10050 DM Relay Lists & Fan-Out

### Publishing Our Own Kind 10050 Event

`DmRelayListPublisher` mirrors iOS `DMRelayListPublisher`:

- Computes `SHA-256("<pubkeyHex>|<relay1,relay2,...>")` over validated public `wss://` default DM relays.
- Publishes via `NostrRelayManager.sendEventConfirmed` only when the account identity or relay list changes and at least one default DM relay is connected.
- Persists the digest **only** after a relay confirms NIP-01 `OK` and the account identity is still current (protecting against stale writes across panic wipes). If no relay confirms, nothing is persisted, and `DmRelayListRetry` tries again after 30 seconds, doubling the wait after each further failure up to 15 minutes (reset on success or by `NostrBackgroundRuntime.resetSubscriptions`). Each newly connected default relay also triggers an attempt; a list already confirmed or in flight is not sent again.
- **Stealth Mode hook:** Publishing is gated by `allowPublish` (`NostrBackgroundRuntime.allowDmRelayListPublish`, wired for Stealth Mode). When `allowPublish()` returns `false`, no kind-`10050` event is published or cached.

### Resolving Recipient Kind 10050 Relays & Fan-Out

- `NostrProtocol.normalizeRelayUrl` validates every relay URL via `PublicInternet.httpsUrl` (converting `wss://` to `https://`), rejecting non-`wss://` schemes, credentials, queries, fragments, localhost, `.local`, `.internal`, `.home.arpa`, `.onion`, and private/link-local/reserved IP addresses, deduplicating, and capping at `8` relays per peer.
- `DmRelayListResolver` performs a bounded, deduplicated one-shot subscription (`NostrFilter.dmRelayListsFor`) on default relays with a per-pubkey cooldown and short timeout, unsubscribing on the first verified kind-`10050` event newer than any already seen, or on timeout. A repeat of an already-seen version (same or older `created_at`) is ignored and keeps the lookup open, so a slower relay can still deliver the replacement list. Callers that arrive while a lookup is in flight join it, and every waiter is notified once with the stored relay list. Nobody is notified on timeout. At most `8` lookups run at once. Further ones wait, with their waiters, in a queue of at most `128` keys (oldest dropped first) and start as slots free up, so a group send to many members still reaches every advertised inbox.
- `NostrRelayManager.ensureDirectMessageRelays` and `sendEventToDirectMessageRelays` fan out outbound account DMs to `DEFAULT_RELAYS + verifiedPeerDmRelays` (at most `32` extra inbox relays are held at once; a newly requested inbox relay evicts the least recently used one, which is disconnected unless a geohash route or subscription still needs it; relays still owed queued events are kept until `64` are held, so a large group send drains first) strictly through the existing Tor-aware WebSocket client (`OkHttpProvider.webSocketClient()`), never bypassing Tor.
- Explicit `NIP44_V2` account sends through `NostrTransport` (messages and favorite notifications) and `NIP44_V2` automatic receipts (delivery ACKs and read receipts) to people we favorited or verified first go to the default relays plus the cached inbox relays, then ask the resolver to refresh the recipient's list, even when a cached list exists (the cooldown bounds the traffic). When the refresh finds inbox relays the send missed, `sendEventToInboxRelays` delivers the same events to those relays only. A first message to a peer that reads only its own inbox therefore still arrives, and once a peer moves to new inbox relays, later messages reach the new ones. Automatic delivery ACKs and read receipts to anyone else skip both cached inbox-relay fan-out and kind-`10050` refreshes and publish to the default relays only, preventing unsolicited strangers from triggering background connections to sender-chosen relays.
- Location-channel DMs are sent to and read from `NostrRelayManager.geohashDmRelays()`: the default relays plus `wss://offchain.pub`, a default of v2.2.0 that later versions dropped because it refuses Tor. Without it, those DMs would share only `relay.primal.net` with v2.2.0. Subscription IDs carry a keyed hash instead of the geohash, and the key changes on panic wipe.
- Private group deliveries (`NostrRelayManager.sendEventConfirmed`) go to the connected default relays plus the recipient's cached inbox relays. An inbox relay that is still connecting gets the event queued until it connects, because the group outbox stops retrying once a default relay accepts the event. For a `BITCHAT_NIP44_V2` member the inbox list is also refreshed, as for direct messages, and the event follows to newly advertised inbox relays.

## 5. Encrypted Persistence & Panic Wipe

- `NostrPeerInteropStore` persists account-level peer modes, account DM aliases, kind-`10050` relay hints, and the rumor IDs of standard NIP-17 messages this device sent in the last `72` hours (the 48-hour history replay plus margin; at most `4096`), encrypted at rest in `noBackupFilesDir/nostr_interop/peer_interop.bin` using AES-256-GCM via Android Keystore (`AndroidConversationStorageCipher("bitchat_nostr_interop_v1")`) with atomic file replacement.
- `initialize` returns at once and reads the sealed file on an I/O thread, keeping the Keystore decrypt off app startup's main thread. Every accessor, including `resetForPanic`, waits until that read has finished, so nothing observes a half-loaded store and no write can replace entries that were not yet read.
- During panic wipe (`ChatViewModel.performPanicClearAllData` and `GeohashViewModel.panicReset`):
  - `NostrPeerInteropStore.shared.resetForPanic()` clears in-memory state, destroys the Android Keystore alias, deletes the sealed file and any temporary file, and reports wipe confirmation into `wipeComplete`.
  - `DmRelayListPublisher.clear()` clears the confirmed digest and in-flight state.
  - `DmRelayListResolver.clear()` cancels active lookups and clears query history.
  - `NostrRelayManager.clearAllOnPanic()` drops all extra DM relays along with session relays.
