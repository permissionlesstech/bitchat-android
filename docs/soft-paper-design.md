# Soft Paper, screen by screen

How each screen of the Android phone client behaves. The rules they share (principles, colours, type,
components, touch, layout, motion, words and how complex displays are built) are in the
[UI and UX design spec](ui-design-principles.md). Read that first, and write a rule that holds for
more than one screen there, not here.

## Pages and sheets

- **Pages** (`BitchatScreenContainer`): Messages, private chats, the overview of a person or group, what
  was shared in a chat, profile, settings, Channels, Place Feed, Notices, verification, friend invites and debug.
- **Sheets**: user actions, the security check, walkie-talkie, new group, adding members, Crew Radar.

## Permissions, startup and recovery

- A fresh install opens on the First Hop welcome, once: a held "hi" hops across phones while the
  bitchat mark nods along, then a name, then **Turn on mesh chat**, which lands in chat with
  Android's dialog over the mesh card. Skipping lands there too, without the dialog. Updates never show it.
- There are no permission steps: each permission is asked for where it is used. Mesh chat is a
  `card` in the empty timeline with a hero glyph, then a slim row under the header. The other
  prompts are cards above the composer, with **Not now** as a text button before the ink pill.
- A row for something that is off (people list, walkie-talkie, groups, the Permissions group in
  settings) has a muted line glyph and a compact tonal pill, which moves below the text when it
  would not fit beside it.
- `OnboardingPrompt` remains for full-screen states: a `PaperHeroIcon`, a headline and one short
  explanation below the bitchat wordmark, with the primary pill last. While a request is in flight
  the pill keeps its place and shows a spinner.
- The startup error and wipe recovery screens are that prompt with a red glyph; the wipe one has a
  destructive pill.

## Crew Radar

- The order is alert, sharing, radar, crew. An alert or a running share is a tinted card with a
  hairline in its accent (red or green); everything else is a plain `card`.
- The beam and rings use `instrument` and the compass `action`, so in Paper the only colours on the
  dial are people: their own hue, `accentRed` when urgent, `accentOrange` for ourselves.
- **Sharing is one line, as high on as off.** How long it goes on stands under the title with a small
  arrow (`For 4 hours`, then `4 h left`). A tap on it slides the durations out beneath it, a segmented
  track, and says when the chosen one ends. Picking one slides them back in, and while sharing starts
  again from now. What keeps sharing from working, such as a missing permission, adds a line.
- The four check-ins (Safe, Moving, Meetup, Need help) are a segmented track. In large type they stand
  two by two, so no word breaks apart.
- **SOS** is one solid red button. It sends after a hold of 1.5 seconds, which fills it; a tap does
  nothing. The hold is real time: it ignores the system's animation speed, so a touch does not send
  with animations off. TalkBack asks for a confirmation instead of a hold.
- When the radar is centered on someone else, "Distances from linus" says so once, under the dial, and
  its middle is a cross.
- While someone else is on it, live or last seen, the radar centers on us by itself, without a switch. Only when the location
  may not be used is there a line under the dial that says so, with the button to allow it.
- The three rings stand at round distances, such as 200, 400 and 600 m (`radarScaleMeters`).
- Whoever the beam passes answers with two rings. Someone urgent has red halos. Our own dot is hollow
  while our position stays on the phone.
- Names and ring distances sit on a small `card` patch, so the rings and the beam never run through
  them. A name goes below its mark, or above, right or left of it; urgent people choose first.
- Someone who was only **seen earlier** is a hollow mark in their own colour, which the beam does not
  answer. Their row says "Last seen" with the age, and puts "~" before the distance. A live position
  always replaces it.
- "Let my crew find me" has a card of its own below the crew. "Help others be found" opens under it, since
  it uploads our location and is asked for only when it makes sense. The same switch is in Settings, for
  people without a crew.
- The Compass toggle is solid `action` when on. The dial then turns with the phone, the short way round.
- An SOS or a call for help shows in the group chat too: the radar icon turns red with a dot, and a
  red bar under the header names who asked and opens the radar. In Messages its group comes first, in
  red with a siren and what was asked, and the header's Messages button carries a red `!`. All of
  this lasts until it ends, also in a muted group. Our own call shows none of it.

