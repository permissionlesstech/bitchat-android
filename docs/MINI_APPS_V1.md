# Mini apps v1

A mini app is a small HTML page that people in a private chat or a private group open
together. One person shares it, the others tap to join, and the page talks to its copies on the
other phones through a JavaScript API. What it says travels over BitChat's own encrypted
transports: the Noise session or a gift wrap in a private chat, signed group messages in a group.

This document is the contract between clients, and the reference for anyone who writes an app.
Golden vectors are in `MiniAppProtocolTest` and `MiniAppGroupMessageTest` (`:core:mesh`). The code is in
`core/mesh/src/main/java/com/bitchat/android/miniapps/` and, for the page itself,
`app/src/main/java/com/bitchat/android/ui/miniapps/`.

- [Overview](#overview)
- [Invite](#invite)
- [Frames](#frames)
- [Transports](#transports)
- [Agreement](#agreement)
- [Fetching the app](#fetching-the-app)
- [JavaScript API](#javascript-api)
- [Writing an app](#writing-an-app)
- [Sandbox](#sandbox)
- [What is trusted](#what-is-trusted)

All integers are big endian. `‖` joins bytes. MUST and SHOULD are used as in RFC 2119.

## Overview

1. Maya picks an app. Her client makes a random 16-byte **session ID** and sends an
   [invite](#invite) as an ordinary message. The author of the invite is the **host**.
2. Noah taps the invite. His client [fetches](#fetching-the-app) the app from Maya, checks its hash and
   opens it.
3. Both pages send JSON values. Each client keeps a numbered log for every author and
   [brings the logs into agreement](#agreement), so all copies end up with the same messages in
   the same order.

A session belongs to one conversation. The same session ID in another conversation is another session.

## Invite

The invite is the **whole text** of a private or group message:

```text
[bitchat-app:v1:<base64url without padding>]
```

| Bytes | Content |
|---|---|
| 16 | Session ID, random |
| 32 | App hash |
| 1 | Format: `0x01` one HTML file |
| 4 | Size of the content in bytes, 1 to 524,288 |
| 1 | How many can take part, `0` for any number. A hint for people: others may watch |
| rest | Fields: `type(1) ‖ length(1) ‖ value` |

| Field | Content |
|---|---|
| `0x01` | Name, UTF-8, 1 to 64 bytes. Required |
| `0x02` | Icon, UTF-8, at most 32 bytes, one emoji |

The **app hash** is `SHA-256(format(1) ‖ content)`.

- A receiver skips fields it does not know. An invite with a field that is cut short, no name, bytes that
  are not UTF-8 or a size out of range is not an invite, and the message is shown as text.
- Whitespace around the text is ignored. Any other text makes it an ordinary message.
- An invite with an unknown format is shown, and says that it needs a newer version.
- Name and icon come from the sender. Control, format and line separator characters are removed
  before they are shown, except the zero width joiner.
- Invites are read in private chats and private groups only. In public channels they are plain text.
- The longest invite fits the 255 bytes that a private message may have.

**Room for bundles.** A later version can carry a whole app with several files as another format, for
example `0x02` for an archive. Hash, size, slices and frames stay the same, and today's clients
already show such an invite and say what is missing.

## Frames

Everything the copies of an app say to each other is a frame:

```text
version(1) = 0x01 ‖ kind(1) ‖ sessionID(16) ‖ body
```

| Kind | Name | Body |
|---|---|---|
| `0x01` | HERE | `flags(1)`. The sender has the app open. Bit 0 asks others who have it open to answer |
| `0x02` | GONE | Nothing. The sender has closed the app |
| `0x03` | DATA | One or more `number(4) ‖ clock(4) ‖ length(2) ‖ JSON`, all by the sender |
| `0x04` | LIVE | JSON, 1 to 1,024 bytes. For right now, never kept or repeated |
| `0x05` | SYNC | Up to 64 times `playerID(8) ‖ next(4)`: the number the sender needs next from each author |
| `0x06` | GET | `holder playerID(8) ‖ appHash(32) ‖ index(2)*`, at most 64 indexes |
| `0x07` | CHUNK | `appHash(32) ‖ index(2) ‖ slice` |

- A frame does not name its sender. The transport proves who sent it.
- Numbers and clocks start at 1. A JSON value in DATA has 1 to 4,096 bytes of UTF-8. A sender starts another
  frame when the values of one pass 8 KiB.
- The JSON is passed on as it is. A receiver need not parse it, and MUST treat it as untrusted.
- A frame of an unknown version or kind is dropped, as is one that is malformed in any place.

A **player ID** names a person within one session and says nothing outside it:

```text
playerID = first 8 bytes of SHA-256("bitchat-app-player-v1" ‖ sessionID ‖ fingerprint)
```

`fingerprint` is the 32-byte SHA-256 of the person's Noise static key. Pages see player IDs, as 16 lowercase
hex digits, and never a fingerprint or key.

### Vectors

With session ID `000102030405060708090a0b0c0d0e0f`:

| What | Bytes |
|---|---|
| Player ID for fingerprint `ab` × 32 | `55b0c13df06aa255` |
| HERE, wants an answer | `0101000102030405060708090a0b0c0d0e0f01` |
| GONE | `0102000102030405060708090a0b0c0d0e0f` |
| DATA with number 1, clock 5, `{"a":1}` | `0103000102030405060708090a0b0c0d0e0f` `00000001` `00000005` `0007` `7b2261223a317d` |
| LIVE with `[1,2]` | `0104000102030405060708090a0b0c0d0e0f` `5b312c325d` |
| SYNC, 3 from `0102030405060708` and 1 from `1112131415161718` | `0105000102030405060708090a0b0c0d0e0f` `0102030405060708` `00000003` `1112131415161718` `00000001` |

The page `<!doctype html><title>Dice</title><meta name="bitchat-icon" content="🎲">` makes this invite:

```text
[bitchat-app:v1:AAECAwQFBgcICQoLDA0OD38_DUW4l0RiO2XAWt-vmROx8ocd5D6Lx3zhGAyqHtoVAQAAAEsAAQREaWNlAgTwn46y]
```

## Transports

### Private chats

A frame is the content of the Noise payload type `MINI_APP` (`0x40`). `0x30` to `0x34` belong to Cashu
payments.

- **Mesh**: inside the Noise session with the other person, like every private message.
- **Nostr**, when they are not on the mesh and both have each other as a favorite, like private messages: the same payload in clear in a `NOISE_ENCRYPTED` packet, as
  `bitchat1:` text inside a gift wrap. The seal proves the sender.
  Accepted only for the account identity and from someone whose Nostr key is known to belong to a
  mesh identity, never for a geohash identity.

People met in a location channel and contacts on other Nostr clients have no mesh identity, so
chats with them have no mini apps.

### Private groups

A frame travels in a [group message](PRIVATE_GROUPS.md#group-message) with two more encrypted fields:

| Encrypted field | Content |
|---|---|
| `0x10` | The frame |
| `0x11` | The author's Ed25519 signature, 64 bytes |

The signature covers the following, where `len` is 4 bytes:

```text
"bitchat-app-v1" ‖ groupID ‖ epoch(4) ‖ len ‖ messageID ‖ time(8) ‖ len ‖ frame
```

Everyone in a group holds its key, so without this signature a member could speak as another. It
binds the frame to its author and to this one message.

- The text MUST be empty. A receiver ignores the frame if there is text or if the signature is missing or
  wrong. Everything that holds for a group message holds as well: signature v2, an author who is in the
  roster, a time at most two minutes ahead.
- The envelope carries `0x05 = 0x01`, like a Crew Mode pin: no notification, and no place in the
  6-hour gossip store. The frame never appears as a message, never changes the unread count and never
  goes into the outbox.
- It goes to everyone in range once, and over Nostr only to members who are not. LIVE and the
  heartbeat go over the mesh only.
- A client SHOULD pass over a frame whose message ID it has had, and LIVE and GONE that are more than 10 minutes old.
  Anyone nearby can record a packet and send it again.
- A frame may need several fragments. Once they are put together, a client SHOULD drop them from its gossip store too.
- Older clients see a silent message without text and show nothing.

GET and CHUNK are meant for one person. In a group everyone in range hears them, so GET names its holder.

## Agreement

Bluetooth and relays lose, repeat and reorder. DATA is therefore numbered, and each author sends their
own messages again until everyone has them. Nobody passes on what others said.

**Numbers.** An author numbers their messages in a session 1, 2, 3 and so on. A receiver delivers them in
that order, and holds one that comes early until the gap is filled. A number that is already taken is
ignored, so nobody can change what they have said.

**Clocks.** The clock is a Lamport clock: one more than the largest seen in the session. An author's clock
MUST rise from each message to the next. Everyone orders the messages of a session by
`(clock, player ID, number)`. A client whose largest seen clock is 2^30 or more counts on from its own
last one instead, so an absurd clock silences nobody.

**A closed log.** Nothing more counts from an author whose clock does not rise, or who has passed 5,000
messages or 256 KiB. SYNC then says `0x7fffffff` as the next number, which means "nothing more". It stays closed, also after a restart. Messages
that wait for an earlier one count towards the 256 KiB.

**SYNC.** It lists every author the sender knows. Who receives it:

1. sends the messages of their own from `next` on (from 1 if they are not listed), 200 at a time and the next
   after 2 seconds, except those that went to that person in the last 3 seconds;
2. answers with a SYNC if the sender's own `next` says that they have said more than has arrived.

When to send one:

| | Private chat | Group |
|---|---|---|
| After DATA | Always, 250 ms later. It confirms | Only when there is a gap |
| On opening the app, after HERE with bit 0, and on reconnecting | Yes | Yes |
| Every 15 seconds while open, on the mesh only | Yes | Yes |

In a private chat an author repeats what is not confirmed after 2 seconds if they are on the
mesh and 8 otherwise, then after three times as long until that is more than 100 seconds, and when the
other person comes back. These repeats SHOULD go over the mesh and over Nostr: it takes a
while to notice that someone has left the mesh. In a group, messages that found no way out go when there is one.

**Sparing the relays.** Relays limit how much they take and may ban whoever goes on, which would hit private messages too. A client SHOULD
therefore keep mini apps to a share of what it publishes. Android sends up to 10 events at once and then one every three seconds
([pace and rate limits](NOSTR_NIP17_INTEROP.md#pace-and-rate-limits)). While there is no room, it collects the DATA for one person or member
in as few frames as possible, keeps only the latest SYNC, and lets a SYNC within 10 seconds of another wait for 2 seconds, so that it can confirm several
messages. GET and CHUNK go out as they are, since the other side waits for them.

**Storage first.** An author stores a message before it is sent, and does not send one that cannot be stored.
Otherwise its number could be used twice. For the same reason a session whose file cannot be read right now MUST NOT be
started over.

**Lost storage.** Someone who has no messages of their own in a session, while a SYNC says there are some,
has lost them. They MUST NOT send DATA there again, because their numbers would clash.

**Presence.** HERE and LIVE say that someone has the app open, GONE that they closed it or that it is not on screen any more.
HERE with bit 0 goes to the other person or member on reconnecting. It also answers a SYNC from someone who does not count
as here, at most every 12 seconds, since a SYNC comes with the app closed as well. Without
another frame it ends after 50 seconds for someone on the mesh, and after 10 minutes otherwise, since
relays are spared the heartbeat. Someone on the mesh who has been silent for 25 seconds may only have gone out of
range, so a client SHOULD send them HERE with bit 0 over the mesh and over Nostr before it stops believing it.

**While the app is closed.** A client takes in and confirms DATA for sessions of its conversations whether or not the
app is open, so a move made meanwhile is there on return. Clients SHOULD bound this. Android keeps 32
sessions per conversation, 100 that were never opened with at most 128 KiB each, and drops all after 30 days
without activity.

## Fetching the app

The content is cut into slices of 12,288 bytes, numbered from 0. A slice in CHUNK is
`encoding(1) ‖ bytes`: `0x00` as it is, `0x01` raw deflate (RFC 1951). Each is compressed on its own. A
receiver MUST stop inflating at the size the slice has to have.

- Ask the host first, then the other members, for up to 4 slices at a time. Take slices only from the
  person who was asked.
- Android waits 12 seconds, asks each person twice and gives up after 8 silences in a row.
- Check the app hash over the whole before anything is opened. If it is wrong, start over with the next person.
- Hand out only the app that this session's invite names, and only to people in the conversation, so
  that nobody can find out which apps someone has.

Whoever has fetched an app can share it in other chats.

## JavaScript API

`window.bitchat` is there before any script of the page runs.

```js
bitchat.on('message', ({ from, data }) => { /* … */ });
await bitchat.start();
await bitchat.send({ move: 'e2e4' });
```

| Member | What it is |
|---|---|
| `start()` | Connects. Resolves once everything below is filled in and `message` was called for all that was said before. Register listeners first |
| `me`, `host` | Player IDs: this person, and whoever shared the app |
| `players` | Everyone in the chat: `{ id, name, here, near, host, me }`. `here` says that they have the app open, `near` that they are on the mesh, so live messages reach them |
| `player(id)` | One of them, or null |
| `kind` | `'direct'` or `'group'` |
| `language` | Such as `'pt-BR'`. The page brings its own translations and sets `lang` and `dir` itself |
| `theme` | `{ dark, colors }` |
| `sound` | Whether this person wants to hear apps. The switch is in the client's header, so a page needs none |
| `send(data)` | Sends any JSON value to everyone, for good. Resolves to `{ seq }`, or rejects with an `Error` |
| `sendLive(data)` | Sends to whoever has the app open right now, in range. May get lost. For a finger that moves |
| `messages()` | Everything said so far, in the order that all copies agree on |
| `save(data)` | Keeps one JSON value of up to 16 KiB on this device, for this session. Nobody else gets it |
| `saved` | What was last saved, or null |
| `haptic(kind)` | `'tap'`, `'success'` or `'error'`. `navigator.vibrate` does nothing |
| `holdBack(isHeld)` | Asks for the next Back of the phone, for example while a sheet is open. It fires `back` once and is given up by that, so ask again for another one |
| `on(type, listener)` | Returns a function that removes the listener. `off(type, listener)` does too |
| `version` | `1` |

| Event | Detail |
|---|---|
| `message` | `{ from, seq, clock, data, late }`. Your own messages come here too. `late` says that it belongs before something you already got |
| `live` | `{ from, data }` |
| `players` | The new `players`: someone came, left or changed their name |
| `theme` | The new `theme` |
| `sound` | The new `sound`: true or false |
| `back` | None. The person went back while the page held it |

| Limit | |
|---|---|
| `send` | 4,096 bytes of JSON; 8 a second after a burst of 30; 5,000 messages or 256 KiB per person and session |
| `sendLive` | 1,024 bytes; 20 a second after a burst of 40, more are dropped |
| `save` | 16 KiB; 2 a second after a burst of 10 |

**Look.** The page gets the app's colours as CSS variables: `--bitchat-page`, `-card`, `-sunken`,
`-line`, `-ink`, `-muted`, `-faint`, `-action`, `-on-action`, `-green`, `-orange` and `-red`.
`color-scheme` is set too. They change with the theme.

**About the file.** `<title>` is the name. These are read from the first 16,384 characters:

```html
<title>Chess</title>
<meta name="description" content="For two. Others in a group can watch.">
<meta name="bitchat-icon" content="♟️">
<meta name="bitchat-players" content="2">
```

`bitchat-players` is how many can take part: `2`, or `3-8` if it takes at least three. The invite carries the larger number.

## Writing an app

An app is one HTML file of up to 512 KB, UTF-8, with its scripts, styles and pictures inside
(`data:` URLs). There is no network, no `localStorage`, no cookies, no workers and no `alert`. In a chat,
open Apps from the header, then *Add an app*.

The way that always works: **keep no state but the messages.** Compute the game from
`bitchat.messages()` with a function that skips whatever breaks the rules. Everyone has the same messages in
the same order, so everyone has the same game, also after closing the app or joining late.

```html
<!doctype html>
<title>Counter</title>
<meta name="bitchat-icon" content="🔢">
<button id="add"></button>
<script>
  const button = document.getElementById('add');
  const render = () => { button.textContent = bitchat.messages().filter((m) => m.data === 'add').length; };
  button.onclick = () => bitchat.send('add');
  bitchat.on('message', render);
  bitchat.start().then(render);
</script>
```

- **Two people act at once.** Both messages count, in the agreed order. Put the number of the turn into a move, so
  that one made for an older position is skipped by everyone.
- **`late`.** Applying each message as it comes is enough until one is `late`. Then compute it all again.
- **Do not trust `data`.** Someone may run a changed copy. Check types and ranges, whose turn it is and that `from` may do this.
  Never put it into `innerHTML`.
- **Secrets.** Everything sent is seen by everyone. To hide something and show it later, send its
  hash with a random salt, and `save` the secret first. Sea battle does this, and checks every answer at the end.
- **Dice.** Nobody should roll alone. Let each player send the hash of a random number, then the numbers, and add them up.
- **Names of messages.** Call a thing after `from` and `seq` of its message. A number in the order of arrival changes when one is `late`.
- **Bluetooth is slow.** Send what someone does, not the state after it, and one message for a whole stroke.

The apps that come with BitChat are in `app/src/main/assets/mini_apps/`. They share a kit for turns, fair dice,
practice, sound and look, which [has its own page](MINI_APPS_KIT.md), with [design guidelines](MINI_APPS_KIT.md#design-guidelines) that help with
any mini app. Some to learn from:

| App | For | Shows how to |
|---|---|---|
| `four-in-a-row` | Two | Write a complete game with the kit |
| `chess` | Two, others watch | Keep long rules in every copy |
| `sea-battle` | Two | Hide something without a referee, answer for the player |
| `ping-pong` | Two | Play at once although messages take time |
| `liars-dice` | Two to six | Roll dice that nobody sees too early |
| `doodle-wall` | Any number | Mix live drawing with strokes that stay, check colors and emoji that others send, undo and rub out without losing the order, move and resize without sending it all again |
| `vote` | A group | Keep a list that everyone adds to and can change their mind about |
| `secret-draw` | Three or more | Send something that only one person can read |
| `our-pet` | Any number | Let time pass the same way for everyone |

## Sandbox

The page comes from someone in the chat. A client MUST keep it from everything but its session, and
SHOULD do so in more than one way, since each has had holes. On Android:

- **Nothing to load.** The page has a made-up address, `https://app.bitchat.invalid/`. The app itself answers every request:
  the page for its own address, and 403 for the rest. `blockNetworkLoads` is on, and the engine's proxy for the whole process points
  to a dead port.
- **Content Security Policy**: `default-src 'none'`, inline scripts and styles, `eval` and WebAssembly, pictures, sounds and fonts from
  `data:` and `blob:` only, no connections, frames, workers, forms or plugins, and `sandbox allow-scripts`, which takes the
  page's origin and with it all storage.
- **WebRTC, WebSocket, workers and `window.open`** are removed in every frame before any script of the page runs, since WebRTC
  asks neither the proxy nor the policy.
- **No permission** is granted: camera, microphone, location, files, notifications. Dialogs, downloads, new windows and
  other pages are refused. The console does not go to the system log. Safe Browsing and the engine's metrics are off, since both would tell
  someone.
- **One way out.** The page hands JSON text to the client and gets JSON text back, from the main frame only. No
  native object is exposed, and nothing received is ever made part of a script.
- **Fail closed.** If the installed WebView lacks the message listener, the document start script or the proxy override, no app is opened.
- **An app runs only while it is on screen.** Otherwise its timers stop and it leaves the session: the others get GONE, and what
  arrives counts as new. Back on screen, the page goes on where it was and gets what it missed.

On iOS the same can be built with `WKWebView`: `loadHTMLString` or a `WKURLSchemeHandler` for the page, a
`WKContentRuleList` that blocks everything, a non-persistent data store, a `WKUserScript` at document start in all
frames, and a `WKScriptMessageHandler`. `app/src/main/assets/mini_apps/bitchat.js` needs only an object `bitchatPort` with
`postMessage(text)` and `onmessage({ data: text })`.

### Between the page and the client

The page side is `bitchat.js`. Its messages are JSON text:

| From the page | Answer |
|---|---|
| `{ id, call: "start" }` | `{ reply: id, value: { me, host, kind, language, theme, sound, players, messages, saved } }` |
| `{ id, call: "send", json }` | `{ reply: id, value: { seq } }` or `{ reply: id, error }` |
| `{ id, call: "live", json }` | `{ reply: id, value: {} }` |
| `{ id, call: "save", json }` | `{ reply: id, value: {} }` or `{ reply: id, error }` |
| `{ id, call: "haptic", kind }` | None |
| `{ id, call: "back", held }` | None |

| To the page | |
|---|---|
| `{ event: "messages", messages: [{ from, seq, clock, json }] }` | Also for the page's own messages |
| `{ event: "live", from, json }` | |
| `{ event: "players", players }` | |
| `{ event: "theme", theme }` | |
| `{ event: "sound", sound }` | Where the client can, it mutes the page as well |
| `{ event: "back" }` | For one Back only. The button in the client's header always leaves the app |

`json` and `saved` are JSON text inside a string, so the client never has to parse what an app says.

## What is trusted

- **The page is not.** It learns the names of the people in the chat, who of them is here, the language and
  the theme. It can tell these only to the same people. It can show anything on its own screen, so the client's header with the app's name
  stays above it.
- **The invite says who shared an app**, not who wrote it. The hash makes sure that everyone runs the same one.
- **Another player's copy is not.** They can send whatever they like under their own name, and under no other.
  The rules of a game hold because every honest copy applies them.
- **Someone in the conversation can be a nuisance.** They can fill their own part of a session. They can also claim in a SYNC that someone who
  has not said anything there has lost their messages, which keeps that person from taking part. A new session, or removing them from the group, ends it.
- **Traffic is visible as traffic.** Someone nearby cannot read frames, but can see that small packets go back and forth, as with
  any chat.
- **The engine is the system's.** A hole in the installed WebView is a hole here. Its renderer runs in a process of its own without
  the app's permissions.

Sessions, added apps and the invite of the app each chat has pinned are kept in files sealed with a key in the Android Keystore, outside backups. Deleting a chat deletes its sessions, and a panic
wipe destroys the key and all of them.

## Not in this version

- Bundles of several files (see [Invite](#invite)).
- Notifications for something new in an app. The invite and the pinned app in the chat say so.
- Mini apps on the watch, which shows the invite and refers to the phone.
