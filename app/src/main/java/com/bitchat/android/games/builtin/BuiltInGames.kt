package com.bitchat.android.games.builtin

import com.bitchat.android.games.GameCapability
import com.bitchat.android.games.GameFairnessModel
import com.bitchat.android.games.GameHashUtil
import com.bitchat.android.games.GameManifest
import com.bitchat.android.games.GameMode
import com.bitchat.android.games.GamePackage

/**
 * Default bundled game shipped with BitChat (Chess).
 *
 * Runs as a real `bitchat-js-v1` deterministic script through the exact same
 * [com.bitchat.android.games.engine.SandboxedJsEngine] used for third-party Nostr scripts.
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

}