### On the watch

- The radar is the whole round display, black behind it, with the compass letters at its edge. Its one
  line of text stands inside the outer ring and says how we stand on it: Live with the time left, Not
  shared, Finding you…, or what is in the way. Before we show ourselves it is the button Show me.
- Names, ring distances and that line keep clear of one another and of the round edge.
- A call for help is a red pill over the top of the radar, with an arrow and the distance once we are on
  it. The arrow turns with the watch. The same pill stands under the title of the group's chat.
- Below the radar come the check-ins two by two, SOS, sharing with its duration, Show me, Let crew find
  me, Compass and the crew from nearest to farthest. With nobody on the radar it offers Share location instead.
- **The wrist feels it:** a tick when the watch turns to point at someone, once until it has clearly
  turned away; a tick for each third of the SOS hold and a knock when it goes out; a click for a
  check-in that was sent and a buzz for one that was not; and an alarm for a new call for help.
- The display stays on for up to 3 minutes while the radar is in front.
- In People, groups come first after ourselves, with unread or new ones on top. A group's disc turns
  red with a siren while someone in it asks for help.

## Header and profiles

- The main header has your avatar (your profile), the current channel with an arrow (Channels) and
  at the end an island (`PaperIsland`): the people of the channel, and Messages with an orange dot
  while something is unread, or the red `!` of a call for help. Muted conversations never raise the
  dot. A location channel has the name of its place below, as in Place Feed (`PlaceSubtitle`). The
  people are green while anyone is there, and those across the bridge follow in purple after a `+`.
  They open the page of Messages where it lists the people around. A `#channel` has Messages at the
  end too, and its `#` is the mark in front of its name. The avatar opens the profile at once. Two
  more quick taps on the same spot ask to erase everything (`QuickTaps`), whatever page has opened
  there.
- **Your profile** holds your nickname, your QR code, Invite and add friends, the scanner and Settings. A tap on the code
  fills the screen with it on white, at full brightness, in every theme. "Erase everything" is
  the last row of Settings, in red.
- **Invite and add friends** is also in the top-bar island of Messages. "My invite" shows a signed
  multi-key QR code and link, with **Copy invite link** before **Share invite link**. "Add friend"
  scans an invite QR or takes a pasted link. As soon as there is a valid invite, scanned, pasted or
  opened from another app, one page asks (`InviteConfirmation`): the avatar and name of the person or
  group, who invites, what accepting does, Cancel and Add or Accept. Nothing is accepted before that,
  and an opened link never starts the camera. Accepting tells the other person and opens the chat with
  them, where a line says that they can add you now if it was for a group. The verification scanner hands off here too.
- **The scanner always answers.** A code that is not ours, has expired, is your own or belongs to
  someone who is not around says so in a card (`QrScanCard`), as do the check of a good one, its
  result, and 20 seconds without an answer. A camera or hotspot permission that Android no longer
  asks for leads to the system settings.
- In a private chat the avatar and name are one target, which reaches to the actions on the right.
  It opens the overview, a page of its own: a large avatar, the name and one line of state
  (`OverviewHero`). The chat stays open behind it. Everything to do there is a row in a card, and
  rows that cannot work are left out: Walkie-talkie needs a person on the mesh, Favorite needs more
  than a Nostr key.
- A group's chat has the mini apps, the walkie-talkie and the crew radar at the end of its header,
  joined on an island (`GroupHeaderIsland`). They are there whoever is in range, since they also
  work over the internet. A private chat has the gamepad of the mini apps alone.
- **A person** goes on with Message and Walkie-talkie, Verify and Favorite, Shared, the groups in
  common, and Mute above Block. **A group** goes on with Crew radar and Walkie-talkie, Shared, its
  members, and Mute above Leave. Members lead to their profile, whose Message opens a chat; admins also get the ⋮ menu to manage them. Going back retraces the pages.
