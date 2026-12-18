# Private groups

Private groups are end-to-end encrypted chats for up to 64 people. They work over
the mesh and over Nostr, and Android and iOS members can share a group. This
document is the contract between the two. The code is in
`app/src/main/java/com/bitchat/android/groups/`.

## Model

- A group has a random 16-byte ID, a name, a roster, a founder, a list of admins,
  a 32-byte key and an epoch.
- The **founder** is pinned for the life of the group. A state that names another
  founder, or the same founder with another signing key, is rejected no matter who
  signed it.
- **Admins** can invite, remove, promote and demote. The founder is always an
  admin and can be neither removed nor demoted.
- Every change to the roster or the admins raises the epoch by one and creates a
  new random key. People who are removed cannot read later messages. People who
  are added cannot read earlier ones.
- If two admins change the group at the same time, two keys exist for one epoch.
  Every member keeps the key with the smaller value, compared as unsigned bytes.

Members are identified by the SHA-256 fingerprint of their Noise static key.

## Packets

All values use `type(1) ‖ length(2, big endian) ‖ value`. Integers are big endian.

| Payload | Over the mesh | Over Nostr |
|---|---|---|
| Group state | Noise payload `GROUP_INVITE` (`0x06`) or `GROUP_KEY_UPDATE` (`0x07`) | The same Noise payload, in clear, in a `NOISE_ENCRYPTED` packet inside a gift wrap |
| Key request | Noise payload `GROUP_KEY_UPDATE` | As above |
| Group message | Broadcast packet `GROUP_MESSAGE` (`0x25`), relayed by everyone | A `GROUP_MESSAGE` packet inside one gift wrap per member |

Over Nostr the packet travels as `bitchat1:` followed by unpadded base64url, like
direct messages. Group traffic is accepted only for the account identity, never
for a geohash identity.

### Group state

| Field | Content |
|---|---|
| `0x01` | Group ID |
| `0x02` | Name, UTF-8 |
| `0x03` | Group key |
| `0x04` | Epoch, 4 bytes |
| `0x05` | Roster: `count ‖ (fingerprint(32) ‖ Ed25519 key(32) ‖ length(1) ‖ nickname)*` |
| `0x06` | Founder's fingerprint |
| `0x07` | Older iOS signature, see below |
| `0x08` | Nostr routes: `count ‖ (fingerprint(32) ‖ x-only key(32))*` in roster order. Omitted if empty |
| `0x09` | Admins: `count ‖ fingerprint(32)*` |
| `0x0A` | Signer's fingerprint |
| `0x0B` | Crew Mode, `0` or `1` |
| `0x0C` | Signature v3 |

Fields `0x09` to `0x0B` are present only if the signer is not the founder, if there
are other admins, or if Crew Mode is on. Otherwise the founder is the only admin
and the signer.

Signature v3 is the signer's Ed25519 signature over:

```text
"bitchat-group-v3" ‖ groupID ‖ epoch ‖ SHA256(key) ‖ SHA256(roster) ‖ SHA256(name)
  ‖ SHA256(founder hex) ‖ SHA256(sorted admin hex joined by ",") ‖ SHA256(signer hex)
  ‖ crewMode(1) ‖ SHA256(routes, or nothing)
```

A receiver accepts a state only if all of this holds:

1. It decodes, and no known field is repeated.
2. The signer is the person who sent it, as proven by the Noise session or by the
   seal of the gift wrap.
3. The signer is an admin. For a known group, they must be an admin **of the stored
   roster** and use the signing key stored there. A state cannot give its own
   author any rights.
4. The founder is unchanged.
5. The epoch is not older than the stored one and not more than 1,024 ahead.
6. After leaving or being removed, only an invite with a higher epoch counts.

If the receiver is not in the new roster, they have been removed, and the group and
its messages are deleted. The notice to a removed member contains a random key that
is used for nothing else.

### Group message

Outer fields: `0x01` group ID, `0x02` epoch, `0x03` nonce (12 bytes), `0x04`
ciphertext. Encryption is ChaCha20-Poly1305 with `groupID ‖ epoch` as additional
data.

| Encrypted field | Content |
|---|---|
| `0x01` | Message ID, at most 128 bytes without control characters |
| `0x02` | Author's Ed25519 key |
| `0x03` | Author's nickname |
| `0x04` | Time in milliseconds, 8 bytes |
| `0x05` | Text |
| `0x06` | Older iOS signature, see below |
| `0x0D` | Signature v2 |
| `0x07`–`0x09` | Optional proof of the author's Nostr key |
| `0x0A`–`0x0C` | iOS Crew Mode. Android ignores them |

Signature v2 is the author's Ed25519 signature over the following, where `len` is
4 bytes:

```text
"bitchat-group-msg-v2" ‖ groupID ‖ epoch ‖ len ‖ messageID ‖ len ‖ nickname
  ‖ time ‖ len ‖ text
```

