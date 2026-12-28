package com.bitchat.android.games

import android.content.Context
import android.content.SharedPreferences
import com.bitchat.android.games.nostr.GameNostrParser
import com.bitchat.android.games.nostr.GameNostrRepository
import com.bitchat.android.games.storage.GameEncryptedStore
import com.bitchat.android.mesh.MeshGamesTraffic
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.nostr.NostrCrypto
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class MeshGamesRuntimeTest {

    @After
    fun tearDown() {
        MeshGamesTraffic.handler = null
    }

    private fun fakePrefs(): SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        lateinit var editor: SharedPreferences.Editor
        editor = mock {
            on { putString(any(), any()) } doAnswer { inv ->
                map[inv.getArgument(0)] = inv.getArgument(1)
                editor
            }
            on { clear() } doAnswer {
                map.clear()
                editor
            }
            on { commit() } doReturn true
            on { apply() } doAnswer { }
        }
        return mock {
            on { getString(any(), any()) } doAnswer { inv -> map[inv.getArgument(0)] as? String ?: inv.getArgument(1) }
            on { edit() } doReturn editor
        }
    }

    private fun createRuntime(
        myPeerID: String,
        onSignal: (String, ByteArray) -> Boolean = { _, _ -> true },
        onBroadcast: (ByteArray) -> Boolean = { true },
        blockedPeers: Set<String> = emptySet(),
        trustedPeers: Set<String> = emptySet()
    ): MeshGamesRuntime {
        val ctx = mock<Context>()
        val mesh = mock<MeshService> {
            on { this.myPeerID } doReturn myPeerID
            on { sendGameSignal(any(), any()) } doAnswer { inv -> onSignal(inv.getArgument(0), inv.getArgument(1)) }
            on { sendGameBroadcast(any()) } doAnswer { inv -> onBroadcast(inv.getArgument(0)) }
            on { getPeerRSSI() } doReturn emptyMap()
        }
        val store = GameEncryptedStore { fakePrefs() }
        val repo = GameNostrRepository(ctx)
        return MeshGamesRuntime(
            store = store,
            nostrRepository = repo,
            meshProvider = { mesh },
            isPeerBlockedProvider = { it in blockedPeers },
            isPeerTrustedProvider = { it in trustedPeers }
        ).apply { start() }
    }

    @Test
    fun `unverified third-party Nostr script requires explicit risk confirmation before install`() {
        val runtime = createRuntime("1111111111111111")
        val (priv, pub) = NostrCrypto.generateKeyPair()
        val source = """
            function init(ctx) { return { v: 1 }; }
            function reduce(s, e, ctx) { return { state: s, effects: [] }; }
            function render(s, ctx) { return { header: { title: "Demo" }, blocks: [] }; }
        """.trimIndent()
        val ev = NostrEvent(
            pubkey = pub,
            createdAt = 1_766_918_400,
            kind = NostrKind.APP_GAME_SCRIPT,
            tags = listOf(
                listOf("d", "demo-game"),
                listOf("name", "Demo Game"),
                listOf("mpm", "false"),
                listOf("modes", "solo"),
                listOf("runtime", GameManifest.RUNTIME_ID),
                listOf("sha256", GameHashUtil.sha256Hex(source))
            ),
            content = source
        ).sign(priv)
        val pkg = GameNostrParser.parseAndVerifyGameEvent(ev).getOrThrow()

        // Without explicit risk acknowledgement, install fails closed
        assertTrue(runtime.installGame(pkg, userAcknowledgedRisks = false).isFailure)
        assertFalse(runtime.installedGames.value.any { it.pkg.manifest.slug == "demo-game" })

        // With explicit acknowledgement, install succeeds & pins exact SHA-256
        assertTrue(runtime.installGame(pkg, userAcknowledgedRisks = true).isSuccess)
        assertTrue(runtime.installedGames.value.any { it.pkg.manifest.sha256Hex == pkg.manifest.sha256Hex })
    }

    @Test
    fun `mpm chess challenge, gameplay, train disconnect pause, and automatic log-hash resync`() {
        val peerA = "aaaaaaaaaaaaaaaa"
        val peerB = "bbbbbbbbbbbbbbbb"
        lateinit var runtimeA: MeshGamesRuntime
        lateinit var runtimeB: MeshGamesRuntime
        var linkUp = true

        runtimeA = createRuntime(
            myPeerID = peerA,
            trustedPeers = setOf(peerB),
            onSignal = { target, payload ->
                if (!linkUp) return@createRuntime false
                if (target == peerB) runtimeB.onGameSignal(peerA, ByteArray(32), payload, System.currentTimeMillis())
                true
            }
        )
        runtimeB = createRuntime(
            myPeerID = peerB,
            trustedPeers = setOf(peerA),
            onSignal = { target, payload ->
                if (!linkUp) return@createRuntime false
                if (target == peerA) runtimeA.onGameSignal(peerB, ByteArray(32), payload, System.currentTimeMillis())
                true
            }
        )

        // 1. Peer A challenges Peer B to Chess over BLE MPM
        val matchA = runtimeA.challengePeer(peerB, "Bob", "chess").getOrThrow()
        assertEquals(MatchStatus.WAITING_ACCEPT, matchA.status)
        assertEquals(1, runtimeB.pendingChallenges.value.size)

        // 2. Peer B accepts -> both sides LIVE
        val matchB = runtimeB.acceptChallenge(matchA.matchIdHex).getOrThrow()
        assertEquals(MatchStatus.LIVE, matchB.status)
        assertEquals(MatchStatus.LIVE, runtimeA.activeMatches.value.first().status)

        // 3. Peer A makes move 1: e2 -> e4 (row 6 col 4 -> row 4 col 4)
        runtimeA.dispatchAction(matchA.matchIdHex, """{"type":"move","fr":6,"fc":4,"tr":4,"tc":4}""").getOrThrow()
        assertEquals(1, runtimeB.activeMatches.value.first().events.size)

        // 4. Simulated train-tunnel disconnect: link drops, Peer B pauses, Peer B moves locally on reconnect
        linkUp = false
        runtimeA.onPeerDisconnected(peerB)
        assertEquals(MatchStatus.PAUSED_RECONNECTING, runtimeA.activeMatches.value.first().status)

        // Peer B plays 1... e7 -> e5 while link is down (fails to deliver immediately)
        runtimeB.dispatchAction(matchA.matchIdHex, """{"type":"move","fr":1,"fc":4,"tr":3,"tc":4}""").getOrThrow()
        assertEquals(2, runtimeB.activeMatches.value.first().events.size)
        assertEquals(1, runtimeA.activeMatches.value.first().events.size)

        // 5. Link returns -> onPeerReady triggers automatic SYNC_REQUEST/SYNC_RESPONSE catch-up
        linkUp = true
        runtimeA.onPeerReady(peerB)
        assertEquals(2, runtimeA.activeMatches.value.first().events.size)
        assertEquals(MatchStatus.LIVE, runtimeA.activeMatches.value.first().status)
    }

    @Test
    fun `stranger challenge rate limiter caps spam and blocked peers are silently ignored`() {
        val runtime = createRuntime(
            myPeerID = "aaaaaaaaaaaaaaaa",
            blockedPeers = setOf("deadbeef00000001")
        )
        val sha = runtime.installedGames.value.first { it.pkg.manifest.slug == "chess" }.pkg.manifest.sha256Hex
        val shaBytes = GameHashUtil.hexToBytesOrNull(sha)!!

        // Blocked peer is ignored completely
        val blockedOffer = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.CHALLENGE_OFFER,
            matchId = ByteArray(16) { 9 },
            gameSlug = "chess",
            scriptSha256 = shaBytes,
            mode = "mpm_1v1"
        ).encode()!!
        runtime.onGameSignal("deadbeef00000001", ByteArray(32), blockedOffer, System.currentTimeMillis())
        assertTrue(runtime.pendingChallenges.value.isEmpty())

        // Stranger capped at 3 challenges per minute
        for (i in 1..5) {
            val offer = GameSignalPacket(
                subtype = GameSignalPacket.Subtype.CHALLENGE_OFFER,
                matchId = ByteArray(16) { i.toByte() },
                gameSlug = "chess",
                scriptSha256 = shaBytes,
                mode = "mpm_1v1"
            ).encode()!!
            runtime.onGameSignal("cccccccccccccccc", ByteArray(32), offer, System.currentTimeMillis())
        }
        assertEquals(3, runtime.pendingChallenges.value.size)
    }

    @Test
    fun `beacon ignores non-mpm games and panic wipe erases all runtime state`() {
        val sentBroadcasts = mutableListOf<ByteArray>()
        val runtime = createRuntime(
            myPeerID = "aaaaaaaaaaaaaaaa",
            onBroadcast = { sentBroadcasts += it; true }
        )

        // Install a synthetic non-MPM solo Nostr script to confirm beacons refuse non-MPM games
        val (priv, pub) = NostrCrypto.generateKeyPair()
        val soloSource = """
            function init(ctx) { return { n: 0 }; }
            function reduce(s, e, ctx) { return { state: s, effects: [] }; }
            function render(s, ctx) { return { header: { title: "Solo" }, blocks: [] }; }
        """.trimIndent()
        val soloEvent = NostrEvent(
            pubkey = pub,
            createdAt = 1_766_918_400,
            kind = NostrKind.APP_GAME_SCRIPT,
            tags = listOf(
                listOf("d", "solo-puzzle"),
                listOf("name", "Solo Puzzle"),
                listOf("mpm", "false"),
                listOf("modes", "solo"),
                listOf("runtime", GameManifest.RUNTIME_ID),
                listOf("sha256", GameHashUtil.sha256Hex(soloSource))
            ),
            content = soloSource
        ).sign(priv)
        val soloPkg = GameNostrParser.parseAndVerifyGameEvent(soloEvent).getOrThrow()
        runtime.installGame(soloPkg, userAcknowledgedRisks = true).getOrThrow()

        // Non-MPM game alone cannot activate the BLE beacon
        runtime.startOpenToPlayBeacon(setOf("solo-puzzle"), durationMinutes = 30, onlyWhileInGames = false)
        assertFalse(runtime.beaconState.value.isActive)

        // MPM game activates beacon and starts a local match
        runtime.startOpenToPlayBeacon(setOf("chess"), durationMinutes = 30, onlyWhileInGames = false)
        assertTrue(runtime.beaconState.value.isActive)
        val local = runtime.startLocalMatch("chess", GameMode.SOLO).getOrThrow()
        assertNotNull(local)
        assertEquals(1, runtime.activeMatches.value.size)

        // Panic wipe clears beacon, matches, installed list, and unregisters MeshGamesTraffic
        runtime.wipe()
        assertFalse(runtime.beaconState.value.isActive)
        assertTrue(runtime.activeMatches.value.isEmpty())
        assertTrue(runtime.installedGames.value.isEmpty())
        assertNull(MeshGamesTraffic.handler)
    }

    @Test
    fun `offline BLE Share and Play beams signed Nostr script and verifies before security gate`() {
        val peerA = "aaaaaaaaaaaaaaaa"
        val peerB = "bbbbbbbbbbbbbbbb"
        lateinit var runtimeA: MeshGamesRuntime
        lateinit var runtimeB: MeshGamesRuntime

        runtimeA = createRuntime(
            myPeerID = peerA,
            onSignal = { target, payload ->
                if (target == peerB) runtimeB.onGameSignal(peerA, ByteArray(32), payload, System.currentTimeMillis())
                true
            }
        )
        runtimeB = createRuntime(
            myPeerID = peerB,
            onSignal = { target, payload ->
                if (target == peerA) runtimeA.onGameSignal(peerB, ByteArray(32), payload, System.currentTimeMillis())
                true
            }
        )

        val (priv, pub) = NostrCrypto.generateKeyPair()
        val source = """
            function init(ctx) { return { turn: "p1", n: 0 }; }
            function reduce(s, e, ctx) { return { state: { turn: s.turn, n: s.n + 1 }, effects: [] }; }
            function render(s, ctx) { return { header: { title: "Beam Dice" }, blocks: [{ type: "text", body: "N=" + s.n }] }; }
        """.trimIndent()
        val ev = NostrEvent(
            pubkey = pub,
            createdAt = 1_766_918_400,
            kind = NostrKind.APP_GAME_SCRIPT,
            tags = listOf(
                listOf("d", "beam-dice"),
                listOf("name", "Beam Dice"),
                listOf("mpm", "true"),
                listOf("modes", "mpm_1v1"),
                listOf("caps", "mesh_1v1"),
                listOf("runtime", GameManifest.RUNTIME_ID),
                listOf("sha256", GameHashUtil.sha256Hex(source))
            ),
            content = source
        ).sign(priv)
        val pkg = GameNostrParser.parseAndVerifyGameEvent(ev).getOrThrow()
        runtimeA.installGame(pkg, userAcknowledgedRisks = true).getOrThrow()

        // Peer A offers script offline over BLE
        val beamId = runtimeA.offerScriptBeam(peerB, "beam-dice").getOrThrow()
        assertEquals(1, runtimeB.incomingBeams.value.size)
        assertNull(runtimeB.incomingBeams.value.first().completedPackage)

        // Peer B accepts download; coroutine streams chunks asynchronously
        runtimeB.acceptScriptBeam(beamId)
        val deadline = System.currentTimeMillis() + 3_000L
        while (runtimeB.incomingBeams.value.firstOrNull()?.completedPackage == null &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(25L)
        }
        val received = runtimeB.incomingBeams.value.first().completedPackage
        assertNotNull(received)
        assertEquals(pkg.manifest.sha256Hex, received!!.manifest.sha256Hex)

        // Receiver still enforces the unverified security confirmation gate before install
        assertTrue(runtimeB.installGame(received, userAcknowledgedRisks = false).isFailure)
        assertTrue(runtimeB.installGame(received, userAcknowledgedRisks = true).isSuccess)
    }
}