- **Below the members**, admins have Add members and Invite with a link while there is room. The link's
  sheet (`GroupInviteSheet`) has the code, Copy and Share. The link does not let anyone in: whoever accepts shows up
  in Add members under "Added you", above the people we know, and an admin adds them.
- **Shared** is one line of the latest photos, videos and files (`SharedMediaStrip`). When there are
  more, its label leads to all of them: photos and videos as a grid, files as a list. A video tile
  carries its length. Sections with nothing in them
  are not shown.
- The Crew radar row says the one thing that matters now: who asked for help (red), then our own
  sharing, then how many others share. It never reads the location itself.
- A chat is encrypted unless the header says otherwise: a lock appears only when the secure session
  failed, open and red. A failed session is red everywhere, even for a verified person.
- Blocking covers every identity we know, mesh and Nostr, and closes the chat. It asks first, from a
  message as from the profile, and works on someone who has left.
  Everyone blocked is listed in Settings, with a button to unblock them. Their profile and their row
  in Messages offer it too.
- Removing a verification asks too: it takes meeting again to undo.

## Conversation

- **Arrival.** A new message rises from behind the composer and pushes the conversation up ahead of
  it, as one movement on one spring. A time label that moves on to the next
  message folds away within that movement. This happens only while the reader rests on the newest
  message. Someone reading further up is never moved, except by sending: then the chat glides down
  to the new message in one go, or jumps there from far up.
- **Reply.** Dragging a message to the left, wherever in its row, replies to it. The arrow behind it
  turns to ink, with a knock, once letting go is enough. The long-press menu offers the same.
- **Knock.** Every long press that opens something knocks once (`HapticFeedbackType.LongPress`).
  `combinedClickable`, `Modifier.onHold`, `Modifier.onHoldAnywhere` and `AnnotatedClickableText` do
  this themselves, so callers add none. Where a long press would open nothing, there is none.
- **Composer.** Every chat has the same `ChatInputSection`: `@` suggests who can be mentioned there
  and `/` the commands that work there (`ComposerSuggestions.kt`). A chat passes who can be
  mentioned; it keeps no suggestions of its own. "+" and microphone are missing only where no
  media can be sent: location channels, people met in one, and contacts on plain Nostr clients.
  Every chat, public or private, keeps its own unsent text. It never shows in another chat.
  Messages shows "Draft: …" in orange on everyone whose chat has some.
- **Attaching.** The "+" beside the field opens the tray with the camera, the gallery and files (see
  "Tray, camera and video"); it turns into a × while the tray is open. Holding it opens the camera
  at once. It stays there while text is typed. File and video are missing where only photos and
  voice notes arrive: groups, and people out of range. A photo, video or file waits above the field in a card that
  names who will see it, until Send, whether it was picked or just taken with the camera. Text goes out after it as its own message. Every chat keeps its
  own attachment, and none shows in another chat.
- **Nothing sends itself.** A voice note goes out only when the finger lifts. A red ring around the
  microphone fills over the 10 seconds, the last three count down ("3 s left"), and then the field
  says "Full. Let go to send", except over the cancel button. Sliding away still cancels. With large text the word "Cancel" gives way
  first, so the time never wraps. A tap where there is no walkie-talkie shows "Hold to record".
- **Nothing fails silently.** What went wrong with a picked photo, video or file or the microphone shows in a
  card above the field, and what is wrong with the camera in place of its picture, with "Open settings" where only the system settings help. A first private photo
  says "Connecting to …" while it waits, and returns above the field if that fails. "Tap to retry" is under what failed in every chat. What nobody on the mesh can take is not a
  failure in a public chat: like text, the mesh keeps it for those who come near, and its card stops loading.
- **Replying from a notification** that fails turns the notification into "Reply to alice not
  sent" with the text. It opens the chat, where the message can be sent again, or waits in the
  message field below what was typed there. The conversation stays unread.
- **Seen.** Sending anything, not only text, brings the chat to its end. The arrow that leads back
  there counts what others wrote since the newest message that was on screen (`countUnseenBelow`).
