# Message reactions

Emoji reactions, wire-compatible with iOS `MessageInteractionCodec`. Golden vectors live in
`app/src/test/java/com/bitchat/android/model/MessageReactionsTest.kt`.

## Wire format

A reaction is an ordinary text message on the conversation's usual transport (public mesh, mesh
channel, location channel, or private message) whose whole content is:

```
[react:<target>:<emoji>]
```

- `<target>` is the first 8 characters of the target message's ID. Receivers accept 1 to 16
  characters and compare case-insensitively.
- `<emoji>` is 1 to 4 user-perceived characters, with no whitespace and no `@`.
- Leading and trailing whitespace around the whole content is ignored. Any other text makes it an
  ordinary message that is shown as written.
- Only text messages can be reactions; messages from `system` never are.

Sending the same reaction again takes it back. Each person has a reaction or not: an odd number of
identical reactions from one sender counts, an even number does not.

## Message IDs

Reactions name their target by an ID every device agrees on:

| Conversation | ID |
| --- | --- |
| Public mesh and mesh channels | First 32 hex characters of `SHA-256("<sender peer ID, lowercase hex>|<timestamp ms>|<trimmed content>")` |
| Location channels | The Nostr event ID |
| Private messages | The private message ID |
| Private photos and voice notes | The `media-…` ID in [PRIVATE_MEDIA_V1.md](PRIVATE_MEDIA_V1.md#message-identity) |

Senders must stamp their own local copy with the same timestamp they put on the wire, and must
record the event ID of their own location-channel messages once published.

Public media, files, and private media sent without encryption or with a name that has no
UUID carry per-device IDs, as on iOS. They cannot be reacted to.

## Display

- Reaction messages are never shown as text. A reaction whose target is not on this device is
  hidden, like on iOS.
- Under a message, each emoji shows how many people chose it. This user's own choice is
  highlighted.
- Reactions never count as unread. A private reaction notifies like a message, reading
  "reacted 👍"; taking one back does not notify.
- Reactions are exempt from the spam filter's repetition and character rules but count toward
  the per-sender message rate.
- A device sends the same reaction at most once per second, because location-channel events
  are timed in whole seconds.
