# The kit of the mini apps

The apps that come with BitChat are in `app/src/main/assets/mini_apps/`, one small HTML file each. What they
share is there once: `kit.css` and `kit.js` (look, sound, movement, turns, fair dice, scoreboards) and
`texts.tsv` (every text in every language). `MiniAppKit` puts the three into an app where it says `<!--kit-->`,
with only the texts that this app uses. What comes out is one HTML file as described in
[Mini apps v1](MINI_APPS_V1.md), so it is shared, hashed and opened like any other.

An app that someone writes for themselves does not need the kit. Nothing here is part of the protocol.

- [Adding an app](#adding-an-app)
- [A game in turns](#a-game-in-turns)
- [Something social](#something-social)
- [Something useful for a group](#something-useful-for-a-group)
- [A game to play alone](#a-game-to-play-alone)
- [Parts](#parts)
- [Texts](#texts)
- [Design guidelines](#design-guidelines)
- [What to look after](#what-to-look-after)

## Adding an app

1. Write `app/src/main/assets/mini_apps/<name>.html`. It starts like this:

   ```html
   <!doctype html>
   <title>Reversi</title>
   <meta name="description" content="Trap the other color between yours to turn it over">
   <meta name="bitchat-icon" content="⚫">
   <meta name="bitchat-players" content="2">
   <!--kit-->
   <style>…</style>
   <main><div id="board"></div><div id="words"><div id="status" role="status"></div><div id="hint"></div></div><div id="actions"></div></main>
   <script>…</script>
   ```

2. Put `<name>` on a shelf in `MiniAppShelf`. The first ones of a shelf are shown first.
3. Add its title, description and new texts to `texts.tsv`, in every language.
4. Go through the [design guidelines](#design-guidelines).
5. Run `MiniAppLibraryTest`. It checks the shelves, the texts, the size and that nothing is loaded from elsewhere.

Changing a file of the kit changes the hash of every app that comes with BitChat. Games that have begun go on:
the client keeps the last 16 of these apps that were opened, as they were.

## A game in turns

`Game({ … })` takes care of who sits where, whose turn it is, rounds, scores, "Play again", giving up,
practice against the phone and the status line. In a private chat a game for two starts at once. In a
group people take a seat with "Play".

| Given | What it is |
|---|---|
| `seats` | `2`, or `[2, 6]` for any number between |
| `setup({ n, players, random, round })` | The state at the start. It has `turn`, a seat from 0, unless `isFree` |
| `play(state, move, seat, { random, players, secret })` | Changes the state, or returns `false` if the rules forbid the move |
| `result(state)` | `null`, or `{ winner }` with a seat, a list of seats or `-1` for a draw. `why` and `text` say more |
| `render(view)` | Shows it. `view` has `state`, `seat`, `isMine`, `isOver`, `isNew`, `isStart`, `last` and `players` |
| `moves(state, seat)`, `rate(state, seat)` | Every allowed move, and how good a position is. With both the phone can play |
| `bot(state, seat, random)` | A move of the phone, where looking ahead does not fit |
| `isFree`, `canAct(state, seat)` | For games without turns, and who can act now |
| `hasDice` | Makes `random` in `play` something nobody can choose, see below |
| `status`, `hint`, `points`, `isOut`, `buttons`, `sound`, `colors`, `takes` | The rest of the page. `takes(view)` is how long a shot flies before anyone is told how it went |

`Game` returns `{ move, show, … }`. Send a move with `match.move(anything)`.

**`play` must be strict and always the same.** It runs on every phone, also for moves of people who changed
their copy. Check types and ranges with `isInt`. Take chance only from `random` and never look at the
clock, the screen or `Math.random()`.

**Dice.** With `hasDice` every message shows a secret, and each is the hash of the next one. The first message of
a person therefore fixes all of theirs. A roll follows from their next secret, from one that somebody else has shown
after that first message, and from everything played so far. So nobody can choose a roll, and nobody can roll before
someone else has opened the app. Only the first secret since the last move counts, so none can be skipped.
Whoever shows one that does not fit is out for good. A changed copy can still see its own next rolls early.

**Hidden things.** What is sent is on every phone, whatever the page shows. In guessing games such as Draw and guess
or Two truths, a changed copy could show the answer. Where that matters, send a hash first, as Rock paper scissors does.

## Something social

`Shared({ init, apply, render })` is the smaller sibling, for walls, lists and pets:

```js
const shared = Shared({
  init: () => ({ items: [] }),
  apply(state, data, from) { if (data.k === 'add' && typeof data.t === 'string') state.items.push(data.t.slice(0, 80)); },
  render(state) { … }
});
send({ k: 'add', t: 'Milk' });
```

The state is made from the messages alone. If one turns up late it is all computed again, so `apply` has
the same duties as `play`. Use `live(data)` for what may get lost, such as a line while it is drawn.
It does not go over the internet. If nothing else arrives in its place, call `needsNearby()` too, which says so once.

## Something useful for a group

A vote, a bill or a plan is a list that everyone adds to. These apps use `Shared` and all have the same page:

```html
<main class="tool"><div class="list"></div><div id="actions"></div></main>
```

Only `.list` scrolls. The one main button below it stays where it is, however long the list gets.
Things are cards, or `.line`s in a `.card.lines`. Adding something and its details open in a `sheet`.

- Give each thing an ID with `newId()` when it is sent, and refer to it by that ID. A position in the list is not the
  same on every phone while messages are still on their way.
- A message says what is true from now on, such as `{ poll, v: [2] }` for everything that somebody has chosen, not
  "one more". Sent twice or late, it still means the same.
- Only its author, or whoever shared the app (`bitchat.host`), can close or remove a thing. Check that in `apply`,
  not only by hiding the button.
- Money is a whole number of hundredths. Shares have to add up to the sum: what does not divide goes to the first ones.
- A day is text such as `2026-08-24`, so it is the same day for everyone. Phones do not agree on the time.
- Someone who is not in the chat is a plus and their name, `+Lin`. `peopleChips(chosen, { guests: true })` adds them.
- Everything is signed and everyone can read it. Do not call a vote anonymous. What only one person may read has to be
  encrypted to them, as `secret-draw.html` does.

| Part | For |
|---|---|
| `nothing(title, text, sign)` | What an empty list shows |
| `field(hint)`, `moneyField(hint)`, `cents(text)`, `money(n)` | Typing and showing words and amounts |
| `tabs(options, chosen, onpick)`, `stepper(value, low, high, onchange)` | One of a few, and a small number |
| `peopleChips(chosen, …)`, `faces(ids)` | Choosing people, and showing a few of them |
| `calendar(days, …)`, `dayTile(day)`, `dayText(day)`, `dayFromNow(days)` | Choosing and showing days, in the reader's language |
| `caption(text)`, `binButton(onclick)` | A line above a part, and removing something with two taps |
| `isWritten(x, max)`, `isPerson(x)`, `isDay(x)` | Checking in `apply` what others have sent |

## A game to play alone

`Scores({ low, day })` keeps the best of everyone in the chat. `actions(…)` puts a button with
a cup next to the others, which opens the list. Call
`scores.post(value)` when a game ends. With `day: true` everyone has the same puzzle that day, from
`Random('name|' + dayKey())`, and the list starts anew the next.

`Store.get(key, otherwise)` and `Store.set(key, value)` keep something on this phone.

## Parts

| Part | For |
|---|---|
| `el('button.pill', { onclick }, 'Play')` | Making elements. Text is always text, never HTML |
| `Board(node, { cols, rows, tap })` | Cells to tap and pieces that glide, pop in and fade out |
| `Stage(canvas, { aspect, draw })` | A sharp canvas, drawn when needed or all the time with `isLive` |
| `Pad(node, { onLine })` | Paper to draw on, with paints and widths. `sketch(lines)` shows a drawing at any size |
| `onDrag`, `onSwipe` | Fingers, mouse and arrow keys |
| `die(n)`, `face(id)`, `stats([[label, value]])` | A die, someone's circle in their own colour, the numbers on top |
| `setShown(node, isShown)` | Shows or takes away a part that keeps its place |
| `actions(…)` | The buttons at the bottom of the page |
| `sheet(title, fill, onClose)`, `ask(title, { onDone })`, `sureButton(…)`, `toast(text)` | Sheets, a line of text, buttons that ask first, a short word |
| `play('place')`, `tone(…)`, `hiss(…)`, `buzz()` | Sounds made on the spot, and a buzz |
| `confetti()` | For whoever has won |
| `Random(seed)` | The same numbers from the same seed everywhere |

## Texts

Wrap every text in `t('…')`, or put it into `data-t="…"`. The English text is the key. `{0}` is a name or number:
`t('{0} won', name)`. A text that only a variable holds is listed in a comment, `// texts: Rock | Paper | Scissors`,
because `MiniAppKit` finds the texts by reading the code.

`texts.tsv` has one row for each text and one column for each language, split by tabs. The first row names the
languages. A text must not contain `|`. Use a text that is there before adding one.

## Design guidelines

These apps sit inside a chat and are used for a minute, with one thumb, often by people who have never seen them.

### Nothing jumps

A page is laid out once. After that only the game itself moves, never what is around it: somebody is about to tap there.

- **Each part has one place for good.** From top to bottom: people or numbers, the game, the words, the main button
  (`#actions`), which the kit puts at the bottom. Do not centre the page vertically around parts that come and go.
- **Take a part away with `setShown(node, false)`**, not with `hidden` or by removing it. It leaves an empty place of
  the same size.
- **Parts that take turns share one place.** Put them into a `.swap`, which is as large as its largest part:
  `<div class="swap"><div id="keys"></div><div id="actions"></div></div>`.
- **Disable a button that is not possible right now** instead of removing it. "Roll", "Guess" and "Pass" stay where they
  are while the others play. `add('Roll', false)` in `buttons` does that.
- **Keep room for what will be said.** `#words` is as high as a line and two short ones, also while it is silent. A list
  that will have a row for each person has all of its rows from the start, empty ones pale.
- **Lists that grow come last**, or scroll by themselves. The main button stays at the
  bottom of the screen, and a longer page scrolls below it.
- **A button does not change its size.** `sureButton` is as wide as the longer of its two texts. Numbers that change
  are `font-variant-numeric: tabular-nums`.
- **The keyboard covers the page but does not squeeze it.** Measure heights with `calc(50 * var(--vh))`, not `50vh`.
  Only while somebody writes into a field on the page itself, `.typing` is set and the rows on top make room. What they
  write about, such as a drawing, has to stay in sight: give it a size for `.typing`.
- **The text of a phone may be larger.** A height in pixels does not grow with it, so leave room, and let `#words` keep
  its lines.
- Things may glide to a new place in the game (`Board` does). They do not change places while somebody taps them: a
  list sorts itself anew when it is opened, not with every heart it gets.

### One screen

- A game fits one screen of 360 × 640 pixels without scrolling, with everything needed to play it. `--room` is the height
  that is left for the game itself: `width: min(100%, calc(var(--room) * 0.8))`.
- One main button (`.pill`) at the bottom, as wide as the page, where the rest of BitChat has it. At most one more next
  to it (`.pill.soft`).
- There is no menu and no row for options. Each option is where its subject is: the currency next to the amount, removing
  what is done at the end of the list. Giving up or starting over is a softer button in the row of the main one. What
  cannot be undone asks first with `sureButton`. If something else is in that row, `render` can move `view.leave`.
- Back closes an open `sheet` first.
- The sound switch is in the header of BitChat, one for all apps.
- The first look says what to do: one line below the title, no manual, no tour. It goes once the first move is made.
- An empty list says what it is for and shows how to begin.

### Every tap answers

- Something changes at once: the piece lifts, the button sinks, a sound. Do not wait for the message to go out.
- If something is not allowed, show why: shake it, `play('no')`, or a `toast` of a few words. Never do nothing.
- What cannot be undone, or clears something for others, asks with `sureButton`. Nothing else asks.
- It is always clear whose turn it is: the name has a frame, and the words say so.

### Look

- Colours come from the variables of the kit, so dark mode and the themes work. Keep to one or two strong colours per
  app. Words have a contrast of at least 4.5 to 1 against what is behind them.
- Text is 14 pixels or larger. Three sizes are enough on one page.
- Space in steps of 4. What belongs together stands closer than what does not.
- Movement takes 0.15 to 0.4 seconds, starts from what was tapped, and only one thing at a time asks for attention.
  Confetti is for winning.

### Words

- Buttons say what they do: "Add a bill", not "OK". A word or two. German and Tamil need twice the room.
- Words for a stranger: "Your turn", not "Awaiting input". No exclamation marks except for joy.

### Try it

- With 2, 4 and 6 people, a long name, an empty and a full list.
- At 360 × 640 and at 412 × 860, light and dark, in German and in Arabic.
- Play a whole round and watch only the main button: it must not move. In the console of a browser
  this lists whatever does:

  ```js
  new PerformanceObserver((list) => list.getEntries().forEach((e) => e.sources.forEach((s) =>
    console.log(s.node, s.previousRect.y, '→', s.currentRect.y)))).observe({ type: 'layout-shift', buffered: true });
  ```

## What to look after

- Everything to tap is 48 pixels or more, except the cells of a board. The page works 360 pixels wide,
  in the dark, and from right to left. Boards stay `direction: ltr`.
- Movement stops for people who asked for less of it (`isCalm`).
- Colour is never the only sign. Pieces that differ in colour also differ in shape or brightness.
- One message for one act: a stroke, a move, a word. Bluetooth is slow, and a session holds 5,000 messages.
- What clears something for everyone asks first.
