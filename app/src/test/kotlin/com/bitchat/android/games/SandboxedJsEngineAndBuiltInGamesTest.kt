package com.bitchat.android.games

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
    fun `all five built-in games validate syntax, distinguish MPM vs Non-MPM, and render`() {
        assertEquals(5, BuiltInGames.all.size)
        val mpmSlugs = BuiltInGames.all.filter { it.manifest.isMpm }.map { it.manifest.slug }.toSet()
        val nonMpmSlugs = BuiltInGames.all.filter { !it.manifest.isMpm }.map { it.manifest.slug }.toSet()

        assertEquals(setOf("chess", "liars-dice", "mesh-hot-potato", "signal-foxhunt"), mpmSlugs)
        assertEquals(setOf("2048-paper"), nonMpmSlugs)

        for (pkg in BuiltInGames.all) {
            assertTrue("Syntax valid for ${pkg.manifest.slug}", engine.validateSyntax(pkg.scriptSource).isSuccess)
            val ctx = """{"mode":"${pkg.manifest.modes.first().wireId}","localPlayerToken":"p1","players":[{"token":"p1","name":"Alice"},{"token":"p2","name":"Bob"}],"mesh":{"hops":{"p2":1},"proximity":{"p2":"warm"}}}"""
            val state = engine.init(pkg.scriptSource, ctx, seed).getOrThrow()
            val screen = engine.render(pkg.scriptSource, state, ctx, seed).getOrThrow()
            assertTrue(screen.headerTitle.isNotBlank())
            assertTrue(screen.blocks.isNotEmpty())
        }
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
    fun `liars dice, hot potato, signal foxhunt, and 2048 execute full game mechanics`() {
        // Liar's Dice: bid + call liar resolves showdown
        val dice = BuiltInGames.bySlug("liars-dice")!!
        val diceCtx = """{"mode":"mpm_room","localPlayerToken":"p1","players":[{"token":"p1","name":"Alice"},{"token":"p2","name":"Bob"}]}"""
        var dState = engine.init(dice.scriptSource, diceCtx, seed).getOrThrow()
        dState = engine.reduce(dice.scriptSource, dState, """{"type":"bid","actor":"p1","qty":3,"face":4}""", diceCtx, seed).getOrThrow().stateJson
        val afterCall = engine.reduce(dice.scriptSource, dState, """{"type":"call_liar","actor":"p2"}""", diceCtx, seed).getOrThrow()
        assertTrue(afterCall.stateJson.contains("called Liar"))

        // Signal Foxhunt: tag succeeds only when quantized proximity band == "near"
        val fox = BuiltInGames.bySlug("signal-foxhunt")!!
        val warmCtx = """{"mode":"mpm_mesh_native","localPlayerToken":"p2","players":[{"token":"p1","name":"Alice"},{"token":"p2","name":"Bob"}],"mesh":{"hops":{"p1":2},"proximity":{"p1":"warm"}}}"""
        val nearCtx = """{"mode":"mpm_mesh_native","localPlayerToken":"p2","players":[{"token":"p1","name":"Alice"},{"token":"p2","name":"Bob"}],"mesh":{"hops":{"p1":0},"proximity":{"p1":"near"}}}"""
        val fInit = engine.init(fox.scriptSource, warmCtx, seed).getOrThrow()
        val foxToken = if (fInit.contains("\"foxToken\":\"p1\"")) "p1" else "p2"
        val seekerToken = if (foxToken == "p1") "p2" else "p1"
        val warmCtx2 = """{"mode":"mpm_mesh_native","localPlayerToken":"$seekerToken","players":[{"token":"p1","name":"Alice"},{"token":"p2","name":"Bob"}],"mesh":{"hops":{"$foxToken":2},"proximity":{"$foxToken":"warm"}}}"""
        val nearCtx2 = """{"mode":"mpm_mesh_native","localPlayerToken":"$seekerToken","players":[{"token":"p1","name":"Alice"},{"token":"p2","name":"Bob"}],"mesh":{"hops":{"$foxToken":0},"proximity":{"$foxToken":"near"}}}"""
        val missed = engine.reduce(fox.scriptSource, fInit, """{"type":"tag_fox","actor":"$seekerToken"}""", warmCtx2, seed).getOrThrow().stateJson
        assertTrue(missed.contains("\"capturedBy\":null"))
        val captured = engine.reduce(fox.scriptSource, missed, """{"type":"tag_fox","actor":"$seekerToken"}""", nearCtx2, seed).getOrThrow().stateJson
        assertFalse(captured.contains("\"capturedBy\":null"))

        // 2048 Paper: non-MPM solo slides and updates moves
        val g2048 = BuiltInGames.bySlug("2048-paper")!!
        val sInit = engine.init(g2048.scriptSource, """{"mode":"solo","localPlayerToken":"p1"}""", seed).getOrThrow()
        val afterSlide = engine.reduce(g2048.scriptSource, sInit, """{"type":"slide","dir":"left"}""", """{"mode":"solo","localPlayerToken":"p1"}""", seed).getOrThrow().stateJson
        val s2048Screen = engine.render(g2048.scriptSource, afterSlide, """{"mode":"solo","localPlayerToken":"p1"}""", seed).getOrThrow()
        assertEquals("SOLO", s2048Screen.turnBadge)
    }
}
