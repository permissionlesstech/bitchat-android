# Chess v1

Peer-to-peer chess over a private bitchat conversation. The packet format is
shared with iOS `ChessProtocol.swift`. Golden vectors live in
`app/src/test/java/com/bitchat/android/chess/ChessEngineTest.kt`.

## Wire format

A chess packet is an ordinary private text message whose whole content is:

```text
[BCCHESS:v1]<JSON>
```

Surrounding whitespace is ignored. Unknown `t` values are dropped. `g` is the
game id and is required.

| Key | Used by | Meaning |
| --- | --- | --- |
| `t` | all | Packet kind |
| `g` | all | Game id |
| `tc` | invite, rematch | Initial seconds |
| `inc` | invite, rematch | Increment seconds |
| `col` | invite | Challenger colour preference: `w`, `b`, or `r` |
| `elo` | invite, accept, rematch | Sender rating |
| `gms` | invite, accept | Games played |
| `pk` | invite, accept | Peak rating |
| `ply` | move, draw_offer, draw_accept, draw_decline | See ply rules |
| `u` | move | UCI move |
| `ms` | move | Sender remaining milliseconds after the move |
| `loser` | timeout | `w` or `b` |
| `ng` | rematch | New game id when the sender minted one. A rematch without `ng` derives a stable id from the retained message id and the wire payload |

Random colour hashes `g` with FNV-1a 32-bit. Even hash is White.

## Kinds and state

| `t` | Effect |
| --- | --- |
| `invite` | Creates an incoming challenge |
| `accept` | Starts the game |
| `decline` | Declines a pending challenge |
| `move` | Applies the next ply |
| `draw_offer` | Offers a draw at `ply` |
| `draw_accept` | Accepts a pending offer |
| `draw_decline` | Declines a pending offer |
| `resign` | Sender resigns |
| `timeout` | Sender reports that `loser` flagged |
| `rematch` | Challenges again from a finished game |

A move is accepted only when `ply` is the next ply and it is the sender's turn.
A draw offer is kept across later opponent moves until it is answered. Two
offers made at the same ply stay separate, so declining the first still leaves
the later reoffer open. A resignation that arrives before the matching accept
is held and applied once the game starts.

## Ply rules

- `draw_offer.ply` is the ply count when the offer was made.
- `draw_accept.ply` is the ply count when the recipient accepted. The offerer
  accepts it when that value is at least the offered ply.
- `draw_decline.ply` must equal the original offer ply.

## Terminal precedence

A local draw accept stays provisional. A later mating move, resignation, or
timeout from the opponent replaces that draw and rebuilds the rating from the
new result. Other terminal packets are ignored once a game is finished.

## Delivery

Chess packets use the same durable private-message path as chat. A packet that
cannot be admitted, or that later expires in the outbox, stays visible as a
failed Chess row and can be retried with the same message id. That retry
writes the row again before it routes the packet. After process
death, retained private history is replayed to rebuild pending challenges and
in-progress games without sending those packets again. Conversation retention
keeps those chess packets even after older chat rows are pruned. Inbound packets from a
blocked sender are skipped during that replay. Clock recovery uses the last
accept or move that actually applied, not a later draw offer or a rejected packet. A restored clock that has
already expired is finalized after that replay, so the timeout packet and
rating are recorded. Finished games rebuilt from history are then reconciled
with the rating journal.
