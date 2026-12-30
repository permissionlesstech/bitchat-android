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
6. After leaving or being removed, only an invite with a higher epoch counts while that
   departure remains recorded in the device's bounded 128-entry departure histories (see
   [Storage and wipe](#storage-and-wipe)).

If the receiver is not in the new roster, they have been removed, and the group and
its messages are deleted. The notice to a removed member contains a random key that
is used for nothing else.

### Group message

Outer fields: `0x01` group ID, `0x02` epoch, `0x03` nonce (12 bytes), `0x04`
ciphertext, and `0x05 = 0x01` on a Crew Mode pin without text (see
[Crew Mode](#crew-mode)). Encryption is ChaCha20-Poly1305 with `groupID ‖ epoch` as
additional data.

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
| `0x0A`–`0x0C` | Optional Crew Mode pin, check-in and their signature, see below |
| `0x0E` | Optional Walkie PTT v1 header, 16 bytes: `version(u8=1) ‖ flags(u8) ‖ burstID(8) ‖ sequence(u16 BE) ‖ durationMs(u32 BE)` (see [Voice and photos](#voice-and-photos)) |
| `0x0F` | Optional author's Ed25519 signature over the Walkie PTT v1 header, 64 bytes |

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

While a group remains unsolicited (someone else added us and we have not participated
yet), a device does not add its own or favorites' Nostr keys to the roster, send admin
state replies or key-request answers, recognize non-favorite Nostr senders from the
roster, or send outbound Nostr key requests. For an unsolicited group, Nostr messages
that cannot be opened yet are dropped instead of waiting for a key, and Nostr state
updates do not trigger new key requests. Key recovery does not start new Noise sessions
either, so BLE key recovery remains allowed only for already-connected admins.

### Invite link

An admin makes the link on the group's page. It introduces the inviter and names the group, and
**holds no key**: nobody can join or read anything with the link alone. It is
`https://bitchat.free/crew#…`, or `bitchat://crew?…` in QR codes. Readers also take the `https` link
with `?`. The parameters are percent-encoded; a `+` is a plus.

| Parameter | Content |
|---|---|
| `v` | `1` |
| `g` | Group ID, base64url like all bytes here |
| `gn` | Group name |
| `c` | Crew Mode, `0` or `1` |
| `n` | Inviter's nickname. Not signed |
| `k`, `s`, `p` | Inviter's Noise key, Ed25519 key and npub |
| `t` | Random, 8 bytes |
| `b` | BIP-340 signature with the key in `p` over the SHA-256 of the text below |
| `e` | Optional Ed25519 signature with the key in `s`, see below |

```text
b: "bitchat-crew-invite-v1" ‖ groupID ‖ SHA256(name) ‖ crewMode(1) ‖ Noise key ‖ Ed25519 key ‖ t
e: the SHA-256 of the same with "bitchat-crew-invite-ed25519-v1" in front and the x-only Nostr key after it
```

A link with a missing or wrong signature is no invite; only `e` may be missing.

1. Whoever opens the link sees the group and the inviter, and nothing happens before they accept.
2. Accepting makes the inviter a favorite, unless their keys contradict what is known, they are
   blocked, or we are in the group already. A contact without a known npub also needs `e`, from the
   key a Noise session has proven. Someone merely seen nearby needs only `e`. Android then sends them
   the signed `[FAVORITED]` message of a friend invite. Over Nostr it ends with `:name=` and the
   nickname in base64url, which iOS skips. **iOS accepts without telling the inviter**, who has to
   know the person by other means.
3. The inviter's app stores the Ed25519 key of a message that has both signatures. That key stays: a
   later invite or acceptance with another one is refused, unless a Noise session has proven it.
   *Add members* lists people who favorited us, but are not our favorites, under *Added you*. They
   chose their name themselves, so commands that take a name never pick them.
4. An admin adds them, and they get the group state like anyone else.

### Older iOS signatures

Message signature v1 and state signatures v1 and v2 cover fewer fields. With message
signature v1, any member could change another author's nickname, for example.
**Android never reads them.** A message without signature v2 or a state without
signature v3 is rejected.

Current iOS releases still reject payloads that lack a valid older signature, so
Android writes them. That code is in `IosLegacySignatures.kt` and can be deleted as
soon as iOS stops requiring them.

## Crew Mode

Members can share where they are and how they are, inside the encrypted group message
and therefore only with the group. It works offline over the mesh, like any group
message. Both clients offer it in every private group; the state's Crew Mode flag
(`0x0B`) is kept when Android changes a group, but nothing depends on it.

| Encrypted field | Content |
|---|---|
| `0x0A` | Pin, 15 bytes: `lat·10⁶ (int32) ‖ lon·10⁶ (int32) ‖ accuracy m (u16) ‖ heading° (u16, 0xFFFF none) ‖ battery % (u8, 0xFF none) ‖ lifetime s (u16)` |
| `0x0B` | Check-in, 2 bytes: `status ‖ battery % (0xFF none)`. Status `0` safe, `1` moving, `2` at meetup, `3` need help, `4` SOS |
| `0x0C` | The author's Ed25519 signature over the telemetry, 64 bytes |

All integers are big-endian. Coordinates are rounded half away from zero to whole
microdegrees and must lie within ±90° and ±180°. Heading is taken modulo 360, battery
is capped at 100 and the lifetime is at least 60 seconds (default 1800).

The telemetry signature covers the following, where the message ID has no length
prefix and each length is one byte, `0` for an absent field:

```text
"bitchat-crew-v1" ‖ groupID ‖ epoch ‖ messageID ‖ time ‖ len ‖ pin ‖ len ‖ check-in
```

It binds the pin and check-in to the author and to this one message, so another member
who holds the group key can neither move a pin nor copy it into another message. A
field of the wrong size is ignored; as on iOS, the last field of the right size counts.
If the signature is missing or invalid, both fields are dropped and the message text is
still shown.

- **Pin.** A pin alone has empty text and is not shown in the chat or notified; the
  envelope says so with `0x05` so that a receiver need not decrypt to decide. Relays
  and mesh devices do not cache `0x05` silent-telemetry packets in the 6-hour gossip
  store, so live pins neither outlive their short TTL nor evict group chat messages.
- **Live sharing.** Android shares a live location rather than single pins. The user
  turns sharing on per group for 1 hour (the default), 3 hours, 8 hours or until
  they stop. While a share lasts, the device asks for a location update every 30
  seconds and sends a pin with it, over the relays at most every 60 seconds. After 3 minutes
  within 30 meters (up to 100 for vague fixes) it does both every 60 seconds, and asks for
  positions from Wi-Fi and cell towers instead of GPS. Those are only used to tell whether the
  device is still there, and the pin keeps the last precise position. A short walk of up to
  about 100 meters can go unnoticed. The GPS is back at once when one shows that the device has
  moved on, when none of use (at most 100 meters vague) comes for 90 seconds, and while a radar
  that shows our position is open. This saves battery. The watch and phones without Play
  services do the same with the system's own providers. A pin carries a fix, or one confirmed
  like this, at most 90 seconds old. The
  first pin goes out as soon as there is a fix, waiting up to 30 seconds. Each pin
  lives 3 minutes, never longer than the share, but at least the 60 seconds receivers
  accept, so it disappears soon after sharing ends. If a share breaks off instead, the last
  place stays for a day, see [Finding crew members](CREW_FIND_MY.md). Sharing runs in the group runtime
  rather than the screen, so it goes on with the radar closed. With the app closed it
  relies on the foreground service, which holds the location service type only while a
  share runs or finding is on (Android 11 and older also need it to scan). The service runs for a share
  even when background BLE mesh is disabled or Bluetooth permission is denied, sending
  over the relays. Android asks for no background location permission. A
  share ends at its time, when the user stops, on leaving or removal from the group,
  on a panic wipe and when the app process ends.
- **Consent.** Sending needs the location permission, device location and the per-group
  *Share live location* switch; Crew Mode neither uses nor changes the app's location
  channels setting. The location is readable on the device in three cases: while at least
  one group shares; to center the radar on us, while a crew radar is shown and someone else
  in its group shares their location or was last seen somewhere; and for a single reading
  now and then while *Let my crew find me* or *Help others be found* is on. Sharing and
  finding are off by default. Centering the radar needs no switch on the phone. The
  watch has *Show me* for it instead, off by default and for every group. A position read for
  the radar is never sent. As soon as
  none of them holds (the last share ends, the radar closes, nobody else is on it any more, or
  the permission or device location goes away) and on a panic wipe, updates and a
  pending request are cancelled, a fix that arrives later is refused and the last fix is
  forgotten.
- **Check-in.** Its text is `<emoji> <status>`, plus ` · <battery>%` when a pin is
  attached, in English as on iOS, so clients without Crew Mode show it as a message.
  While sharing, it carries our latest fix (at most 2 minutes old) as a pin that, like
  a live one, does not outlive the share.
  *Need help* and *SOS* are confirmed before they are sent. If we do not share our
  location, the app then offers to; the message has already gone out.
  Incoming check-ins post a dedicated Crew Check-in notification that opens the group's
  Crew Radar; urgent check-ins (*Need help* and *SOS*) alert at maximum priority on the
  Crew Check-ins channel and are not silenced by soft conversation mute, nor by the open
  chat: only the group's radar on screen silences them. Routine ones are not shown while
  the chat is open or muted. Each member has one notification per group, about their
  latest check-in: a newer one replaces it, or takes it down when it is not shown itself,
  and one that arrives after a newer one does not count as a check-in.
- **Delivery.** Anything with coordinates is sent once and is never written to the
  outbox or retried: a late location is wrong, and a stored one outlives its purpose.
  Live pins go out on the mesh every time and to each member's relay at most every 30
  seconds per group, which keeps relay traffic within limits. A check-in with a pin goes
  to both at once. A check-in without a pin is queued like any message.
- **Radar.** The sheet shows anyone who sent *SOS* or *Need help* first, then our own
  sharing: a card with the switch and the duration while off, and one row with the
  time left and the switch while on. The radar follows, centered on our own last pin, or,
  while we do not share, on our position read on the device as soon as someone else
  shares or was last seen somewhere.
  Both need precise location: Android refreshes an approximate one every few minutes at
  best, so the sheet asks for precise access first. Without a position of ours it still shows the crew around one
  another, centered on whoever asked for help (an *SOS* before *Need help*, then the
  latest), else on a lone located member, else on the middle of the located members; it
  says what it is centered on, gives distances from that center, and shows no
  directions to members until we have a position. On phones with a compass the radar
  turns so that the direction the phone points is up, corrected from magnetic to true
  north on the device; the user can turn the compass off to keep north up instead. The
  heading is read only while the radar is shown and is never sent. The turning beam, and
  the ping it sets off on each member it passes, are decoration: they do not mean that
  anything was sent or received, and rest while the system's animations are off. Below the
  radar, one list holds our own status, the buttons that change it and the crew.
- **Finding members.** A member who lets the crew find them sends small encrypted beacons
  over the mesh, also without a connection or a location. Whoever hears one can add where
  they are: members at once, and the phones of others through Nostr if their owners agreed
  to help. The radar then shows where the member was last seen, as a hollow mark with its
  age. See [Finding crew members](CREW_FIND_MY.md).
- **Radar store.** Receivers keep the latest pin and check-in of each member in memory only,
  by group and fingerprint. A newer one replaces an older one, and a pin and a
  check-in merge. A pin expires after its lifetime, a check-in after 30 minutes. They
  are cleared when a member leaves the roster, when we leave or are removed, and on a
  panic wipe. Whether and until when this device shares is in memory only as well, so
  sharing is off after a restart. Where members were last seen is kept in an encrypted file
  for at most 24 hours.
- Distance and direction on the radar are computed offline (haversine, initial bearing). No map is loaded.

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

## Voice and photos

- **Live.** A hold on the composer's microphone or in the
  [walkie-talkie](WALKIE_TALKIE.md) streams to each member in range over their own Noise
  session. Packets name the group, and both ends check membership against their own copy
  of it ([Live voice v1](LIVE_VOICE_V1.md#private-group)). Opening a group or preparing
  live voice starts sessions with the members in range, except in an unsolicited group,
  where new session requests wait until the user participates.
- **Voice note.** The finished recording is encrypted, uploaded to a public server and
  announced to the group in an ordinary group message that holds the key
  ([Remote media v1](REMOTE_MEDIA_V1.md)). It therefore needs internet, also when members
  are nearby. Without it, a note that was streamed live counts as sent and any other fails.
- **Photo.** Sent the same way as a voice note, and always needs internet. iOS shows photos it
  receives in a group, but does not offer to send them there.
- **Walkie PTT v1 over the internet (`0x0E`–`0x0F`).** When a private-group walkie-talkie
  hold is uploaded via Blossom, the announcing `GROUP_MESSAGE` may carry two optional
  encrypted fields:
  - `0x0E`: 16-byte big-endian header
    `version(u8=1) ‖ flags(u8) ‖ burstID(8) ‖ sequence(u16 BE) ‖ durationMs(u32 BE)`.
    `version` is `1`. In `flags`, bit 0 (`0x01`) requests walkie-talkie autoplay
    (`FLAG_AUTOPLAY_PTT`) and bit 1 (`0x02`) marks a finalized recording
    (`FLAG_IS_FINAL`); bits 2–7 are reserved and must be `0`. `burstID` matches the 8-byte
    burst ID used in the file name `voice_<16-hex>.m4a` and any companion BLE live stream.
    `sequence` is `0` for a single finalized clip, and `durationMs` is the encoded audio
    duration in milliseconds.
  - `0x0F`: 64-byte Ed25519 signature by the message author over:

    ```text
    "bitchat-walkie-v1" ‖ groupID(16) ‖ epoch(4) ‖ u32be(len(messageID)) ‖ messageID
      ‖ timestampMs(8) ‖ u8(16) ‖ pttHeader
    ```

    This binds the Walkie PTT header to the author, group, epoch and message ID so another
    holder of the group key cannot forge or move walkie metadata onto another message.
  - **Fail-closed verification.** As with Crew Mode telemetry, the last field of the right
    size counts (`0x0E` = 16 bytes, `0x0F` = 64 bytes). If `0x0E` is malformed, uses an
    unknown version or any reserved flag bit, lacks a valid `0x0F` signature by the author,
    or carries a `burstID` that conflicts with a `voice_<burstID>.m4a` media reference
    filename, receivers drop only the Walkie PTT metadata and keep the ordinary voice note
    intact (without falling back to filename autoplay heuristics).
  - **Backward compatibility.** iOS and older Android clients skip unknown inner TLV fields
    and still receive and play the ordinary voice note. Android walkie-talkie receivers also
    recognize fresh `voice_<16-hex>.m4a` group notes without `0x0E`/`0x0F`, so older senders
    continue to work (note that because `0x0D` Signature v2 does not cover optional TLV
    presence, legacy filename fallback remains reachable only when a group key holder omits
    `0x0E`/`0x0F`).
  - **Privacy.** `0x0E` and `0x0F` live inside the ChaCha20-Poly1305 group message
    ciphertext, sent over Nostr inside one NIP-17 gift wrap per member. The audio file itself
    is encrypted with a fresh random per-file AES-256-GCM key and uploaded to Blossom using
    an ephemeral per-upload authorization key (kind `24242`), so neither relays nor Blossom
    servers learn group membership, sender identity or audio content.
- **Receiving.** A member who heard the complete note live sees one message, not two, and
  never hears a second playback from the internet copy (an incomplete BLE stream recovers
  by downloading and playing the full Blossom clip, see
  [Live voice v1](LIVE_VOICE_V1.md#finalized-notes-in-groups)). Autoplayed internet clips
  are capped at 65 seconds of decoded audio.
  In chat, any other file loads without a tap only from members who are favorites or verified,
  because a download shows the server this device's address (or Tor circuit). Being in a
  group together is not enough, which is stricter than iOS. Actively opening the
  [walkie-talkie](WALKIE_TALKIE.md) tuned to a group counts as explicit session consent to
  auto-download and play fresh incoming walkie clips (at most 45 seconds old when announced,
  and downloaded within 60 seconds) from members of
  that group—except in unsolicited groups (groups others added us to and we have not written
  in), where non-favorite/unverified members cannot trigger automatic downloads.
- **Leaving.** Someone removed during a hold hears no more of it. A recording or photo for a
  group we have left meanwhile is deleted and sent to nobody.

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

Departed groups are tracked in two independent 128-entry maps inside the sealed `groups`
file. Explicit leaves go into the protected map. Remote removals also go there if the
group is not marked unsolicited or its active record carries protection from a previous
departure. Other remote removals go into the separate map and cannot evict protected
entries. Each map drops its oldest entry when it exceeds 128 entries. When we rejoin
a group, its active record inherits any protection from the stored departure and the
group is removed from both maps. Records saved before this flag existed default to
protected on upgrade.

A panic wipe destroys the Keystore key and both files, also if they could never be
opened, and discards all queued work. Android has no Stealth mode yet.

## Wear OS

The watch takes part in groups with the same engine as the phone (`GroupEngine` in `:core:mesh`,
connected by `WearGroupRuntime`). It is a member with an identity of its own, so it is invited like
any other person.

- **Bluetooth only.** The watch has no internet permission. It reaches the members on the mesh; the
  outbox keeps text for those who come into range within 24 hours.
- **Joining.** The watch joins the groups it is added to, shows their chat and members, and can leave.
  Creating a group and changing its members need a phone.
- **Voice** is live only, because the voice note that a phone sends along travels over the internet.
  A recording that nobody was there to hear is deleted, and the chat says so. The walkie-talkie does
  not go on air for a group with no one in range.
- **Photos and voice notes** from others show as a line that says to open them on the phone.
- **Crew Mode** is complete: the radar around the watch's own position or, without one, around the
  others, turning with the watch's compass; sharing the live location; all check-ins and SOS. The
  location comes from the watch's system (fused, GPS or network) and needs no Play services. It is
  asked for only when someone turns on their own position or shares it. While it is shared, the mesh
  service runs with the `location` type, and its notification says so and has a button to stop. Quitting
  the app ends sharing too. The watch sends beacons to be found like a phone does and learns from
  those it hears, but leaves helping others and looking up reports to phones.
- **Notifications.** A check-in opens the radar. Need help and SOS break through the open chat too.

## Not supported on Android

- Ultra-wideband ranging and Stealth mode, which on iOS turns Crew Mode pins off.
- Files other than photos and voice notes in groups.

Capability bit 3 in the announcement (see `ANNOUNCEMENT_GOSSIP.md`) says that a device
supports groups. Invites are offered only to people with that bit, and to people whose invite or
acceptance was signed with their Ed25519 key: every version that does so supports groups.

## Tests

- `GroupInviteTest`: invite links made by iOS, every form of the link, and that changing or leaving out
  anything signed makes it invalid.
- `GroupProtocolTest`: payloads produced by iOS, digests of Android payloads that iOS
  verified, forged and malformed input.
- `GroupCoordinatorTest`: several simulated phones with mesh links and relays.
- `GroupStoreTest`: storage, limits and wipe.
- `GroupVoiceTest` and `GroupLiveVoiceTest`: who may speak into a group and who hears it,
  that other frames are dropped, and that a finalized note replaces its live row.
- `WalkiePttProtocolTest`: Walkie PTT v1 (`0x0E`/`0x0F`) encoding, author signature binding,
  fail-closed stripping of malformed/unknown-version/reserved-flag/mismatched-burstID metadata,
  and inbox delivery gating for tuned vs unsolicited groups.
- `InternetWalkiePlaybackTest`: tuned internet walkie playback, speaker routing, BLE/internet
  deduplication races (BLE-first absorption, internet-first late-BLE suppression, in-flight
  races, and incomplete-BLE recovery), and cleanup on retune or group departure.
- `CrewModeProtocolTest`: Crew Mode wire format, pins and check-ins sealed by iOS,
  and stripped, forged, moved and malformed telemetry.
- `CrewRadarStoreTest` and `CrewModeDeliveryTest`: expiry, merging, clearing, and
  that nothing with coordinates is queued.
- `CrewPinLocatorTest`: the first fix, its age limit and timeout, regular updates, and
  revocation when sharing stops.
- `CrewLocationConsentTest`: when the radar may read our position, and that it is
  forgotten when the radar closes, nobody else is on it any more or access is
  cut, and after a panic wipe.
- `CrewRadarCenterTest`: what the radar is centered on with and without our position.
- `CrewPinSharerTest`: a pin every 30 seconds, relays and staying put every 60, when the GPS rests
  and when it is back, share durations and
  their end, pin lifetimes, and what the user is told without a fix or permission.
- `CrewFindProtocolTest`: keys, beacons and reports against vectors of a separate
  implementation, and that nothing in them can be changed.
- `CrewFinderTest`, `CrewLastSeenTest` and `MeshCrewBeaconsTest`: beacons without a location,
  who may learn from them, forgetting, expiry, and what is relayed.
- `CrewFindHelperTest`: that nothing is reported without consent, limits, and waiting for the internet.
- `CrewHeadingTest`: compass smoothing across north and turning the radar.
- `CrewRadarLayoutTest`: member names and ring distances keep clear of markers, the
  center, compass letters and each other.
- `CrewRadarSweepTest`: the beam pings each member once per turn, also while the compass
  turns the radar.
