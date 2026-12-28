package com.bitchat.android.games.builtin

import com.bitchat.android.games.GameCapability
import com.bitchat.android.games.GameFairnessModel
import com.bitchat.android.games.GameHashUtil
import com.bitchat.android.games.GameManifest
import com.bitchat.android.games.GameMode
import com.bitchat.android.games.GamePackage

/**
 * Default bundled starter games shipped with BitChat.
 *
 * Every built-in game runs as a real `bitchat-js-v1` deterministic script through the
 * exact same [com.bitchat.android.games.engine.SandboxedJsEngine] used for third-party
 * Nostr scripts.
 */
object BuiltInGames {

    private const val BUILT_IN_EPOCH_SEC = 1_766_918_400L

    val all: List<GamePackage> by lazy {
        listOf(
            buildPackage(
                slug = "chess",
                name = "Chess",
                summary = "Classic 8x8 chess over BLE mesh, pass-and-play, or solo vs. bot.",
                version = "1.0.0",
                modes = listOf(GameMode.MPM_1V1, GameMode.PASS_AND_PLAY, GameMode.SOLO),
                minPlayers = 1,
                maxPlayers = 2,
                capabilities = setOf(GameCapability.MESH_1V1),
                fairness = GameFairnessModel.DETERMINISTIC,
                iconPack = "chess",
                source = CHESS_SCRIPT
            ),
            buildPackage(
                slug = "liars-dice",
                name = "Liar's Dice",
                summary = "Bluff and challenge secret dice cups with Commit-Reveal fairness.",
                version = "1.0.0",
                modes = listOf(GameMode.MPM_ROOM, GameMode.PASS_AND_PLAY),
                minPlayers = 2,
                maxPlayers = 6,
                capabilities = setOf(GameCapability.MESH_ROOM, GameCapability.COMMIT_REVEAL),
                fairness = GameFairnessModel.COMMIT_REVEAL,
                iconPack = "dice",
                source = LIARS_DICE_SCRIPT
            ),
            buildPackage(
                slug = "mesh-hot-potato",
                name = "Mesh Hot Potato",
                summary = "Pass a hidden-fuse packet across real BLE hops before it bursts.",
                version = "1.0.0",
                modes = listOf(GameMode.MPM_MESH_NATIVE, GameMode.PASS_AND_PLAY),
                minPlayers = 2,
                maxPlayers = 8,
                capabilities = setOf(
                    GameCapability.MESH_ROOM,
                    GameCapability.MESH_HOPS,
                    GameCapability.COMMIT_REVEAL
                ),
                fairness = GameFairnessModel.COMMIT_REVEAL,
                iconPack = "potato",
                source = HOT_POTATO_SCRIPT
            ),
            buildPackage(
                slug = "signal-foxhunt",
                name = "Signal Foxhunt",
                summary = "Track the hidden radio beacon using quantized Near/Warm/Far BLE bands.",
                version = "1.0.0",
                modes = listOf(GameMode.MPM_MESH_NATIVE),
                minPlayers = 2,
                maxPlayers = 8,
                capabilities = setOf(
                    GameCapability.MESH_ROOM,
                    GameCapability.MESH_PROXIMITY,
                    GameCapability.MESH_HOPS
                ),
                fairness = GameFairnessModel.DETERMINISTIC,
                iconPack = "radar",
                source = SIGNAL_FOXHUNT_SCRIPT
            ),
            buildPackage(
                slug = "2048-paper",
                name = "2048 Paper",
                summary = "Offline single-player sliding-tile puzzle. Non-MPM solo showcase.",
                version = "1.0.0",
                modes = listOf(GameMode.SOLO),
                minPlayers = 1,
                maxPlayers = 1,
                capabilities = emptySet(),
                fairness = GameFairnessModel.DETERMINISTIC,
                iconPack = "grid",
                source = GAME_2048_SCRIPT
            )
        )
    }

    val builtInHashes: Set<String> by lazy { all.map { it.manifest.sha256Hex }.toSet() }

    fun bySlug(slug: String): GamePackage? = all.find { it.manifest.slug == slug }

    private fun buildPackage(
        slug: String,
        name: String,
        summary: String,
        version: String,
        modes: List<GameMode>,
        minPlayers: Int,
        maxPlayers: Int,
        capabilities: Set<GameCapability>,
        fairness: GameFairnessModel,
        iconPack: String,
        source: String
    ): GamePackage {
        val clean = source.trimIndent()
        val sha = GameHashUtil.sha256Hex(clean)
        return GamePackage(
            manifest = GameManifest(
                slug = slug,
                name = name,
                summary = summary,
                version = version,
                modes = modes,
                minPlayers = minPlayers,
                maxPlayers = maxPlayers,
                capabilities = capabilities,
                fairness = fairness,
                iconPack = iconPack,
                authorPubkeyHex = GameManifest.BUILT_IN_AUTHOR,
                sha256Hex = sha,
                createdAtSec = BUILT_IN_EPOCH_SEC
            ),
            scriptSource = clean,
            rawNostrEventJson = null,
            isBuiltIn = true
        )
    }

