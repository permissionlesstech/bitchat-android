# Remote media v1

How photos and voice notes reach a contact who is not on the mesh. Nostr relays
do not carry files, so the sender encrypts the file, stores it on a public
server and sends a reference to it as an ordinary private message. The format
is shared with iOS.

Media for contacts on the mesh uses [PRIVATE_MEDIA_V1.md](PRIVATE_MEDIA_V1.md).

Photos and voice notes in private groups always travel this way. Their reference is an
ordinary group message ([PRIVATE_GROUPS.md](PRIVATE_GROUPS.md#voice-and-photos)).

## Encrypted file

- AES-256-GCM with a new random key for every file and no associated data.
- Uploaded bytes: 12-byte nonce, ciphertext, 16-byte tag.
- The original file is at most 2 MiB.

## Reference

The complete text of the private message, with surrounding whitespace ignored:

```text
[bitchat-media:v1:<JSON as unpadded base64url>]
```

| Key | Value |
|---|---|
| `v` | `1` |
| `u` | HTTPS URL of the encrypted file, at most 1024 characters |
| `k` | 32-byte key as base64url |
| `h` | SHA-256 of the uploaded bytes, hex |
| `p` | SHA-256 of the original file, hex |
| `m` | MIME type |
| `n` | File name |
| `s` | Size of the original file in bytes |

Every key is required. The reference contains the key to the file, so it must
never appear in logs, previews, notifications or on the clipboard.

## Private message TLV

A reference does not fit the one-byte length of content TLV `0x01`. It uses TLV
`0x02`, which has a two-byte big-endian length and holds up to 16,000 bytes.
A message has exactly one of the two.

Clients without `0x02` drop the whole message. Only references may therefore use
it; ordinary text keeps the 255-byte limit. There is no capability signal: a
sender cannot tell whether the recipient's client is too old. Such a message
stays at "sent" and never becomes "delivered".

## Storage

Files go to Blossom servers (BUD-01, BUD-02) with
`PUT /upload` and `Content-Type: application/octet-stream`. Servers are tried in
a fixed order, beginning with the last one that worked. The authorization event
(kind `24242`) is signed with a key made for that one request, so a server
learns neither the user's Nostr identity nor which uploads belong together.

Servers decide how long they keep a file. The receiver shows a file that is gone
as no longer available.

## Receiving

1. Accept the URL only if it is HTTPS, has no credentials and does not point to a
   local, private or reserved address. Apply the same rule to each of at most
   three redirects and, on direct connections, to the resolved address.
2. Read no more than `s` + 28 bytes.
3. Check `h`, decrypt, then check `s` and `p`. Any mismatch discards the file.
4. Images must decode to at most 4096 pixels per side.
5. Store the file and replace the reference in the message with its path.

Downloading shows the device's address to the server, so it happens without a
tap only for contacts the user favorited or verified. Uploads and downloads use
Tor when it is enabled and wait for it instead of connecting directly.

## Routing

The mesh is used whenever the contact is there. Otherwise the internet is used
if the contact is a mutual favorite with a known Nostr key, the same condition as
for text. Geohash DMs can receive references but not send them. Blocked contacts
are not sent media over the internet: blocked direct uploads are rejected before
upload, active direct uploads are canceled when the contact is blocked, and
references are blocked before dispatch.

## Implementation

- `model/RemoteMediaReference.kt`: reference format
- `features/media/remote/`: encryption, server client and transfers
- `net/PublicInternet.kt`: address rules
- `ui/MediaSendingManager.kt`: choice between mesh and internet
