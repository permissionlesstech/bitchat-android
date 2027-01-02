# Mesh notices

A notice is a short signed text for everyone on the local mesh, such as "Water at gate 3". Unlike a
chat message it stays for up to seven days, and every phone that has it passes it on to people who
come by later. Compatible with the iOS bulletin board (`BoardPackets.swift`, `BoardStore.swift`).

Notices stay on the mesh. iOS can also post one to a geohash board and copies those to Nostr. Android
keeps and relays geohash notices for others but neither writes nor shows them: public posts about a
place are what [Place Feed](PLACE_FEED.md) is for.

## Packet

`BOARD_POST` (`0x23`), a broadcast packet (no recipient) with the usual outer signature and TTL. The
payload is a list of TLVs: type (1 byte), length (2 bytes, big-endian), value.

| Type | Field | Value | Post | Tombstone |
| --- | --- | --- | --- | --- |
| `0x01` | kind | 1 byte: `1` post, `2` tombstone | ✓ | ✓ |
| `0x02` | post ID | 16 random bytes | ✓ | ✓ |
| `0x03` | geohash | up to 12 characters, empty for the mesh board | ✓ | |
| `0x04` | content | UTF-8, 1 to 512 bytes | ✓ | |
| `0x05` | author key | Ed25519 public key, 32 bytes | ✓ | ✓ |
| `0x06` | nickname | UTF-8, up to 64 bytes | ✓ | |
| `0x07` | created at | u64, ms | ✓ | |
| `0x08` | expires at | u64, ms, after `0x07` by at most 7 days | ✓ | |
| `0x09` | flags | 1 byte, bit 0: urgent | ✓ | |
| `0x0A` | signature | Ed25519, 64 bytes | ✓ | ✓ |
| `0x0B` | deleted at | u64, ms | | ✓ |

Unknown types are skipped up to 256 bytes total (including each 3-byte TLV header), duplicate known
fields are rejected, and both decoded and compressed wire payloads are capped at 1,024 bytes on
Android (the `BinaryProtocol` decoded payload limit remains 4 KiB, or 6,492 bytes including maximum
outer frame overhead). A missing field, a wrong length, or invalid text makes the payload invalid.

The author signs these bytes, where `str` is a 2-byte big-endian length followed by UTF-8:

- Post: `0x10 "bitchat-board-v1"`, post ID, str geohash, str content, author key, str nickname,
  created at, expires at, flags
- Tombstone: `0x14 "bitchat-board-del-v1"`, post ID, deleted at

Texts must not start with a byte order mark (U+FEFF): iOS drops it when reading, and the signature no
longer matches. Android removes it before signing.

This inner signature is what counts. The outer one belongs to a sender who may be long gone, so it is
not checked, and a notice never makes its sender look present.

## Keeping and relaying

`MeshBoardTraffic` receives the packets of every transport and `BoardStore` keeps them. A packet is
relayed unless it is invalid, expired, deleted, or dated impossibly (more than one hour ahead).

- At most 200 notices, and 5 per author: a sixth replaces that author's oldest.
- A tombstone needs the key of the notice it deletes. It is kept until the notice would have expired,
  so that old copies stay deleted. Known-notice tombstones are capped separately at 100 total and 10
  per author (oldest received dropped first), so churn cannot exhaust memory, disk, or orphan slots.
- A tombstone for an unknown notice is kept for up to 7 days, at most 100 of them and 5 per author. It
  only keeps out a notice by the same author. The limits still count it after a restart, unlike on iOS.
- Stored in `no_backup/board/notices.bin`, unencrypted because the contents are public. Entries are
  capped at 4,096 bytes and loads stream up to 4 MiB, skipping complete oversized entries and
  stopping on invalid or truncated framing. Signatures are checked again when it is read. A panic
  wipe clears it.
- Wear OS checks and relays notices but keeps none.

## Sync

Bit 8 of the type field in `REQUEST_SYNC` asks for notices (see [sync.md](sync.md)). It is set in the
request for public messages: with every new neighbor, and in every periodic round. Only if messages and
notices together do not fit one filter do notices get a request of their own, with every new neighbor
and every second round.

A request for notices alone is best avoided: Android up to 2.2.0 ignores the type field, takes it for a
phone without any messages, and sends all of its own.

Two things matter for notices that are replayed long after they were posted:

- **Replies carry header flag `0x10`** (iOS: `isRSR`). iOS drops packets older than two minutes without
  it. A reply that is sent in fragments has the flag on every fragment. The flag is not signed, and
  Android ignores it when receiving.
- **Fragments of a notice may be as old as a notice**, not just 15 minutes, because they carry the time
  of the original packet. They are not stored for fragment sync: a sync of notices serves them whole.

The `board` capability bit is not announced, as on iOS. Clients that do not know bit 8 ignore it.

## In the app

Everything is in `ui/notices/`, with one `NoticesViewModel` behind it.

- **Channels** has a row "Notices" under "Nearby" that opens the page.
- **The page** is set like Place Feed: cards with a "⋯" menu, and the field below them. Urgent notices
  come first, then the newest. A notice lasts 1 h, 6 h, 24 h (the default) or 7 days. Before a sixth one
  the page says that the oldest will go.
- **A strip in the nearby chat** shows the first notice that is new, and how many there are. Opening the
  page marks them as seen and the strip goes away. Our own notices are never new. There is no line in
  the chat and no notification.

### Hiding and blocking

- **Hide** takes a notice off this phone only. It still travels on to others.
- **Block** is the app's block of a person. A notice carries only its author's signing key, while blocks
  are kept by the fingerprint of the Noise key, so it is offered only when `NoticeAuthors` can link the
  two: from a verified announcement while the author is in range, or a link remembered from then. A
  signing key proven in an encrypted session beats an announcement, which could claim someone else's
  Noise key.
- What is seen, hidden, and who wrote what (`NoticeMemory`) is in the encrypted store, which a panic wipe
  erases. Seen and hidden notices are forgotten when they expire.
- A nickname on a notice is what its author typed, not proof of who they are.
