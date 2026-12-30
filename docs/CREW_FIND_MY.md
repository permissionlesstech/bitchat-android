# Finding crew members ("Find My")

How a crew finds a member who shares nothing right now: their phone is offline, their watch has no
GPS, or their location is lost. This document is the whole protocol, so that other clients can be
built to work with it. "Crew" is a [private group](PRIVATE_GROUPS.md).

**Status:** version 1, a prototype on Android and Wear OS. iOS does not have it yet. iOS devices that
do not know the packet type ignore the packets.

## Overview

| Device | Role | Needs |
| --- | --- | --- |
| **A**, a member who is lost | Sends a beacon over the mesh every minute | Bluetooth. No location, no internet |
| **B**, any phone nearby | Hears the beacon, adds where it is itself, and leaves both on Nostr relays | Its owner agreed to help. Internet now or within a day |
| **C**, a member elsewhere | Looks for reports about the crew and shows A as "last seen" on the radar | Internet |

```
A ── CREW_BEACON (mesh, at most 2 relays) ──▶ B ── kind 1059 event ──▶ relays ──▶ C
└──────────── CREW_BEACON ────────────▶ any member nearby, without B or a relay
```

- B cannot tell who A is, which crew A is in, or what the beacon says. It cannot read its own report
  again either.
- The relays cannot tell who A, B or C are, or read where anyone is. They may guess that an event is
  such a report, see [below](#what-it-protects-and-what-it-does-not).
- Only the crew can read a beacon, and only A can have made it.
- If A knows its location, it is inside the beacon. If not, B's is used. If B does not know its own
  either, the crew still learns that A was heard, and when.

All integers are big-endian. `‖` joins bytes. HMAC is HMAC-SHA256. Labels are ASCII without a
terminator.

## Keys

Keys change every hour. `hour = floor(unix milliseconds / 3 600 000)`. `groupKey` is the 32-byte group
key, `groupID` the 16-byte group ID, and `epoch` the epoch of that key.

```
root       = HMAC(key: "bitchat-crew-find-v1", data: groupKey)
context    = groupID(16) ‖ epoch(u32) ‖ hour(u32)
sealKey    = HMAC(root, "seal" ‖ context ‖ 0x01)
privateKey = HMAC(root, "report" ‖ context ‖ counter(1) ‖ 0x01)
publicKey  = the x-only (BIP-340) secp256k1 public key of privateKey, 32 bytes
```

`counter` is the first value from 0 that gives a valid secp256k1 private key. That is 0 in practice.

This is HKDF-SHA256 with the salt `bitchat-crew-find-v1`, one output block and the info strings above.
Every member derives the same keys. To anyone else, `publicKey` is random, and those of two hours
cannot be linked.

### Keys that were replaced

A member who was away while the group key changed still sends beacons under the old one. So a client
keeps the group keys it replaces, with their epochs, **for beacons and reports only**: at most 4, each
for 7 days. It must not use them for messages.

Beacons are always sent under the current key. A member must be in the *current* roster to be
accepted, whatever key they used.

## Beacon packet

| Field | Value |
| --- | --- |
| Type | `CREW_BEACON` = `0x2E` |
| Version | 1 |
| Sender ID | 8 random bytes, new for each crew and each hour, and when a device that sent without a position has one. Never the peer ID |
| Recipient, signature, route | None |
| TTL | 2 |
| Timestamp | When it was sent |
| Payload | Exactly 157 bytes |

Payload:

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 1 | Version, `0x01` |
| 1 | 32 | `publicKey` of the hour |
| 33 | 12 | Nonce, random |
| 45 | 112 | ChaCha20-Poly1305 (RFC 8439) of the 96 bytes below, with its 16-byte tag |

The key is `sealKey`; the associated data is the first 33 bytes of the payload.

Sealed content:

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 1 | Flags. Bit 0: has a position. Others: 0 when sending, ignored when reading |
| 1 | 8 | Member ID: the first 8 bytes of the member's fingerprint |
| 9 | 8 | `sentAt`, unix milliseconds |
| 17 | 1 | Battery in percent, `0xFF` if not known |
| 18 | 2 | `keep`: for how many minutes the crew may keep this, at most 1440. `0`: forget everything so far |
| 20 | 4 | Latitude in microdegrees, signed |
| 24 | 4 | Longitude in microdegrees, signed |
| 28 | 2 | Accuracy in meters |
| 30 | 2 | Age of the position in seconds at `sentAt` |
| 32 | 64 | Ed25519 signature |

Without a position, bytes 20 to 31 are zero. The size is the same, so nobody can tell from outside
whether a device knows where it is.

The signature is made with the member's announced Ed25519 key over

```
"bitchat-crew-beacon-v1" ‖ groupID(16) ‖ epoch(u32) ‖ publicKey(32) ‖ the first 32 sealed bytes
```

`sentAt` must lie in the hour of the keys.

## Sending beacons

A device sends beacons for a crew in two cases:

1. **The member lets that crew find them.** Off by default, kept until turned off. Every 60 seconds,
   `keep` = 1440.
2. **The member shares their live location** with the crew, whether or not its pins get out. Every
   60 seconds until the share ends, `keep` = 1440. If it breaks off, for example because the battery
   dies, the crew still has the last place.

Beacons and queued self-reports are skipped while any other member of the crew is blocked, the crew has no other members, or the group epoch has changed. Stopping sharing or turning off finding while blocked discards older queued self-reports and queues one position-free forget report to send once eligible.

Neither needs a location. If the device has one that is at most 15 minutes old, it goes into the
beacon. When the location is switched off or no longer permitted, it forgets the position at once and
sends beacons without one. It reads its location for this at most every 5 minutes, or every 2 minutes
while it shares, unless the share has just read it. The beacon that is due then waits up to 10 seconds for it. If the position takes
longer, another beacon follows as soon as it is there.

**When someone comes near**, the device does not wait for the next minute, since they may only pass by.
As soon as a new link can carry packets, it sends a beacon with the position it knows, without reading
the location for it. Between this beacon and the one before are at least 10 seconds, and one beacon
serves everyone who connected meanwhile. The regular ones go on every 60 seconds.

The first beacon with a position after one without gets a **new sender ID**. Otherwise a helper that
just reported this device would skip it. While the member shares, a position older than 2 minutes counts
as none here and below, or the crew would be left with where they were before the share.

While it shares, a device with internet of its own also **reports itself** at most every 5 minutes, and
once more when it first has a position: it leaves the beacon with the relays as a
[report](#reports) with `hops` = 0 and no position, since the beacon has its own. Members who are away
find it there later. In the first case it does not, and leaves reporting to phones nearby.

When the member turns the first off, or stops the share or its time is up, and the other case does not
hold either, the device sends one beacon with `keep` = 0. It reports that one itself as well, once it
has internet, so that it reaches members everywhere. This beacon goes out under a **new sender ID**, so
that helpers do not take it for one they just reported. That ID is used only once: if the member wants
to be found again, the next beacon has another new one.

A watch does exactly the same. The current watch app cannot upload or look up reports, but it learns
from the beacons it hears.

## Receiving and relaying

Every device checks a packet before it uses or relays it:

- broadcast, TTL at most 2, payload exactly 157 bytes, version `0x01`;
- timestamp at most 5 minutes old and at most 2 minutes ahead;
- at least 5 seconds since the last beacon of this sender ID;
- at most 120 beacons in any minute altogether.

What fails is dropped and not relayed. The relay rules are otherwise those of any broadcast. The number
of devices that passed it on is `hops = 2 - TTL`.

A beacon is not part of gossip sync, and it is no sign that a peer with that sender ID exists.

## Reports

A phone whose owner agreed to help turns a beacon into a report, 178 bytes:

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 1 | Version, `0x01` |
| 1 | 1 | Flags. Bit 0: has a position |
| 2 | 8 | `heardAt`, unix milliseconds |
| 10 | 4 | Latitude of the helper in microdegrees, signed |
| 14 | 4 | Longitude |
| 18 | 2 | Accuracy in meters |
| 20 | 1 | `hops` |
| 21 | 157 | The beacon payload, unchanged |

Without a position, bytes 10 to 19 are zero.

The report is encoded as standard Base64 with padding and encrypted with NIP-44 version 2, from a
**new key pair for every event** to the `publicKey` in the beacon. The event:

```json
{
  "kind": 1059,
  "pubkey": "<the one-time key>",
  "created_at": "<now, in seconds>",
  "tags": [["p", "<publicKey of the beacon, hex>"], ["expiration", "<(hour of heardAt + 25) * 3600>"]],
  "content": "<NIP-44 payload>"
}
```

It is signed with the one-time key and sent to the default relays, currently:

- `wss://relay.primal.net`
- `wss://relay.ditto.pub`
- `wss://nostr.bitcoiner.social`
- `wss://nostr.data.haus`

Clients must use the same relays to find each other's reports. Kind 1059 makes a report look like any
gift wrap. It is not one: there is no seal or rumor inside, and other clients cannot open it.

A helper:

- helps only after its owner agreed, which is **off by default**, because it uploads its location;
- reports each sender ID at most every 5 minutes, each `publicKey` at most 60 times an hour, and at
  most 240 beacons an hour altogether;
- uses its own position if it is at most 2 minutes old, and reports without one otherwise;
- encrypts at once. While offline it keeps at most 200 encrypted reports, each for a day.

## Looking for reports

While the radar of a crew is open, and only then, a member asks the default relays for

```json
{"kinds": [1059], "#p": ["<publicKey>", "..."], "limit": 500}
```

with the public keys of the last 24 hours, this hour and the next one, for the current group key and
every kept one. It asks again when the hour changes.

A relay answers with its newest events only, often fewer than asked for. In a busy crew these may all
be about members who are not lost. So the member asks each relay again with `until` set to the oldest
`created_at` it sent, until nothing older comes, and at most 40 times. The second named by `until`
comes again, so events are told apart by their ID.

An answer counts only if all of this holds:

1. The event has exactly one `p` tag, and it is a key that was asked for.
2. NIP-44 opens it with the `privateKey` of that hour, and the report is well-formed.
3. The beacon in it names the same `publicKey`.
4. The beacon opens with that hour's `sealKey`, and `sentAt` lies in that hour.
5. The member ID belongs to a current member, and the signature is theirs.
6. `heardAt - sentAt` is between -2 and +5 minutes, and `sentAt` is at most 2 minutes ahead of now.
7. The member is neither ourselves nor blocked, and has not asked to be forgotten at or after `sentAt`.

A beacon heard directly goes through 4 to 7 with the keys of the last, this and the next hour. The
receiver's own position, if at most 2 minutes old, takes the place of the helper's.

## Where someone was last seen

A beacon and its report can hold two places:

- **Their own**, from the beacon, at `sentAt` minus the age of the position.
- **Nearby**, from the report, at `sentAt`. The member may be further away than the helper's accuracy
  says, so 100 m × (`hops` + 1) is added to it, with `hops` counted up to 4.

Of any two places the later one counts. If they are at most 90 seconds apart, the more accurate one
does.

What is learned is kept until `sentAt + keep`. `keep` = 0 removes everything about the member up to
`sentAt`, and is itself remembered for a day, so that a late report does not bring it back.

When the last live pin of a member expires, it counts as their own place, as long as a beacon of theirs
still allows to keep one and they have not asked to be forgotten since that pin. Without beacons, as
from apps that do not send any, a pin disappears for good.

A live pin always comes first. Without one, the radar shows the last place as a hollow mark with its
age, never as live. Android and Wear OS keep the last places in an encrypted file, so that they are
still there after a restart. Leaving the crew or a panic wipe deletes them.

## What it protects, and what it does not

- **A stranger with a radio** can follow a device for up to an hour by its sender ID and `publicKey`.
  Both change together on the hour. The Bluetooth address and other packets of the app may link a
  device for longer.
- **A helper** learns that some crew has a member nearby, and nothing else.
- **A helper can lie** about its position, and someone can carry a beacon elsewhere within 5 minutes and
  report it from there. Only the member's own position is signed. Clients should not present a nearby
  place as certain.
- **Relays** see the helper's IP address when it reports, and that of a member who looks. They can
  tell that whoever asks for these keys belongs together. Tor hides the addresses, not that. A report
  looks like a gift wrap at a glance only: its `expiration` tag, its true `created_at` and its size,
  which is always the same, give it away to a relay that knows this format.
- **Members** can read all beacons of their crew, and can make the hourly private keys. They cannot
  forge a beacon of someone else.
- **A removed member** knows the old keys. They can still read the beacons of a member who has not
  received the new key yet.
- **Flooding:** anyone can send beacons that no crew can open. The rate limits bound what this costs,
  but someone near can use them up and so keep real beacons out while they stay.
- **A crowd of helpers.** Every helper near a device reports it, up to 288 times a day, and nobody knows
  of the others. A member who looks reads at most 40 pages of each relay, which is 20,000 reports where
  a relay sends 500 at once. With roughly 70 helpers around the same crew all day, the oldest reports are
  out of reach. The newest are still found. Helpers cannot simply report less in a crowd, because they do
  not know how many of the devices nearby help as well.
- **A share that broke off cannot be told from a dead phone.** An app that is closed by force or crashes
  asks nobody to forget. Turning a share or "Let my crew find me" on and off again does.
- **No stalking alert.** A device cannot tell that somebody else's beacons travel along with it. Only
  members of a crew can send valid beacons, for themselves, but nothing stops a member from hiding
  their own phone in somebody's bag. This should be solved before the feature is more than a prototype.

Known limits of the Android prototype: with the screen off for long, Android may stretch the minute
between beacons. With "Run in background" turned off, the app sends none while it is closed, like
everything else on the mesh. After a start in the background the app may not read the location until it is opened;
beacons still go out, without one. It was tried on two phones and a watch, but range, battery use and
deep doze were not measured.

## Test vectors

[`crew-find-v1.json`](../core/mesh/src/test/resources/groups/crew-find-v1.json) has keys, two beacons
and two reports for made-up input. They were made with a separate implementation, and
`CrewFindProtocolTest` checks the Android code against them in both directions. The member's Ed25519
private key seed is `memberSigningSeed`. A client that derives the same keys, opens both beacons and
produces the same bytes from the given nonces is compatible. NIP-44 has
[its own vectors](https://github.com/paulmillr/nip44).

The main values, for a quick check:

```
groupKey   000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f
groupID    a0a1a2a3a4a5a6a7a8a9aaabacadaeaf
epoch      7
hour       472222
root       1ff3ec965fffbec6059b2d341795c5d7f2d3d5c6d3bb96cfaefa7c588c32105a
sealKey    e530bbc14aca698ce97c8825c4efc95b72d827a384937955200c958f8ce9577c
privateKey 56c6c4056ababffbe36dfe4ef4a1226204fab785fc44883a5daa3d245c0bd412
publicKey  0aa5f50245633d807c2a8ca0fba2722d86bcb2fddf8cdc6f9753cb053d0a4395
```

## In the code

| What | Where |
| --- | --- |
| Packet, checks, rate | `core/mesh`: `mesh/MeshCrewBeacons.kt` |
| Keys, beacon, report | `core/mesh`: `groups/CrewFindKeys.kt`, `groups/CrewFindBeacon.kt` |
| Sending and understanding beacons | `core/mesh`: `groups/CrewFinder.kt` |
| Last seen on the radar | `core/mesh`: `groups/CrewLastSeen.kt`, `groups/CrewRadarStore.kt` |
| Helping and Nostr events | `app`: `groups/CrewFindHelper.kt`, `groups/CrewFindEvents.kt` |
| Looking for reports | `app`: `groups/GroupRuntime.kt` |