    // =============================================================================================
    // 1. CHESS (MPM 1v1 + Pass & Play + Solo vs Bot)
    // =============================================================================================
    private const val CHESS_SCRIPT = $$"""
function initialBoard() {
  return [
    ["r","n","b","q","k","b","n","r"],
    ["p","p","p","p","p","p","p","p"],
    ["","","","","","","",""],
    ["","","","","","","",""],
    ["","","","","","","",""],
    ["","","","","","","",""],
    ["P","P","P","P","P","P","P","P"],
    ["R","N","B","Q","K","B","N","R"]
  ];
}

function pieceColor(p) {
  if (!p) return null;
  return p === p.toUpperCase() ? "w" : "b";
}

function cloneBoard(b) {
  return b.map(row => row.slice());
}

function inBounds(r, c) {
  return r >= 0 && r < 8 && c >= 0 && c < 8;
}

function squareName(r, c) {
  const files = "abcdefgh";
  return files[c] + (8 - r);
}

function isAttacked(board, tr, tc, byColor) {
  // Pawn attacks
  const pawnDir = byColor === "w" ? 1 : -1;
  const pawnChar = byColor === "w" ? "P" : "p";
  for (const dc of [-1, 1]) {
    const pr = tr + pawnDir;
    const pc = tc + dc;
    if (inBounds(pr, pc) && board[pr][pc] === pawnChar) return true;
  }
  // Knight attacks
  const knightChar = byColor === "w" ? "N" : "n";
  const kMoves = [[-2,-1],[-2,1],[-1,-2],[-1,2],[1,-2],[1,2],[2,-1],[2,1]];
  for (const [dr, dc] of kMoves) {
    const nr = tr + dr, nc = tc + dc;
    if (inBounds(nr, nc) && board[nr][nc] === knightChar) return true;
  }
  // King attacks
  const kingChar = byColor === "w" ? "K" : "k";
  for (let dr = -1; dr <= 1; dr++) {
    for (let dc = -1; dc <= 1; dc++) {
      if (dr === 0 && dc === 0) continue;
      const kr = tr + dr, kc = tc + dc;
      if (inBounds(kr, kc) && board[kr][kc] === kingChar) return true;
    }
  }
  // Orthogonal (rook / queen)
  const rookChar = byColor === "w" ? "R" : "r";
  const queenChar = byColor === "w" ? "Q" : "q";
  for (const [dr, dc] of [[-1,0],[1,0],[0,-1],[0,1]]) {
    let r = tr + dr, c = tc + dc;
    while (inBounds(r, c)) {
      const p = board[r][c];
      if (p) {
        if (p === rookChar || p === queenChar) return true;
        break;
      }
      r += dr; c += dc;
    }
  }
  // Diagonal (bishop / queen)
  const bishopChar = byColor === "w" ? "B" : "b";
  for (const [dr, dc] of [[-1,-1],[-1,1],[1,-1],[1,1]]) {
    let r = tr + dr, c = tc + dc;
    while (inBounds(r, c)) {
      const p = board[r][c];
      if (p) {
        if (p === bishopChar || p === queenChar) return true;
        break;
      }
      r += dr; c += dc;
    }
  }
  return false;
}

function findKing(board, color) {
  const target = color === "w" ? "K" : "k";
  for (let r = 0; r < 8; r++) {
    for (let c = 0; c < 8; c++) {
      if (board[r][c] === target) return [r, c];
    }
  }
  return null;
}

function inCheck(board, color) {
  const king = findKing(board, color);
  if (!king) return true;
  return isAttacked(board, king[0], king[1], color === "w" ? "b" : "w");
}

function applyRawMove(board, fr, fc, tr, tc) {
  const nb = cloneBoard(board);
  let p = nb[fr][fc];
  nb[fr][fc] = "";
  // Auto-queen promotion
  if (p === "P" && tr === 0) p = "Q";
  if (p === "p" && tr === 7) p = "q";
  // Castling rook shift
  if ((p === "K" || p === "k") && Math.abs(tc - fc) === 2) {
    if (tc === 6) { nb[fr][5] = nb[fr][7]; nb[fr][7] = ""; }
    if (tc === 2) { nb[fr][3] = nb[fr][0]; nb[fr][0] = ""; }
  }
  nb[tr][tc] = p;
  return nb;
}

function legalMovesFrom(board, r, c, castling) {
  const p = board[r][c];
  const color = pieceColor(p);
  if (!color) return [];
  const opp = color === "w" ? "b" : "w";
  const type = p.toLowerCase();
  const raw = [];

  if (type === "p") {
    const dir = color === "w" ? -1 : 1;
    const startRow = color === "w" ? 6 : 1;
    if (inBounds(r + dir, c) && !board[r + dir][c]) {
      raw.push([r + dir, c]);
      if (r === startRow && !board[r + dir * 2][c]) raw.push([r + dir * 2, c]);
    }
    for (const dc of [-1, 1]) {
      const nr = r + dir, nc = c + dc;
      if (inBounds(nr, nc) && pieceColor(board[nr][nc]) === opp) raw.push([nr, nc]);
    }
  } else if (type === "n") {
    for (const [dr, dc] of [[-2,-1],[-2,1],[-1,-2],[-1,2],[1,-2],[1,2],[2,-1],[2,1]]) {
      const nr = r + dr, nc = c + dc;
      if (inBounds(nr, nc) && pieceColor(board[nr][nc]) !== color) raw.push([nr, nc]);
    }
  } else if (type === "b" || type === "r" || type === "q") {
    const dirs = [];
    if (type === "b" || type === "q") dirs.push([-1,-1],[-1,1],[1,-1],[1,1]);
    if (type === "r" || type === "q") dirs.push([-1,0],[1,0],[0,-1],[0,1]);
    for (const [dr, dc] of dirs) {
      let nr = r + dr, nc = c + dc;
      while (inBounds(nr, nc)) {
        const destColor = pieceColor(board[nr][nc]);
        if (!destColor) {
          raw.push([nr, nc]);
        } else {
          if (destColor === opp) raw.push([nr, nc]);
          break;
        }
        nr += dr; nc += dc;
      }
    }
  } else if (type === "k") {
    for (let dr = -1; dr <= 1; dr++) {
      for (let dc = -1; dc <= 1; dc++) {
        if (dr === 0 && dc === 0) continue;
        const nr = r + dr, nc = c + dc;
        if (inBounds(nr, nc) && pieceColor(board[nr][nc]) !== color) raw.push([nr, nc]);
      }
    }
    // Castling
    if (!inCheck(board, color)) {
      const homeRow = color === "w" ? 7 : 0;
      const rookChar = color === "w" ? "R" : "r";
      const kRight = color === "w" ? castling.K : castling.k;
      const qRight = color === "w" ? castling.Q : castling.q;
      if (r === homeRow && c === 4 && kRight && board[homeRow][7] === rookChar && !board[homeRow][5] && !board[homeRow][6]) {
        if (!isAttacked(board, homeRow, 5, opp) && !isAttacked(board, homeRow, 6, opp)) {
          raw.push([homeRow, 6]);
        }
      }
      if (r === homeRow && c === 4 && qRight && board[homeRow][0] === rookChar && !board[homeRow][3] && !board[homeRow][2] && !board[homeRow][1]) {
        if (!isAttacked(board, homeRow, 3, opp) && !isAttacked(board, homeRow, 2, opp)) {
          raw.push([homeRow, 2]);
        }
      }
    }
  }

  return raw.filter(([tr, tc]) => !inCheck(applyRawMove(board, r, c, tr, tc), color));
}

function allLegalMoves(board, color, castling) {
  const moves = [];
  for (let r = 0; r < 8; r++) {
    for (let c = 0; c < 8; c++) {
      if (pieceColor(board[r][c]) === color) {
        for (const [tr, tc] of legalMovesFrom(board, r, c, castling)) {
          moves.push({ fr: r, fc: c, tr, tc });
        }
      }
    }
  }
  return moves;
}

function pieceValue(p) {
  const t = (p || "").toLowerCase();
  if (t === "p") return 10;
  if (t === "n" || t === "b") return 32;
  if (t === "r") return 50;
  if (t === "q") return 90;
  if (t === "k") return 900;
  return 0;
}

function commitChessMove(state, fr, fc, tr, tc) {
  const p = state.board[fr][fc];
  const captured = state.board[tr][tc];
  const nb = applyRawMove(state.board, fr, fc, tr, tc);
  const castling = { ...state.castling };
  if (p === "K") { castling.K = false; castling.Q = false; }
  if (p === "k") { castling.k = false; castling.q = false; }
  if (fr === 7 && fc === 7 || tr === 7 && tc === 7) castling.K = false;
  if (fr === 7 && fc === 0 || tr === 7 && tc === 0) castling.Q = false;
  if (fr === 0 && fc === 7 || tr === 0 && tc === 7) castling.k = false;
  if (fr === 0 && fc === 0 || tr === 0 && tc === 0) castling.q = false;

  const nextTurn = state.turn === "w" ? "b" : "w";
  const nextMoves = allLegalMoves(nb, nextTurn, castling);
  const check = inCheck(nb, nextTurn);
  let status = "playing";
  let winner = null;
  if (nextMoves.length === 0) {
    if (check) { status = "checkmate"; winner = state.turn; }
    else { status = "stalemate"; winner = "draw"; }
  }
  const isCastle = (p === "K" || p === "k") && Math.abs(tc - fc) === 2;
  const sym = p.toUpperCase() === "P" ? "" : p.toUpperCase();
  const capMark = captured ? "x" : "-";
  const suffix = status === "checkmate" ? "#" : (check ? "+" : "");
  const notation = isCastle
    ? `${state.moveCount + 1}. ${tc === 6 ? "O-O" : "O-O-O"}${suffix}`
    : `${state.moveCount + 1}. ${sym}${squareName(fr, fc)}${capMark}${squareName(tr, tc)}${suffix}`;

  let sound = "chess_move";
  if (status === "checkmate" || status === "stalemate") sound = "chess_game_over";
  else if (check) sound = "chess_check";
  else if (isCastle) sound = "chess_castle";
  else if (captured) sound = "chess_capture";

  return {
    ...state,
    board: nb,
    turn: nextTurn,
    castling,
    selected: null,
    lastMove: { fr, fc, tr, tc },
    lastSound: sound,
    moveCount: state.moveCount + 1,
    status,
    winner,
    log: [notation, ...state.log].slice(0, 30)
  };
}

function init(ctx) {
  const players = ctx.players || [];
  return {
    board: initialBoard(),
    turn: "w",
    mode: ctx.mode || "mpm_1v1",
    whiteToken: players[0]?.token || "p1",
    blackToken: players[1]?.token || "p2",
    castling: { K: true, Q: true, k: true, q: true },
    selected: null,
    lastMove: null,
    moveCount: 0,
    status: "playing",
    winner: null,
    log: []
  };
}

function reduce(state, event, ctx) {
  if (!event || !event.type) return { state, effects: [] };
  if (event.type === "resign" && state.status === "playing") {
    const loserColor = (event.actor === state.whiteToken) ? "w" : "b";
    const winner = loserColor === "w" ? "b" : "w";
    return {
      state: {
        ...state,
        status: "resigned",
        winner,
        selected: null,
        log: [`${loserColor === "w" ? "White" : "Black"} resigned`, ...state.log].slice(0, 30)
      },
      effects: [{ type: "sound", id: "chess_game_over" }]
    };
  }
  if (state.status !== "playing") return { state, effects: [] };

  if (event.type === "select") {
    const r = event.r, c = event.c;
    if (!inBounds(r, c)) return { state, effects: [] };
    if (state.selected && state.selected.r === r && state.selected.c === c) {
      return { state: { ...state, selected: null }, effects: [] };
    }
    if (pieceColor(state.board[r][c]) === state.turn) {
      return { state: { ...state, selected: { r, c } }, effects: [{ type: "sound", id: "chess_select" }] };
    }
    return { state: { ...state, selected: null }, effects: [] };
  }

  if (event.type === "move") {
    const expectedActor = state.turn === "w" ? state.whiteToken : state.blackToken;
    if (state.mode === "mpm_1v1" && event.actor && event.actor !== expectedActor) {
      return { state, effects: [] };
    }
    const { fr, fc, tr, tc } = event;
    if (!inBounds(fr, fc) || !inBounds(tr, tc)) return { state, effects: [] };
    if (pieceColor(state.board[fr][fc]) !== state.turn) return { state, effects: [] };
    const legal = legalMovesFrom(state.board, fr, fc, state.castling);
    if (!legal.some(([lr, lc]) => lr === tr && lc === tc)) return { state, effects: [] };

    let next = commitChessMove(state, fr, fc, tr, tc);
    const effects = [{ type: "sound", id: next.lastSound || "chess_move" }];

    // Deterministic local bot response in solo mode
    if (next.mode === "solo" && next.status === "playing" && next.turn === "b") {
      const botMoves = allLegalMoves(next.board, "b", next.castling);
      if (botMoves.length > 0) {
        let bestScore = -99999;
        let bestMoves = [];
        for (const m of botMoves) {
          const capVal = pieceValue(next.board[m.tr][m.tc]);
          const centerBonus = (m.tr >= 2 && m.tr <= 5 && m.tc >= 2 && m.tc <= 5) ? 3 : 0;
          const nb = applyRawMove(next.board, m.fr, m.fc, m.tr, m.tc);
          const checkBonus = inCheck(nb, "w") ? 6 : 0;
          const score = capVal * 10 + centerBonus + checkBonus;
          if (score > bestScore) { bestScore = score; bestMoves = [m]; }
          else if (score === bestScore) { bestMoves.push(m); }
        }
        const pick = bestMoves[ctx.rng.nextInt(bestMoves.length)];
        next = commitChessMove(next, pick.fr, pick.fc, pick.tr, pick.tc);
        effects.push({ type: "sound", id: next.lastSound || "chess_move", delayMs: 180 });
      }
    }
    return { state: next, effects };
  }

  return { state, effects: [] };
}

function render(state, ctx) {
  const me = ctx.localPlayerToken || "p1";
  const myColor = state.mode === "mpm_1v1" ? (me === state.whiteToken ? "w" : "b") : state.turn;
  const isMyTurn = state.status === "playing" && (state.mode !== "mpm_1v1" || state.turn === myColor);
  const flip = state.mode === "mpm_1v1" && myColor === "b";

  const legalTargets = {};
  const homeRow = state.turn === "w" ? 7 : 0;
  const kingLegal = isMyTurn && pieceColor(state.board[homeRow][4]) === state.turn &&
    (state.board[homeRow][4] === "K" || state.board[homeRow][4] === "k")
    ? legalMovesFrom(state.board, homeRow, 4, state.castling)
    : [];
  const canCastleKing = kingLegal.some(([lr, lc]) => lr === homeRow && lc === 6);
  const canCastleQueen = kingLegal.some(([lr, lc]) => lr === homeRow && lc === 2);
  const selectedIsKing = !!(state.selected && state.selected.r === homeRow && state.selected.c === 4 &&
    (state.board[homeRow][4] === "K" || state.board[homeRow][4] === "k"));

  if (isMyTurn && state.selected) {
    for (const [tr, tc] of legalMovesFrom(state.board, state.selected.r, state.selected.c, state.castling)) {
      legalTargets[`${tr},${tc}`] = true;
    }
  }

  const checkKing = inCheck(state.board, state.turn) ? findKing(state.board, state.turn) : null;
  const cells = [];
  for (let vr = 0; vr < 8; vr++) {
    for (let vc = 0; vc < 8; vc++) {
      const r = flip ? 7 - vr : vr;
      const c = flip ? 7 - vc : vc;
      const p = state.board[r][c];
      const key = `${r},${c}`;
      const isSelected = state.selected && state.selected.r === r && state.selected.c === c;
      const isTarget = !!legalTargets[key];
      const isCastleRookTarget = selectedIsKing && r === homeRow && (
        (c === 7 && canCastleKing) || (c === 0 && canCastleQueen)
      );
      const isLast = state.lastMove && (
        (state.lastMove.fr === r && state.lastMove.fc === c) ||
        (state.lastMove.tr === r && state.lastMove.tc === c)
      );
      const isCheckedKing = checkKing && checkKing[0] === r && checkKing[1] === c;

      let action = null;
      if (isMyTurn) {
        if (isTarget && state.selected) {
          action = { type: "move", fr: state.selected.r, fc: state.selected.c, tr: r, tc: c };
        } else if (isCastleRookTarget) {
          action = { type: "move", fr: homeRow, fc: 4, tr: homeRow, tc: c === 7 ? 6 : 2 };
        } else if (pieceColor(p) === state.turn) {
          action = { type: "select", r, c, localOnly: true };
        } else if (state.selected) {
          action = { type: "select", r, c, localOnly: true };
        }
      }

      cells.push({
        row: vr,
        col: vc,
        piece: p || null,
        text: isTarget && !p ? "•" : "",
        tone: isCheckedKing ? "danger" : ((isTarget || isCastleRookTarget) ? "accent" : "default"),
        selected: !!isSelected,
        highlighted: !!isLast || isTarget || isCastleRookTarget,
        action
      });
    }
  }

  const turnName = state.turn === "w" ? "White" : "Black";
  let statusText = `${turnName} to move`;
  if (state.status === "checkmate") statusText = `Checkmate — ${state.winner === "w" ? "White" : "Black"} wins`;
  else if (state.status === "stalemate") statusText = "Stalemate — Draw";
  else if (state.status === "resigned") statusText = `${state.winner === "w" ? "White" : "Black"} wins by resignation`;
  else if (checkKing) statusText = `${turnName} in check`;

  const banners = [];
  if (checkKing && state.status === "playing") {
    banners.push({ text: `${turnName} king is in check`, tone: "danger" });
  }

  const actions = [];
  if (state.status === "playing") {
    if (canCastleKing) {
      actions.push({
        id: "castle_k",
        label: "Castle O-O",
        style: "tonal",
        action: { type: "move", fr: homeRow, fc: 4, tr: homeRow, tc: 6 }
      });
    }
    if (canCastleQueen) {
      actions.push({
        id: "castle_q",
        label: "Castle O-O-O",
        style: "tonal",
        action: { type: "move", fr: homeRow, fc: 4, tr: homeRow, tc: 2 }
      });
    }
    actions.push({ id: "resign", label: "Resign", style: "destructive", action: { type: "resign" } });
  }

  return {
    header: {
      title: "Chess",
      subtitle: state.mode === "mpm_1v1" ? `You play ${myColor === "w" ? "White" : "Black"}` : (state.mode === "solo" ? "Solo vs. Bot" : "Pass & Play"),
      status: statusText,
      turnBadge: state.status === "playing" ? (isMyTurn ? "YOUR TURN" : "OPPONENT TURN") : "GAME OVER"
    },
    banners,
    blocks: [
      { type: "grid_board", rows: 8, cols: 8, checkered: true, cells }
    ],
    actions,
    log: state.log
  };
}
"""