- **Who gets it.** The disc at the start of every message field (`ComposerReachButton`) shows who will
  read the message and how far it goes; a tap says it in words. Solid purple is public on the
  internet: the mesh for the bridge, a globe for a location channel, Place Feed's glyph for a post, an
  arrow for a reply. Grey stays nearby or within the group: a radio tower, `#` for a #channel, a
  megaphone for a notice, people for a private group. A private chat has a padlock, purple while it goes
  over the internet, and a clock while the person cannot be reached. It is purple for a mutual favorite
  nearby too, until the secure session with them stands, because Nostr carries the message until then.
  Red is a failed secure connection (the shackle is open) and an urgent notice. While the bridge is on,
  the menu of the mesh chat offers the choice between bridge and mesh only.
- **When that changes**, the disc stays and blends its colour. The old glyph shrinks away and the new one
  springs in after it; a padlock stays and only changes its colour, or opens. The way back from the
  internet to the mesh has to last a second first (`rememberSteadyReach`), so that someone at the edge of
  range does not make it flicker.
- **Channels with a password** cannot be written in yet. A card above the field says so from the start;
  the field stays, because commands still work.
- **Press.** Round buttons dip under the finger instead of showing a ripple. A ripple is always
  clipped to the shape it is in, never a bare rectangle.

## Mini apps

- The gamepad in the header of a private chat or group opens Apps. Those that come with BitChat stand on five
  shelves, two cards to a row: For two, Party games, Useful, Together and On your own. The shelf that fits the chat comes first,
  and chips at the top show one shelf alone. A private chat leaves out what takes three people. From font scale 1.3 up there is one card to a row.
- Below them is one card with the apps that were added, and a row to add an HTML file. A tap invites the chat and opens the app.
- The apps are paper too: flat colours, wood and card instead of gloss, pieces that glide and land, sounds
  made on the spot ([the kit](MINI_APPS_KIT.md)). In the dark their emoji stand on a light tile, because some are black.
- The header of an app ends with one sound switch for all apps. Options such as giving up, starting over or the
  currency are part of the page, where they belong. The main button is at the bottom of the screen.
- A size is part of the tool. It stays for whatever comes next, its slider shows it at work, and two fingers on the
  canvas change the same value. Changing what is already there is a tool of its own, with a frame and a handle.
- Nothing that arrives may take a control away from under a finger. The kit waits with `render` until a tap is over;
  sliders and what is being dragged are kept as they are.
