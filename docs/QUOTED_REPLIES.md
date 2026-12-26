# Quoted replies

Replies that quote an earlier message, wire-compatible with iOS `MessageInteractionCodec`
(`encodeReply`, `parseReply`). Golden vectors live in
`core/domain/src/test/kotlin/com/bitchat/android/model/MessageReplyCodecTest.kt`.

## Wire format

A reply is an ordinary text message on the conversation's usual transport (public mesh, mesh
channel, location channel, private message, or private group). Its first line quotes the message
it answers:

```
> @<sender>: <snippet>
<body>
```

There is no message ID on the wire. A client that does not know the format shows readable text.

### Sending

- `<sender>` is the quoted message's sender nickname. Line breaks are removed, every `": "`
  becomes `" "`, any leading `"> "` is stripped, and the ends are trimmed.
- `<snippet>` is a one-line preview of the quoted message. Line breaks become spaces and the ends
  are trimmed. A preview longer than 80 user-perceived characters (grapheme clusters, as Swift's
  `String.count`) is cut to its first 79 characters plus `…`.
- The preview of a photo, voice note, or file is the label `Photo`, `Voice message`, or `File`
  in the sender's language. A message holding a Cashu token is quoted as `Cashu ecash`, so the
  token is never sent again. Quoting a reply quotes only its body.
- `<body>` is trimmed of whitespace and newlines.
- When the sender or snippet is empty after cleanup, only the body is sent.
- Commands (text starting with `/`) are never quoted.
- System messages and reactions ([MESSAGE_REACTIONS.md](MESSAGE_REACTIONS.md)) cannot be replied
  to.

Android only: a private message over the mesh is limited to 255 bytes of content
([PACKET_PAYLOAD_LIMITS.md](PACKET_PAYLOAD_LIMITS.md)). If a quoted reply would be too long, the
snippet is shortened one character at a time, ending in `…`. If even one character does not fit,
the body is sent without a quote. Private groups do not have this limit.

### Receiving

A message is a reply when all of the following hold:

1. It starts with `> @`.
2. It has a line feed that is not part of `\r\n` (Swift treats `\r\n` as one character).
3. The first line, after `> @`, contains `": "`. The sender is the text before the first `": "`,
   and the snippet is the text after it. Both are trimmed of spaces and tabs.
4. The body, everything after that line feed, is trimmed of whitespace and newlines.
5. The sender, snippet, and body are all non-empty.

Anything else is an ordinary message, shown as written.

## Finding the quoted message

Search backwards from the reply for the newest earlier message where all of these hold:

- It is not a system message or a reaction.
- Its sender equals the quoted sender, ignoring case.
- Its preview or text contains the snippet, ignoring case. A trailing `…` is dropped from the
  snippet first.

The quoted sender is only a claim made by the reply's author. Nothing proves that they quoted the
right person or the right text.

## Display

- A reply shows a quote block above its body: a bar and `@sender` in the quoted author's colour,
  then the snippet, at most two lines.
- Tapping the quote scrolls to the original message and highlights it briefly. If the original is
  not in this chat, a short notice says so.
- Dragging a message to the left replies to it, and so does **Reply** in its long-press menu. The
  drag is mirrored in right-to-left languages. The composer then shows "Replying to @sender" with the
  snippet and a button to cancel. Each conversation keeps its own reply draft. The draft is
  cleared once the message is sent, and also on panic wipe.
- Copying a reply copies only its body. Conversation previews and notifications show only the
  body. Mentions are found in the whole text, so being quoted counts as a mention, as on iOS.