    // =============================================================================================
    // 2. LIAR'S DICE (MPM 2-6 Room + Commit-Reveal RNG)
    // =============================================================================================
    private const val LIARS_DICE_SCRIPT = $$"""
function rollCup(count, rng) {
  const cup = [];
  for (let i = 0; i < count; i++) cup.push(1 + rng.nextInt(6));
  cup.sort((a, b) => a - b);
  return cup;
}

function nextAliveIndex(players, fromIdx) {
  const n = players.length;
  for (let step = 1; step <= n; step++) {
    const idx = (fromIdx + step) % n;
    if (players[idx].dice.length > 0) return idx;
  }
  return fromIdx;
}

function init(ctx) {
  const srcPlayers = (ctx.players && ctx.players.length >= 2) ? ctx.players : [
    { token: "p1", name: "Player 1" },
    { token: "p2", name: "Player 2" }
  ];
  const players = srcPlayers.map(p => ({
    token: p.token,
    name: p.name || p.token,
    dice: rollCup(5, ctx.rng)
  }));
  return {
    players,
    turnIdx: 0,
    round: 1,
    currentBid: null,
    lastReveal: null,
    winner: null,
    log: ["Round 1 started — Commit-Reveal dice rolled"]
  };
}

function reduce(state, event, ctx) {
  if (!event || !event.type || state.winner) return { state, effects: [] };
  const active = state.players[state.turnIdx];
  if (!active) return { state, effects: [] };

  if (event.type === "bid") {
    if (ctx.mode !== "pass_and_play" && event.actor && event.actor !== active.token) {
      return { state, effects: [] };
    }
    const qty = Number(event.qty);
    const face = Number(event.face);
    const totalDice = state.players.reduce((acc, p) => acc + p.dice.length, 0);
    if (qty < 1 || qty > totalDice || face < 1 || face > 6) return { state, effects: [] };
    if (state.currentBid) {
      const validRaise = qty > state.currentBid.qty || (qty === state.currentBid.qty && face > state.currentBid.face);
      if (!validRaise) return { state, effects: [] };
    }
    const nextIdx = nextAliveIndex(state.players, state.turnIdx);
    return {
      state: {
        ...state,
        currentBid: { qty, face, bidderIdx: state.turnIdx, bidderName: active.name },
        turnIdx: nextIdx,
        log: [`${active.name} bid ${qty}x [${face}]`, ...state.log].slice(0, 24)
      },
      effects: []
    };
  }

  if (event.type === "call_liar" && state.currentBid) {
    if (ctx.mode !== "pass_and_play" && event.actor && event.actor !== active.token) {
      return { state, effects: [] };
    }
    const bid = state.currentBid;
    let actual = 0;
    for (const p of state.players) {
      for (const d of p.dice) {
        if (d === bid.face || (bid.face !== 1 && d === 1)) actual++;
      }
    }
    const bidderLost = actual < bid.qty;
    const loserIdx = bidderLost ? bid.bidderIdx : state.turnIdx;
    const loserName = state.players[loserIdx].name;

    const updatedPlayers = state.players.map((p, idx) => {
      const nextCount = idx === loserIdx ? Math.max(0, p.dice.length - 1) : p.dice.length;
      return { ...p, dice: nextCount > 0 ? rollCup(nextCount, ctx.rng) : [] };
    });
    const alive = updatedPlayers.filter(p => p.dice.length > 0);
    const winner = alive.length === 1 ? alive[0].name : null;
    const revealText = `${active.name} called Liar on ${bid.qty}x [${bid.face}] — Found ${actual}! ${loserName} loses a die.`;
    const nextTurn = updatedPlayers[loserIdx].dice.length > 0 ? loserIdx : nextAliveIndex(updatedPlayers, loserIdx);

    return {
      state: {
        ...state,
        players: updatedPlayers,
        round: state.round + 1,
        currentBid: null,
        lastReveal: revealText,
        turnIdx: nextTurn,
        winner,
        log: [revealText, ...state.log].slice(0, 24)
      },
      effects: winner ? [] : [{ type: "commit_reveal_round", round: state.round + 1 }]
    };
  }

  return { state, effects: [] };
}

function render(state, ctx) {
  const me = ctx.localPlayerToken || "p1";
  const active = state.players[state.turnIdx];
  const isMyTurn = !state.winner && (ctx.mode === "pass_and_play" || active.token === me);
  const myPlayer = state.players.find(p => p.token === (ctx.mode === "pass_and_play" ? active.token : me)) || state.players[0];
  const totalDice = state.players.reduce((acc, p) => acc + p.dice.length, 0);

  const curQty = state.currentBid ? state.currentBid.qty : 1;
  const curFace = state.currentBid ? state.currentBid.face : 2;
  const nextFaceBid = state.currentBid
    ? (curFace < 6 ? { qty: curQty, face: curFace + 1 } : { qty: curQty + 1, face: 2 })
    : { qty: 1, face: 2 };
  const nextQtyBid = state.currentBid
    ? { qty: curQty + 1, face: curFace }
    : { qty: 2, face: 3 };

  const blocks = [
    {
      type: "stat_row",
      items: state.players.map(p => ({
        label: p.name,
        value: `${p.dice.length} dice`,
        tone: p.dice.length === 0 ? "muted" : (p.token === active.token ? "accent" : "default")
      }))
    },
    {
      type: "dice_tray",
      label: `${myPlayer.name}'s Secret Cup (1s are wild)`,
      verifiedCommitReveal: true,
      dice: myPlayer.dice.map(d => ({ value: d, hidden: false, highlighted: d === 1 || (state.currentBid && d === state.currentBid.face) }))
    },
    {
      type: "text",
      title: state.currentBid ? "Current Bid" : "Open Table",
      body: state.currentBid
        ? `${state.currentBid.bidderName} claims at least ${state.currentBid.qty} dice showing ${state.currentBid.face} (including wild 1s).`
        : `Round ${state.round} (${totalDice} dice on table). Place the opening bid.`
    }
  ];

  const banners = [];
  if (state.lastReveal) banners.push({ text: state.lastReveal, tone: "warning" });
  if (state.winner) banners.push({ text: `${state.winner} wins Liar's Dice!`, tone: "success" });

  const actions = [];
  if (isMyTurn) {
    if (nextFaceBid.qty <= totalDice) {
      actions.push({
        id: "bid_face",
        label: `Bid ${nextFaceBid.qty}x [${nextFaceBid.face}]`,
        style: "primary",
        action: { type: "bid", qty: nextFaceBid.qty, face: nextFaceBid.face }
      });
    }
    if (nextQtyBid.qty <= totalDice) {
      actions.push({
        id: "bid_qty",
        label: `Bid ${nextQtyBid.qty}x [${nextQtyBid.face}]`,
        style: "tonal",
        action: { type: "bid", qty: nextQtyBid.qty, face: nextQtyBid.face }
      });
    }
    if (state.currentBid) {
      actions.push({
        id: "call_liar",
        label: "Call Liar!",
        style: "destructive",
        action: { type: "call_liar" }
      });
    }
  }

  return {
    header: {
      title: "Liar's Dice",
      subtitle: `Round ${state.round} · ${totalDice} dice left`,
      status: state.winner ? `${state.winner} wins` : `${active.name}'s turn`,
      turnBadge: state.winner ? "FINISHED" : (isMyTurn ? "YOUR TURN" : "WAITING")
    },
    banners,
    blocks,
    actions,
    log: state.log
  };
}
"""

