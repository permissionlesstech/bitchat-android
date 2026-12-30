# Message reactions

Emoji reactions, wire-compatible with iOS `MessageInteractionCodec`. Golden vectors live in
`core/domain/src/test/kotlin/com/bitchat/android/model/MessageReactionsTest.kt`.

## Wire format

A reaction is an ordinary text message on the conversation's usual transport (public mesh, mesh
channel, location channel, or private message) whose whole content is:

```
[react:<target>:<emoji>]
```

- The content splits at the first `:` after `[react:`. `<target>` is the first 8 characters of
  the target message's ID. Receivers accept 1 to 16 characters and compare case-insensitively.
- `<emoji>` is 1 to 4 user-perceived characters (grapheme clusters, as Swift's `String.count`).
  Senders put an emoji there, and receivers accept any characters, as iOS does.
- Whitespace around the whole content is ignored, using exactly Swift's
  `.whitespacesAndNewlines`: Unicode space separators, tab, line feed through carriage return,
  U+0085, U+2028, and U+2029. Any other text makes it an ordinary message that is shown as written.
- Only text messages can be reactions; messages from `system` never are.

Sending the same reaction again takes it back. Each person has a reaction or not: an odd number of
identical reactions from one sender counts, an even number does not.

A sender is this user when the message carries this device's peer ID or is a location-channel echo,
or, in a private chat only, carries this user's nickname. Anyone else in a private chat is the one
other person, whichever transport (mesh or Nostr) their message came over, so a reaction sent over
mesh and taken back over Nostr is gone. In public chats a sender is their Nostr key or peer ID.
In a private group (see [PRIVATE_GROUPS.md](PRIVATE_GROUPS.md)) each member is their peer ID, and
this user is only their own peer ID, never a nickname: members can share one.

## Message IDs

Reactions name their target by an ID every device agrees on:

| Conversation | ID |
| --- | --- |
| Public mesh and mesh channels | First 32 hex characters of `SHA-256("<sender peer ID, lowercase hex>|<timestamp ms>|<content trimmed as above>")` |
| Location channels | The Nostr event ID |
| Private messages | The private message ID |
| Private photos and voice notes over the mesh | The `media-…` ID in [PRIVATE_MEDIA_V1.md](PRIVATE_MEDIA_V1.md#message-identity) |
| Private photos and voice notes over the internet | The private message ID of the reference ([REMOTE_MEDIA_V1.md](REMOTE_MEDIA_V1.md)) |

Senders must stamp their own local copy with the same timestamp they put on the wire, and must
record the event ID of their own location-channel messages once published. Media received over
the internet keeps its private message ID after the reference is replaced by the downloaded file.

Public media, files, and private media sent without encryption or with a name that has no
UUID carry per-device IDs, as on iOS. They cannot be reacted to.

## Display

- Reaction messages are never shown as text. A reaction whose target is not on this device is
  hidden too, as on iOS: it is a control message, and showing it as text would leak the syntax.
- Under a message, each emoji shows how many people chose it. This user's own choice is
  highlighted.
- Reactions never count as unread, vibrate, or raise a mention alert. A private reaction
  notifies like a message, reading "reacted 👍"; taking one back does not notify. Phone and watch
  share this rule (`ReactionNotificationPolicy`).
- Reactions are exempt from the spam filter's repetition and character rules but deliberately
  count toward the per-sender message rate, so a flood of reactions is still a flood.
- A repeat of the same reaction is sent no sooner than one second after the previous one, because
  location-channel events are timed in whole seconds and an add and removal within one second
  would merge. Repeats are delayed, never dropped, so the last tap always wins.