Everyone in a group holds the group key, so encryption alone does not show who wrote
a message. A message is shown only if its signature is valid and its key is in the
roster. Messages dated more than two minutes ahead are dropped.

Emoji reactions are group messages in the format of
[MESSAGE_REACTIONS.md](MESSAGE_REACTIONS.md), as on iOS, and name their target by its
message ID. Each member's reactions count on their own. A reaction notifies as
"reacted 👍"; taking one back does not notify.

The Nostr proof has two signatures over
`"bitchat-group-nostr-bind-v1" ‖ Ed25519 key ‖ Nostr key`: Ed25519 over the bytes
(`0x08`) and BIP-340 over their SHA-256 (`0x09`). An invalid proof is ignored and
does not affect the message.

### Key request

A member who receives a message for an epoch or key they do not have asks the admins
for the current state, at most every 10 seconds for each admin. While the message
waits, they ask again after 10 and 30 seconds, since the answer can be lost too. The
payload is
`"BCKS1\0"` followed by `0x01` group ID, `0x02` own epoch, `0x03` observed epoch,
`0x04` own fingerprint, `0x05` time and `0x06` an Ed25519 signature over
`"bitchat-group-keysync-v1"` and those five values. The message waits up to 60
seconds for the answer.

An admin answers each request that is newer than the last one they answered from that
person, with at most six answers a minute for each person. Someone removed since the
admin's app started gets their removal notice as the answer.

### Older iOS signatures

Message signature v1 and state signatures v1 and v2 cover fewer fields. With message
signature v1, any member could change another author's nickname, for example.
**Android never reads them.** A message without signature v2 or a state without
signature v3 is rejected.

Current iOS releases still reject payloads that lack a valid older signature, so
Android writes them. That code is in `IosLegacySignatures.kt` and can be deleted as
soon as iOS stops requiring them.

## Delivery

- A state stays pending for each member until it was sent over a Noise session or a
  relay confirmed it with a NIP-01 `OK`. Pending states survive a restart. Relay
  attempts back off from 15 seconds to 5 minutes and stop after eight, until the next
  connection.
- Nothing confirms delivery over the mesh. A link can drop while a payload is on its
  way, and a session can be replaced while a payload is being read. The member who
  then sees a message they cannot open knows that something is missing, so recovery
  rests on their key requests (see above). Removed people learn it the same way, the
  next time someone writes in the group.
- As a shortcut, when a member comes back into range or a new session comes up, admins
  send them the current state again over the mesh, at most every 10 seconds, and every
  sender repeats queued messages from the last 10 minutes that the member may have
  missed. A message reaches the whole mesh, so it is repeated at most every 10 seconds
  however many members return. Older ones are left to gossip sync.
- A message goes out on the mesh at once and to each member with a known Nostr key.
  If no member is nearby and no relay accepted it, it waits in an encrypted outbox for
  up to 24 hours and is then marked as not delivered.
- Members' Nostr keys come from favorites first, then from proofs in messages, then
  from the roster.
- Devices keep the latest 200 group messages from the mesh, at most 4 MiB and at most
  6 hours old, for members who come back into range. This includes devices outside the
  group, which cannot read them.
- The outer packet is unsigned, so, as on iOS, a device stores, relays or opens a group
  message only if it is a broadcast, dated at most 2 minutes ahead and 6 hours back, and
  carries a well-formed envelope with more than 16 bytes of ciphertext.

## Limits

| What | Limit |
|---|---|
| Members | 64 |
| Groups on a device | 64 |
| Groups others added us to and we have not written in | 8, and 2 for each founder |
| Name | 40 characters and 160 bytes |
| Message text | 60,000 characters |
| Outbox | 100 messages per group, 400 in total, 4 MiB |
| Messages waiting for a key | 32 for each group, 32 for unknown groups, 4 MiB in total |

## Storage and wipe

Groups, keys, pending deliveries and the outbox are in two files in
`noBackupFilesDir`. Both are sealed with one AES-GCM key in the Android Keystore.
Nothing about a group is written in clear, and backups do not include it. If the key
store is unavailable, nothing is overwritten and opening is retried. Messages that
were received are stored with the other private conversations.

A panic wipe destroys the Keystore key and both files, also if they could never be
opened, and discards all queued work. Android has no Stealth mode yet.

## Not supported on Android

- **Crew Mode.** Android keeps the flag when it changes a group. Check-ins appear as
  ordinary text. Location updates are not shown.
- Photos, files, voice notes and live voice in groups.
- Wear OS does not take part in groups and does not advertise them. Watches still
  relay group messages.

Capability bit 3 in the announcement (see `ANNOUNCEMENT_GOSSIP.md`) says that a device
supports groups. Invites are offered only to people with that bit.

## Tests

- `GroupProtocolTest`: payloads produced by iOS, digests of Android payloads that iOS
  verified, forged and malformed input.
- `GroupCoordinatorTest`: several simulated phones with mesh links and relays.
- `GroupStoreTest`: storage, limits and wipe.