    // =============================================================================================
    // 3. MESH HOT POTATO (MPM Mesh-Native Multi-Hop + Commit-Reveal Fuse)
    // =============================================================================================
    private const val HOT_POTATO_SCRIPT = $$"""
function init(ctx) {
  const srcPlayers = (ctx.players && ctx.players.length >= 2) ? ctx.players : [
    { token: "p1", name: "Player 1" },
    { token: "p2", name: "Player 2" }
  ];
  const players = srcPlayers.map(p => ({ token: p.token, name: p.name || p.token, alive: true }));
  const startIdx = ctx.rng.nextInt(players.length);
  return {
    players,
    holderToken: players[startIdx].token,
    fuse: 4 + ctx.rng.nextInt(6),
    passes: 0,
    round: 1,
    winner: null,
    lastBoom: null,
    log: [`Round 1: ${players[startIdx].name} holds the live packet!`]
  };
}

function reduce(state, event, ctx) {
  if (!event || !event.type || state.winner) return { state, effects: [] };
  if (event.type === "pass") {
    if (ctx.mode !== "pass_and_play" && event.actor && event.actor !== state.holderToken) {
      return { state, effects: [] };
    }
    const target = state.players.find(p => p.token === event.targetToken && p.alive && p.token !== state.holderToken);
    if (!target) return { state, effects: [] };
    const sender = state.players.find(p => p.token === state.holderToken);
    const nextPasses = state.passes + 1;

    if (nextPasses >= state.fuse) {
      const updated = state.players.map(p => p.token === target.token ? { ...p, alive: false } : p);
      const alive = updated.filter(p => p.alive);
      const winner = alive.length === 1 ? alive[0].name : null;
      const nextHolder = alive.length > 0 ? alive[ctx.rng.nextInt(alive.length)].token : target.token;
      const boomMsg = `BOOM! Packet burst on ${target.name} after ${nextPasses} mesh hops.`;
      return {
        state: {
          ...state,
          players: updated,
          holderToken: nextHolder,
          fuse: 4 + ctx.rng.nextInt(6),
          passes: 0,
          round: state.round + 1,
          winner,
          lastBoom: boomMsg,
          log: [boomMsg, ...state.log].slice(0, 24)
        },
        effects: []
      };
    }

    return {
      state: {
        ...state,
        holderToken: target.token,
        passes: nextPasses,
        lastBoom: null,
        log: [`${sender ? sender.name : "Player"} tossed packet → ${target.name}`, ...state.log].slice(0, 24)
      },
      effects: []
    };
  }
  return { state, effects: [] };
}

function render(state, ctx) {
  const me = ctx.localPlayerToken || "p1";
  const holder = state.players.find(p => p.token === state.holderToken) || state.players[0];
  const alive = state.players.filter(p => p.alive);
  const iHoldIt = !state.winner && (ctx.mode === "pass_and_play" || holder.token === me);
  const hopsMap = (ctx.mesh && ctx.mesh.hops) ? ctx.mesh.hops : {};

  const heat = state.passes >= 6 ? "CRITICAL" : (state.passes >= 3 ? "HEATING UP" : "TICKING");
  const heatTone = state.passes >= 6 ? "danger" : (state.passes >= 3 ? "warning" : "accent");

  const passButtons = iHoldIt
    ? alive.filter(p => p.token !== holder.token).map(p => {
        const hops = hopsMap[p.token];
        const hopTag = (typeof hops === "number") ? ` · ${hops}H` : "";
        return {
          id: `pass_${p.token}`,
          label: `Pass → ${p.name}${hopTag}`,
          style: "primary",
          action: { type: "pass", targetToken: p.token }
        };
      })
    : [];

  const banners = [];
  if (state.lastBoom) banners.push({ text: state.lastBoom, tone: "danger" });
  if (state.winner) banners.push({ text: `${state.winner} survived Mesh Hot Potato!`, tone: "success" });

  return {
    header: {
      title: "Mesh Hot Potato",
      subtitle: `Round ${state.round} · ${alive.length} alive`,
      status: state.winner ? `${state.winner} wins` : `${holder.name} holds the packet`,
      turnBadge: state.winner ? "FINISHED" : (iHoldIt ? "PASS NOW!" : heat)
    },
    banners,
    blocks: [
      {
        type: "svg_sprite",
        viewBox: 64,
        label: heat,
        paths: [
          "M32 18 C20 18 14 28 14 38 C14 49 22 56 32 56 C42 56 50 49 50 38 C50 28 44 18 32 18 Z",
          "M32 18 L36 10 L44 8"
        ]
      },
      {
        type: "stat_row",
        items: [
          { label: "FUSE", value: heat, tone: heatTone },
          { label: "HOPS PASSED", value: String(state.passes), tone: "default" },
          { label: "ALIVE", value: `${alive.length}/${state.players.length}`, tone: "accent" }
        ]
      },
      {
        type: "text",
        title: iHoldIt ? "You have the hot packet!" : "Waiting on mesh relay",
        body: iHoldIt
          ? "Pick a nearby player below to relay the packet before the hidden Commit-Reveal fuse hits zero."
          : `${holder.name} is deciding who gets the packet next.`
      }
    ],
    actions: passButtons,
    log: state.log
  };
}
"""

