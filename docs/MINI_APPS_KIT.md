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
- [A game to play alone](#a-game-to-play-alone)
- [Parts](#parts)
- [Texts](#texts)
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
   <main><div id="board"></div><div id="status" role="status"></div><div id="hint"></div><div id="actions"></div></main>
   <script>…</script>
   ```

2. Put `<name>` on a shelf in `MiniAppShelf`. The first ones of a shelf are shown first.
3. Add its title, description and new texts to `texts.tsv`, in every language.
4. Run `MiniAppLibraryTest`. It checks the shelves, the texts, the size and that nothing is loaded from elsewhere.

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

**Dice.** With `hasDice` every message shows a secret whose hash was in that person's message before. The roll
follows from it and from everything played so far, so it is fixed before anyone knows it. Someone whose
secret does not fit their hash is passed over for that message.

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

## A game to play alone

`Scores($('#scores'), { low, day })` is a list with the best of everyone in the chat. Call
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
| `sheet(title, fill)`, `ask(title, { onDone })`, `sureButton(…)`, `toast(text)` | Sheets, a line of text, buttons that ask first, a short word |
| `play('place')`, `tone(…)`, `hiss(…)`, `buzz()` | Sounds made on the spot, and a buzz |
| `confetti()` | For whoever has won |
| `Random(seed)` | The same numbers from the same seed everywhere |

## Texts

Wrap every text in `t('…')`, or put it into `data-t="…"`. The English text is the key. `{0}` is a name or number:
`t('{0} won', name)`. A text that only a variable holds is listed in a comment, `// texts: Rock | Paper | Scissors`,
because `MiniAppKit` finds the texts by reading the code.

`texts.tsv` has one row for each text and one column for each language, split by tabs. The first row names the
languages. A text must not contain `|`. Use a text that is there before adding one.

## What to look after

- Everything to tap is 48 pixels or more, except the cells of a board. The page works 360 pixels wide,
  in the dark, and from right to left. Boards stay `direction: ltr`.
- Movement is short and stops for people who asked for less of it (`isCalm`).
- Colour is never the only sign. Pieces that differ in colour also differ in shape or brightness.
- One message for one act: a stroke, a move, a word. Bluetooth is slow, and a session holds 5,000 messages.
- What clears something for everyone asks first.
