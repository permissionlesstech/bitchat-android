package com.bitchat.android.games

import com.bitchat.android.games.audio.GameSoundEngine
import com.bitchat.android.games.audio.GameSoundId
import com.bitchat.android.games.builtin.BuiltInGames
import com.bitchat.android.games.engine.SandboxBudgetException
import com.bitchat.android.games.engine.SandboxedJsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxedJsEngineAndBuiltInGamesTest {

    private val engine = SandboxedJsEngine()
    private val seed = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun `sandbox enforces CPU step cap, recursion depth cap, and removes non-deterministic APIs`() {
        val infiniteLoop = """
            function init(ctx) { while (true) {} }
            function reduce(s, e, ctx) { return { state: s, effects: [] }; }
            function render(s, ctx) { return { header: { title: "x" }, blocks: [] }; }
        """.trimIndent()
        val loopRes = engine.init(infiniteLoop, "{}", seed)
        assertTrue(loopRes.isFailure)
        assertTrue(loopRes.exceptionOrNull() is SandboxBudgetException)

        val deepRec = """
            function boom(n) { return boom(n + 1); }
            function init(ctx) { return boom(0); }
            function reduce(s, e, ctx) { return { state: s, effects: [] }; }
            function render(s, ctx) { return { header: { title: "x" }, blocks: [] }; }
        """.trimIndent()
        val recRes = engine.init(deepRec, "{}", seed)
        assertTrue(recRes.isFailure)
        assertTrue(recRes.exceptionOrNull() is SandboxBudgetException)

        // Verify Math.random, eval, fetch, Date are unavailable
        val probe = """
            function init(ctx) {
              return {
                hasRandom: typeof Math.random,
                hasEval: typeof eval,
                hasFetch: typeof fetch,
                hasDate: typeof Date,
                r1: ctx.rng.nextInt(100000),
                r2: ctx.rng.nextInt(100000)
              };
            }
            function reduce(s, e, ctx) { return { state: s, effects: [] }; }
            function render(s, ctx) { return { header: { title: "probe" }, blocks: [] }; }
        """.trimIndent()
        val out1 = engine.init(probe, "{}", seed).getOrThrow()
        val out2 = engine.init(probe, "{}", seed).getOrThrow()
        assertEquals(out1, out2) // Strictly deterministic
        assertTrue(out1.contains("\"hasRandom\":\"undefined\""))
        assertTrue(out1.contains("\"hasEval\":\"undefined\""))
        assertTrue(out1.contains("\"hasFetch\":\"undefined\""))
        assertTrue(out1.contains("\"hasDate\":\"undefined\""))
    }

    @Test
    fun `svg path sanitizer allows clean monochrome paths and rejects scripts or CSS`() {
        val valid = SvgPathSanitizer.sanitize(64f, listOf("M10 10 L54 10 L32 54 Z"))
        assertNotNull(valid)
        assertNull(SvgPathSanitizer.sanitize(64f, listOf("<script>alert(1)</script>")))
        assertNull(SvgPathSanitizer.sanitize(64f, listOf("M0 0 url(https://evil.example)")))
        assertNull(SvgPathSanitizer.sanitize(512f, listOf("M0 0 L10 10")))
        assertNull(SvgPathSanitizer.sanitize(64f, emptyList()))
    }

    @Test
    fun `built-in catalog ships chess only and validates syntax and render`() {
        assertEquals(listOf("chess"), BuiltInGames.all.map { it.manifest.slug })
        val chess = BuiltInGames.bySlug("chess")!!
        assertTrue(chess.manifest.isMpm)
        assertTrue("Syntax valid for chess", engine.validateSyntax(chess.scriptSource).isSuccess)
        val ctx = """{"mode":"mpm_1v1","localPlayerToken":"p1","players":[{"token":"p1","name":"Alice"},{"token":"p2","name":"Bob"}]}"""
        val state = engine.init(chess.scriptSource, ctx, seed).getOrThrow()
        val screen = engine.render(chess.scriptSource, state, ctx, seed).getOrThrow()
        assertEquals("Chess", screen.headerTitle)
        assertTrue(screen.blocks.isNotEmpty())
    }

    @Test
    fun `built-in chess enforces legal moves, turn order, checkmate, and solo bot`() {
        val chess = BuiltInGames.bySlug("chess")!!
        val ctx = """{"mode":"mpm_1v1","localPlayerToken":"p1","players":[{"token":"p1","name":"Alice"},{"token":"p2","name":"Bob"}]}"""
        var state = engine.init(chess.scriptSource, ctx, seed).getOrThrow()

        // Fool's mate: 1. f3 e5 2. g4 Qh4#
        // Out-of-turn Black move rejected
        val badTurn = engine.reduce(chess.scriptSource, state, """{"type":"move","actor":"p2","fr":1,"fc":4,"tr":3,"tc":4}""", ctx, seed).getOrThrow()
        assertEquals(state, badTurn.stateJson)

        // 1. f2->f3 (row 6 col 5 -> row 5 col 5)
        state = engine.reduce(chess.scriptSource, state, """{"type":"move","actor":"p1","fr":6,"fc":5,"tr":5,"tc":5}""", ctx, seed).getOrThrow().stateJson
        // 1... e7->e5 (row 1 col 4 -> row 3 col 4)
        state = engine.reduce(chess.scriptSource, state, """{"type":"move","actor":"p2","fr":1,"fc":4,"tr":3,"tc":4}""", ctx, seed).getOrThrow().stateJson
        // 2. g2->g4 (row 6 col 6 -> row 4 col 6)
        state = engine.reduce(chess.scriptSource, state, """{"type":"move","actor":"p1","fr":6,"fc":6,"tr":4,"tc":6}""", ctx, seed).getOrThrow().stateJson
        // 2... Qd8->h4# (row 0 col 3 -> row 4 col 7)
        state = engine.reduce(chess.scriptSource, state, """{"type":"move","actor":"p2","fr":0,"fc":3,"tr":4,"tc":7}""", ctx, seed).getOrThrow().stateJson

        val screen = engine.render(chess.scriptSource, state, ctx, seed).getOrThrow()
        assertTrue(screen.statusText.contains("Checkmate", ignoreCase = true))
        assertTrue(screen.statusText.contains("Black wins", ignoreCase = true))

        // Solo vs Bot automatically plays Black's reply
        val soloCtx = """{"mode":"solo","localPlayerToken":"p1","players":[{"token":"p1","name":"You"},{"token":"p2","name":"Bot"}]}"""
        val soloInit = engine.init(chess.scriptSource, soloCtx, seed).getOrThrow()
        val afterWhite = engine.reduce(chess.scriptSource, soloInit, """{"type":"move","actor":"p1","fr":6,"fc":4,"tr":4,"tc":4}""", soloCtx, seed).getOrThrow().stateJson
        val soloScreen = engine.render(chess.scriptSource, afterWhite, soloCtx, seed).getOrThrow()
        assertEquals(2, soloScreen.log.size) // Both White move and Bot reply recorded
    }

    @Test
    fun `chess supports kingside and queenside castling via king-to-square, king-to-rook, and action button with sound effects`() {
        val chess = BuiltInGames.bySlug("chess")!!
        val ctx = """{"mode":"pass_and_play","localPlayerToken":"p1","players":[{"token":"p1","name":"White"},{"token":"p2","name":"Black"}]}"""
        var state = engine.init(chess.scriptSource, ctx, seed).getOrThrow()

        // Clear White kingside path (f1 bishop, g1 knight) via legal opening moves:
        // 1. e4 e5  2. Nf3 Nc6  3. Bc4 Bc5
        val moves = listOf(
            """{"type":"move","fr":6,"fc":4,"tr":4,"tc":4}""",
            """{"type":"move","fr":1,"fc":4,"tr":3,"tc":4}""",
            """{"type":"move","fr":7,"fc":6,"tr":5,"tc":5}""",
            """{"type":"move","fr":0,"fc":1,"tr":2,"tc":2}""",
            """{"type":"move","fr":7,"fc":5,"tr":4,"tc":2}""",
            """{"type":"move","fr":0,"fc":5,"tr":3,"tc":2}"""
        )
        for (m in moves) {
            val out = engine.reduce(chess.scriptSource, state, m, ctx, seed).getOrThrow()
            assertTrue(out.effects.any { it["type"] == "sound" })
            state = out.stateJson
        }

        // Select White King on e1 (7, 4): both g1 (7, 6) AND h1 rook (7, 7) must offer castling,
        // and bottom action bar must expose "Castle O-O"
        val selOut = engine.reduce(chess.scriptSource, state, """{"type":"select","r":7,"c":4,"localOnly":true}""", ctx, seed).getOrThrow()
        assertTrue(selOut.effects.any { it["type"] == "sound" && it["id"] == "chess_select" })
        val selScreen = engine.render(chess.scriptSource, selOut.stateJson, ctx, seed).getOrThrow()
        assertTrue(selScreen.actions.any { it.id == "castle_k" && it.label == "Castle O-O" })
        val board = selScreen.blocks.filterIsInstance<GameUiBlock.GridBoard>().single()
        val g1 = board.cells.first { it.row == 7 && it.col == 6 }
        val h1 = board.cells.first { it.row == 7 && it.col == 7 }
        assertNotNull(g1.actionPayloadJson)
        assertNotNull(h1.actionPayloadJson)
        assertTrue(h1.actionPayloadJson!!.contains("\"tc\":6"))

        // Execute castling using the Rook-tap payload!
        val rookCastlePayload = h1.actionPayloadJson!!
        val castleOut = engine.reduce(chess.scriptSource, selOut.stateJson, rookCastlePayload, ctx, seed).getOrThrow()
        assertTrue(castleOut.effects.any { it["type"] == "sound" && it["id"] == "chess_castle" })
        val afterCastle = engine.render(chess.scriptSource, castleOut.stateJson, ctx, seed).getOrThrow()
        assertTrue(afterCastle.log.first().contains("O-O"))
        val afterBoard = afterCastle.blocks.filterIsInstance<GameUiBlock.GridBoard>().single()
        assertEquals("K", afterBoard.cells.first { it.row == 7 && it.col == 6 }.piece)
        assertEquals("R", afterBoard.cells.first { it.row == 7 && it.col == 5 }.piece)
        assertNull(afterBoard.cells.first { it.row == 7 && it.col == 4 }.piece)
        assertNull(afterBoard.cells.first { it.row == 7 && it.col == 7 }.piece)

        // Verify procedural sound synthesizer generates non-empty PCM for every sound ID
        val soundEngine = GameSoundEngine(playbackEnabled = false)
        for (id in GameSoundId.entries) {
            val pcm = soundEngine.synthesize(id)
            assertTrue("Non-empty PCM for $id", pcm.size > 500)
        }
    }

    @Test
    fun `third-party scripts can render dice tray, proximity radar, and solo non-MPM primitives`() {
        val proximityScript = """
            function init(ctx) { return { captured: false }; }
            function reduce(s, e, ctx) {
              const band = (ctx.mesh && ctx.mesh.proximity) ? ctx.mesh.proximity.p1 : "unknown";
              if (e.type === "tag" && band === "near") return { state: { captured: true }, effects: [] };
              return { state: s, effects: [] };
            }
            function render(s, ctx) {
              const band = (ctx.mesh && ctx.mesh.proximity) ? ctx.mesh.proximity.p1 : "unknown";
              return {
                header: { title: "Radar Test", turnBadge: s.captured ? "DONE" : band.toUpperCase() },
                blocks: [
                  { type: "proximity_radar", title: "Beacon", subtitle: "Quantized only", targets: [{ label: "P1", band: band, hops: 1, angleDeg: 45, isPrimary: true }] },
                  { type: "dice_tray", label: "Cup", verifiedCommitReveal: true, dice: [1, 4, 6] }
                ]
              };
            }
        """.trimIndent()
        val warmCtx = """{"mode":"mpm_mesh_native","localPlayerToken":"p2","mesh":{"hops":{"p1":2},"proximity":{"p1":"warm"}}}"""
        val nearCtx = """{"mode":"mpm_mesh_native","localPlayerToken":"p2","mesh":{"hops":{"p1":0},"proximity":{"p1":"near"}}}"""
        val init = engine.init(proximityScript, warmCtx, seed).getOrThrow()
        val missed = engine.reduce(proximityScript, init, """{"type":"tag"}""", warmCtx, seed).getOrThrow().stateJson
        assertTrue(missed.contains("\"captured\":false"))
        val captured = engine.reduce(proximityScript, missed, """{"type":"tag"}""", nearCtx, seed).getOrThrow().stateJson
        assertTrue(captured.contains("\"captured\":true"))
        val screen = engine.render(proximityScript, captured, nearCtx, seed).getOrThrow()
        assertEquals(2, screen.blocks.size)
        assertTrue(screen.blocks[0] is GameUiBlock.ProximityRadar)
        assertTrue(screen.blocks[1] is GameUiBlock.DiceTray)
    }
}