    // =============================================================================================
    // 4. SIGNAL FOXHUNT (MPM Mesh-Native Proximity Radar — Quantized Near/Warm/Far)
    // =============================================================================================
    private const val SIGNAL_FOXHUNT_SCRIPT = $$"""
function init(ctx) {
  const srcPlayers = (ctx.players && ctx.players.length >= 2) ? ctx.players : [
    { token: "p1", name: "Fox" },
    { token: "p2", name: "Seeker" }
  ];
  const foxIdx = ctx.rng.nextInt(srcPlayers.length);
  return {
    players: srcPlayers.map(p => ({ token: p.token, name: p.name || p.token })),
    foxToken: srcPlayers[foxIdx].token,
    pingsEmitted: 0,
    tagAttempts: 0,
    capturedBy: null,
    log: ["Foxhunt started — Fox emits radio pings; Seekers hunt via quantized proximity."]
  };
}

function reduce(state, event, ctx) {
  if (!event || !event.type || state.capturedBy) return { state, effects: [] };
  if (event.type === "emit_ping") {
    if (event.actor && event.actor !== state.foxToken) return { state, effects: [] };
    return {
      state: {
        ...state,
        pingsEmitted: state.pingsEmitted + 1,
        log: [`Fox emitted radio pulse #${state.pingsEmitted + 1}`, ...state.log].slice(0, 24)
      },
      effects: [{ type: "proximity_ping" }]
    };
  }
  if (event.type === "tag_fox") {
    const actor = event.actor || ctx.localPlayerToken || "p2";
    if (actor === state.foxToken) return { state, effects: [] };
    const proxMap = (ctx.mesh && ctx.mesh.proximity) ? ctx.mesh.proximity : {};
    const band = proxMap[state.foxToken] || "unknown";
    const seeker = state.players.find(p => p.token === actor);
    const seekerName = seeker ? seeker.name : actor;
    if (band === "near") {
      return {
        state: {
          ...state,
          tagAttempts: state.tagAttempts + 1,
          capturedBy: seekerName,
          log: [`${seekerName} tagged the Fox at NEAR range!`, ...state.log].slice(0, 24)
        },
        effects: []
      };
    }
    return {
      state: {
        ...state,
        tagAttempts: state.tagAttempts + 1,
        log: [`${seekerName} missed tag (signal: ${band.toUpperCase()}) — move closer!`, ...state.log].slice(0, 24)
      },
      effects: []
    };
  }
  return { state, effects: [] };
}

function render(state, ctx) {
  const me = ctx.localPlayerToken || "p1";
  const isFox = me === state.foxToken;
  const proxMap = (ctx.mesh && ctx.mesh.proximity) ? ctx.mesh.proximity : {};
  const hopsMap = (ctx.mesh && ctx.mesh.hops) ? ctx.mesh.hops : {};
  const foxBand = proxMap[state.foxToken] || "unknown";
  const foxHops = hopsMap[state.foxToken];

  const targets = isFox
    ? state.players.filter(p => p.token !== state.foxToken).map((p, idx) => ({
        label: p.name,
        band: proxMap[p.token] || "unknown",
        hops: hopsMap[p.token],
        angleDeg: (idx * 137) % 360,
        isPrimary: false
      }))
    : [{
        label: "FOX",
        band: foxBand,
        hops: foxHops,
        angleDeg: (state.pingsEmitted * 47) % 360,
        isPrimary: true
      }];

  const banners = [];
  if (state.capturedBy) {
    banners.push({ text: `${state.capturedBy} found and tagged the Fox!`, tone: "success" });
  } else if (!isFox && foxBand === "near") {
    banners.push({ text: "Signal is NEAR — tap Tag Fox now!", tone: "accent" });
  }

  const actions = [];
  if (!state.capturedBy) {
    if (isFox) {
      actions.push({
        id: "ping",
        label: "Emit Radio Ping",
        style: "primary",
        action: { type: "emit_ping" }
      });
    } else {
      actions.push({
        id: "tag",
        label: foxBand === "near" ? "Tag Fox!" : "Tag Fox (Get NEAR)",
        style: foxBand === "near" ? "primary" : "tonal",
        enabled: foxBand === "near",
        action: { type: "tag_fox" }
      });
    }
  }

  return {
    header: {
      title: "Signal Foxhunt",
      subtitle: isFox ? "Role: Hidden Fox" : "Role: Radio Seeker",
      status: state.capturedBy ? `Captured by ${state.capturedBy}` : (isFox ? `${state.pingsEmitted} pings sent` : `Fox signal: ${foxBand.toUpperCase()}`),
      turnBadge: state.capturedBy ? "CAPTURED" : (isFox ? "FOX" : foxBand.toUpperCase())
    },
    banners,
    blocks: [
      {
        type: "proximity_radar",
        title: isFox ? "Nearby Seekers" : "Fox Signal Band",
        subtitle: "Quantized BLE proximity only (Near / Warm / Far — zero GPS or raw dBm).",
        targets
      },
      {
        type: "stat_row",
        items: [
          { label: "PINGS", value: String(state.pingsEmitted), tone: "default" },
          { label: "SIGNAL", value: isFox ? "EMITTING" : foxBand.toUpperCase(), tone: foxBand === "near" ? "success" : "accent" },
          { label: "HOPS", value: typeof foxHops === "number" ? String(foxHops) : "—", tone: "default" }
        ]
      }
    ],
    actions,
    log: state.log
  };
}
"""