- Nothing jumps. Every part has one place for good, buttons are disabled rather than removed, and what comes and goes
  keeps its room. The rules for a page are in the [design guidelines](MINI_APPS_KIT.md#design-guidelines).
- An invite is a raised ticket in the chat with the app's own emoji, its name and one line: how many have
  joined, "Something new", or what is missing. All of it is one target. The button says Join until we have been in.
- The app that was opened last in a chat is pinned under the chat's header, so nobody has to look for its invite: the same raised
  card with emoji, name and line, then Open and a cross (`PinnedMiniAppBar`). It stays put while the chat scrolls and after a restart.
  Leaving the app keeps it there, and opening another one replaces it. The cross only takes it away on this phone. The card then says
  "Chess closed" with Undo for ten seconds, in the same place, and the invite pins it again.
- An app fills the page under our header, which always names the app and says who is here. In a chat for
  two it says "Goes out once they're in reach" instead while neither the mesh nor the internet leads to the other person. The header is
  never covered, so what an app shows cannot pass for BitChat.
- Getting an app says where it comes from and what it cannot reach. When nobody who has it is around, the page says so and offers
  to try again. It also does after 15 seconds without any progress.
- Removing an added app asks first. From font scale 1.3 up, the button of a ticket moves below its text.
- Apps get the paper colours as CSS variables (`MINI_APPS_V1.md`), and change with the theme.

## Channels

- "Mesh" with its transport comes first, then one card with a row for each place around you, wider
  with every row. A row shows the level and the name of the place, or the geohash while the name is
  unknown, with share and bookmark buttons at the end. Sharing a neighborhood or smaller geohash
  (length 6 or more) warns first that an SMS invite discloses interest in that place; a `bitchat://geohash/…`
  link opens that location channel directly. A people count is shown only when there is one.
- **Teleport** opens the map. Its geohash is a text field, so a place can also be typed.
  Any other move of the map replaces the typed text, so the button always names the place shown.
- Place Feed is a row of this page, not a header button. Notices is one too, in the card of "Mesh",
  because it is about the same people.
- **No endless spinner.** A search for the location says after 15 seconds that it found nothing yet
  and offers "Try again" (`LocationSearchRow`). Without internet, Place Feed says "You're offline"
  instead of "Connecting…" (`Waiting.kt`).
- On the map, city names keep clear of each other, of every city dot, activity circle and control,
  of the crosshair and of the selected cell's frame: the more important city keeps its name. A name
  that has no room on the right of its dot goes to its left. The zoom buttons move up above the
  card where it would cover them.
- Activity circles merge and part as the map zooms, and fade at the edge of the globe. Dragging ticks once
  per cell.
- An area's activity on the map counts the smaller areas inside it, so a region is not "quiet" while
  one of its cities is busy.
- Times are words: `24 min`, `Disappears in 22 h`. The line under a name is sentence case in the sans;
  proof of work stays on it as `PoW 16`.
- The identity chip opens a menu with "Anonymous here" and "My public profile". One tap never
  switches identity.
- A post has one left edge: the identity dot, the line under the name, the text and the reactions
  start at the same point. Reactions are the chat's `ReactionChip`, sunken on the white card.
- Holding a post anywhere, also on a link, opens the menu behind its "⋯" (`Modifier.onHoldAnywhere`).
  Links open the browser, a loaded photo opens full screen, and "Copy text" is in the menu.
- Every place keeps its unsent post and every thread its unsent reply until they are sent, and a
  panic wipe clears them. What went wrong shows in a card above the field, in the feed and in a
  thread.
- The message field is the chat's: centred text, the same focus outline, a shadow nothing clips.
- Filters scroll clear of the sort button.

## Notices

- The page uses Place Feed's cards, menu, chips and field (`PostField`, `ChoiceChip`, `PostMenuButton`).
  What differs is that a notice has no thread, and that "Urgent" is a chip beside the lifetime.
- New notices are announced by one line under the header of the mesh chat, in semibold, with a red
  "Urgent" where it applies and a count from two on. It is there only until the page was opened.
- Hiding is a plain menu row. Blocking and deleting are red and ask first.

## Walkie-talkie

- `WalkieDeckColors.of(palette)` picks its materials. In Matrix it is lit hardware: a phosphor
  screen with scanlines, glass chips and a glowing key in the channel's colour.
- In Paper (`flatInstruments`) it is stationery: a plain `card`, a solid `action` chip and key, no
  glow and no rules on the screen. The key turns `accentRed` while you talk, the same red as a
  voice note recording in the message field.
- Names and statements use the sans in Paper; times and hints stay mono.
- The composer's microphone opens it: a tap opens the walkie-talkie, a hold records a voice note.
  The microphone fills with `accentOrange` while someone is talking live in the conversation, and
  with `accentRed` while it records. Recording shows "Cancel ›" beside the waveform; slide to it.
- Its header is the one every sheet has.
- **Tuner**: a rail of chips that snap to the middle with a tick each. It is locked while we are on air.
- **Screen**: one waveform with each speaker's colour and name. A cancelled take stays for a moment as a
  struck-through ghost. With nobody around it is a sweeping radar and the one thing to do next.
- **Key**: its whole panel is the target. The halo is the level and the ring the time left. Sliding out
  arms cancel. Sending releases a ripple, a failure shakes, and the outcome shows for a moment as a word.
- Mesh and private groups share the `action` colour, people keep their own. Anything but Mesh
  carries a padlock.

## Chat transcript

- Other people: `card` bubbles, 22dp corners tightening to 8dp where cards of one run meet; a name
  with a peer-colour dot above the first card of a run.
- You: `selfBubble` cards (`ink` in Paper, emerald/phosphor green in Matrix) with `onSelfBubble`
  text, aligned to the end.
- Files show a `File` outline in their type's colour beside the name and a `PDF · 180 KB` line.
- Labels under the last card of a run: the time and one mark. Its shape says the state: a clock while
  sending, one check when sent, two when delivered, two green ones when read. While a file is going
  out the label also shows how far along it is, `09:16 · 42%`, with the clock. A failed send drops out of
  `selfBubble` onto a plain `card` with a red hairline, and its label turns red and sends it again
  on tap: `⚠ NOT DELIVERED · TAP TO RETRY`. A failed check-in opens Crew Radar instead, because it
  has to go out with its status and a fresh position.
- System lines ("Joined the local mesh") are plain centred `inkMuted` text with no dot; a tap shows
  their time beneath, a long press offers Copy and nothing else.
- Mentions are coloured text in the person's colour. Only a mention of you also gets a soft rounded
  `accentOrange` background, drawn behind the text (`ROUNDED_HIGHLIGHT_TAG`) and kept inside the
  spaces around the name.
- `/hug` and `/slap` read as a centred line without a bubble. Only those exact sentences do, so
  nobody can write a line that looks like an announcement of the app.
- Times follow the phone's clock setting: `21:05` or `9:05 PM`.
- A private chat opens complete and at its newest message. Its history loads before the screen is
  pushed; a slow one leaves the page empty until it is all there, never showing a part of it. The
  messages stay in place while the page slides away.
- Leaving a chat goes back to where it was opened from: Messages, or the channel behind it.
- Holding a message opens the emoji bar and the menu beside it. The same hold can slide on to an emoji and
  pick it by letting go. Near the composer the conversation lifts, so the menu always fits below. Reactions
  tuck under the edge of the bubble and never widen it.
- Images are framed figures without a caption, and a thin progress bar while sending.
- **Full screen**, a photo names its sender and time at the bottom, and can be shared or saved. Two
  fingers or a double tap zoom. While zoomed in, one finger moves the photo, and turns the page only
  from its edge (`PhotoZoom`). Shared copies lie in the cache, which a panic wipe clears.
- **A file** opens on tap in whatever app handles it. "Save file" is in its menu.
- The menu of a message leads to "View profile" where the chat does not already.
- Day labels name today and yesterday. Older ones are a date: "Fri, Dec 18".
  A chat that begins today has no day label until a message from another day joins it.
- A message of up to six emoji is large and has no bubble.
- Names appear only where more than two people can write, never in a private chat.
- An empty chat says one thing: "No messages yet", or the person's avatar and name with "Say hi".
  Where the reader has to do something first, it says what: "No one on the mesh yet" goes on with how to
  change that and a button to the channels, and the walkie-talkie does the same in one line. It is
  set like every `PaperEmptyState`. Reactions whose message is gone do not count as messages.
- Typing `/` lists one plain line per command. A chosen command shows its next step. Commands that
  also have a button still work but are not listed.
- Voice notes: a round play button, a bar waveform, and a mono duration. One plays at a time in the
  whole app (`VoiceNotePlayback`). It plays on while the chat scrolls, and stops when the reader
  leaves the chat, records, or opens the walkie-talkie. A paused one goes on where it stopped.
- Links, names and channels inside a text are links for TalkBack too (`AnnotatedClickableText`
  marks them). Tapping a sender's name says "Mention …" there.
- Ecash is a perforated ticket. Internet media is a dashed placeholder that never loads on its own.
- Chrome floats: messages fade out behind the header (`headerFade`), and the composer is its
  own `composerSurface` pill with the transcript fading out above it. Neither bar draws a rule.
- Lists run behind the navigation bar and end with room for it. Only the top bar covers content,
  with the same fade.
- Work in progress (a handshake, Tor connecting) is a thin turning arc around its icon, never a
  glow.

## Tray, camera and video

- The composer's "+" opens a tray: a live camera tile beside `card` tiles for Gallery and Go live,
  with a line for File below. The tile grows into the camera without a second sheet. Gallery and File
  close the tray and open the phone's own pickers; what is picked waits above the field.
- The top of the camera names who gets the picture, in the words of the attachment card. That matters
  most for a live stream, which is seen at once and goes out as it stops.
- The tray is paper. The camera, the live viewer and the players are a `Darkroom`, like the photo
  viewer: black in every theme, translucent white controls, and accents from the night palette of the
  current style.
- One shutter does both. A tap takes a photo, a hold records and sliding to the lock keeps recording.
  In VIDEO a tap starts and stops. While held, its disc follows the finger toward the lock; hands-free
  it is a square that stops the recording. Without a camera it is dimmed.
- PHOTO and VIDEO are a `PaperSegmented` under the shutter, with no line of text below it.
- Video is private until the user says otherwise. "Live broadcast" is a switch on the picture that is
  off, and on only for who came by way of Go live; even then nothing goes out before the shutter is
  pressed. Switched on, it shows the quality above it, or why there will be a clip instead of a stream.
- The shutter is felt each time it does something: a photo, a start and a stop, also one at the time
  limit. So are the switches around it: mode, lens, quality and microphone.
- The backdrop around the picture is the scene, blurred. It follows the scene slowly and never pulses.
- A photo or a clip is looked at before it is kept. "Retake" goes back, the check puts it above the
  field, exactly where the shutter was. It is not the send arrow, because nothing is sent yet.
- A clip rests on its first picture until a tap plays it, over and over. Its timeline lies between it
  and the check; where there is too little room the picture gets smaller, never the check lower. The
  yellow frame (`TrimYellow`) holds what is kept: an end that is dragged shows its picture and its time
  in tenths, and stops one second from the other with a tick. Anywhere else moves the white playhead.
- On air is one strong red in every theme, the darkroom's `accentRed`: the frame around the picture,
  its glow, the shutter and the dot beside `LIVE`. On another person's stream the whole badge is red,
  also in the chat. Nothing else on a live picture is coloured until the signal gets weak: then the
  bars turn orange, then red, and the glow turns amber while the mesh is congested.
- Photo and video viewers close by pulling down: the picture shrinks and the black fades with the finger.
- A video in the chat is the same framed figure as a photo, with a play button and its length. While
  it is sent it has the photo's cancel button and a white progress bar. Its player names the sender
  and the time and can share and save, as the photo viewer does.
- Text on a picture sits on a dark pill. Times are mono; "Reconnecting…" is a sentence, so it is sans.
- Where video cannot be delivered (private groups, contacts off the mesh) the tray and the camera only
  offer photos. There is no disabled button to explain.
- In previews and replies a video is called "Video", as a photo is "Photo".

## Messages

- People and groups share one card: a group with a call for help, then pinned, then newest first. Favorites we have not
  written with follow in the same card; channels, people on the mesh and bridged people get a card each.
- Every row starts with a 44dp avatar slot, so names line up across the whole screen. People are
  round. Groups are a rounded square that shows their first four members, us last and in orange.
- Someone out of range has a grey avatar and a muted name. Green marks a mesh link, purple Nostr.
- Swipe toward the end to mark as read (ink on sunken), the other way to delete or leave (red).
  A long press offers the same actions, plus pin and mute.
- Deleting a chat happens at once and offers "Undo" for 10 seconds, or longer if Android asks for
  it. The offer survives a rotation or theme change. The chat's photos, voice notes and files are
  deleted when it ends. Leaving a group cannot be undone, so it asks. Leaving a channel
  deletes its messages, so it asks as well.
- An unread count is orange, or grey in a muted conversation.
- A preview names a photo or voice message in words, without an emoji, and times read as they do in
  the chat. A group goes by its plain name everywhere: `#` is for channels.
- "New group" is an ink pill that floats over the list and shrinks to its plus while scrolled.

## Still to check on a device

- Alert dialogs and the full-screen photo and QR views should inherit the platform's dialog animation.
  That was only confirmed in the libraries.
- The watch's photo viewer eases in. Whether it eases out depends on the system.
- The QR scanner's picture should come out from under a black cover once the camera delivers.
- Mini apps ran in Chromium with the app's own page script and policy, not yet on a phone.
- Dragging the map was only tried on an emulator.
- The watch's crew radar: how far the compass can be trusted, how soon a position is found outdoors and on
  the wrist, and what sharing for hours costs its battery.