    // =============================================================================================
    // 5. 2048 PAPER (Solo · Non-MPM Showcase)
    // =============================================================================================
    private const val GAME_2048_SCRIPT = $$"""
function emptyGrid() {
  return [[0,0,0,0],[0,0,0,0],[0,0,0,0],[0,0,0,0]];
}

function spawnTile(grid, rng) {
  const empty = [];
  for (let r = 0; r < 4; r++) {
    for (let c = 0; c < 4; c++) {
      if (grid[r][c] === 0) empty.push([r, c]);
    }
  }
  if (empty.length === 0) return grid;
  const pick = empty[rng.nextInt(empty.length)];
  const val = rng.nextInt(10) === 0 ? 4 : 2;
  const ng = grid.map(row => row.slice());
  ng[pick[0]][pick[1]] = val;
  return ng;
}

function slideLine(line) {
  const nonZero = line.filter(v => v !== 0);
  const out = [];
  let gained = 0;
  for (let i = 0; i < nonZero.length; i++) {
    if (i + 1 < nonZero.length && nonZero[i] === nonZero[i + 1]) {
      const merged = nonZero[i] * 2;
      out.push(merged);
      gained += merged;
      i++;
    } else {
      out.push(nonZero[i]);
    }
  }
  while (out.length < 4) out.push(0);
  return { out, gained };
}

function canMove(grid) {
  for (let r = 0; r < 4; r++) {
    for (let c = 0; c < 4; c++) {
      if (grid[r][c] === 0) return true;
      if (r < 3 && grid[r][c] === grid[r + 1][c]) return true;
      if (c < 3 && grid[r][c] === grid[r][c + 1]) return true;
    }
  }
  return false;
}

function init(ctx) {
  let g = emptyGrid();
  g = spawnTile(g, ctx.rng);
  g = spawnTile(g, ctx.rng);
  return { grid: g, score: 0, moves: 0, won: false, over: false };
}

function reduce(state, event, ctx) {
  if (!event || !event.type) return { state, effects: [] };
  if (event.type === "restart") return { state: init(ctx), effects: [] };
  if (event.type !== "slide" || state.over) return { state, effects: [] };

  const dir = event.dir;
  const ng = emptyGrid();
  let gained = 0;
  let changed = false;

  for (let i = 0; i < 4; i++) {
    let line = [];
    for (let j = 0; j < 4; j++) {
      if (dir === "left") line.push(state.grid[i][j]);
      else if (dir === "right") line.push(state.grid[i][3 - j]);
      else if (dir === "up") line.push(state.grid[j][i]);
      else if (dir === "down") line.push(state.grid[3 - j][i]);
    }
    const res = slideLine(line);
    gained += res.gained;
    for (let j = 0; j < 4; j++) {
      if (res.out[j] !== line[j]) changed = true;
      if (dir === "left") ng[i][j] = res.out[j];
      else if (dir === "right") ng[i][3 - j] = res.out[j];
      else if (dir === "up") ng[j][i] = res.out[j];
      else if (dir === "down") ng[3 - j][i] = res.out[j];
    }
  }

  if (!changed) return { state, effects: [] };
  const afterSpawn = spawnTile(ng, ctx.rng);
  let maxTile = 0;
  for (let r = 0; r < 4; r++) {
    for (let c = 0; c < 4; c++) maxTile = Math.max(maxTile, afterSpawn[r][c]);
  }
  return {
    state: {
      grid: afterSpawn,
      score: state.score + gained,
      moves: state.moves + 1,
      won: state.won || maxTile >= 2048,
      over: !canMove(afterSpawn)
    },
    effects: []
  };
}

function render(state, ctx) {
  let maxTile = 0;
  const cells = [];
  for (let r = 0; r < 4; r++) {
    for (let c = 0; c < 4; c++) {
      const v = state.grid[r][c];
      if (v > maxTile) maxTile = v;
      const tone = v >= 2048 ? "success" : (v >= 128 ? "accent" : (v >= 16 ? "warning" : "default"));
      cells.push({
        row: r,
        col: c,
        text: v > 0 ? String(v) : "",
        tone,
        highlighted: v >= 64
      });
    }
  }

  const banners = [];
  if (state.won) banners.push({ text: "You reached 2048! Keep going or restart.", tone: "success" });
  if (state.over) banners.push({ text: "No legal slides left — Game Over.", tone: "danger" });

  return {
    header: {
      title: "2048 Paper",
      subtitle: "Solo offline puzzle · Non-MPM",
      status: state.over ? "Game Over" : `Score ${state.score}`,
      turnBadge: "SOLO"
    },
    banners,
    blocks: [
      {
        type: "stat_row",
        items: [
          { label: "SCORE", value: String(state.score), tone: "accent" },
          { label: "BEST TILE", value: String(maxTile), tone: maxTile >= 2048 ? "success" : "default" },
          { label: "MOVES", value: String(state.moves), tone: "default" }
        ]
      },
      { type: "grid_board", rows: 4, cols: 4, checkered: false, cells },
      {
        type: "button_row",
        buttons: [
          { id: "left", label: "← Left", style: "tonal", enabled: !state.over, action: { type: "slide", dir: "left" } },
          { id: "up", label: "↑ Up", style: "tonal", enabled: !state.over, action: { type: "slide", dir: "up" } },
          { id: "down", label: "↓ Down", style: "tonal", enabled: !state.over, action: { type: "slide", dir: "down" } },
          { id: "right", label: "→ Right", style: "tonal", enabled: !state.over, action: { type: "slide", dir: "right" } }
        ]
      }
    ],
    actions: [
      { id: "restart", label: "New Game", style: "secondary", action: { type: "restart" } }
    ],
    log: []
  };
}
"""
}
