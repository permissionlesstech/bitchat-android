package com.bitchat.watch.testhook

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.features.voice.LiveTalker
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.CrewCheckInPayload
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewLocationBeacon
import com.bitchat.android.groups.CrewRadarStore
import com.bitchat.android.groups.CrewShareDuration
import com.bitchat.android.groups.CrewTelemetry
import com.bitchat.android.groups.GroupEngine
import com.bitchat.android.groups.GroupKey
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshCore
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.noise.NoiseEncryptionService
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.noise.NoiseSessionManager
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.util.hexEncodedString
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.mesh.WearMeshService
import java.io.File
import java.security.MessageDigest
import java.util.Date
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Debug-only content for the Play Store screenshots of the watch: the same made-up people, group and
 * place as `StoreDemoSeeder` on the phone. No packet is sent. Seeding is refused when the nickname
 * was chosen by a person. `tools/store_screenshots` drives it.
 */
internal object WearStoreDemoSeeder {
    private const val ME = "robin"
    private const val PREFS = "bitchat_watch_store_demo"
    private const val TRANSPORT_ID = "store_demo"

    // A public park, far from anyone who works on this.
    private const val LATITUDE = 35.6717
    private const val LONGITUDE = 139.6949

    private class Person(val name: String) {
        val noiseKey: ByteArray = sha256("store-demo:$name")
        val signingKey: ByteArray = sha256("store-demo-signing:$name")
        val fingerprint: String = sha256(noiseKey).hexEncodedString()
        val peerID: String = fingerprint.take(16)
    }

    private val people = listOf("maya", "juno", "theo", "kai", "lena").associateWith(::Person)
    private fun person(name: String) = people.getValue(name)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var presence: Job? = null
    private var speech: Job? = null

    suspend fun execute(context: Context, cmd: String, intent: Intent): JSONObject? {
        when (cmd) {
            "demo_seed" -> seed(context)
            "demo_talk" -> talk(context, intent.getStringExtra("name"), intent.getStringExtra("group"))
            else -> return null
        }
        return JSONObject().put("status", "ok")
    }

    private suspend fun seed(context: Context) {
        val mesh = WearMeshService.getOrCreate(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        check(prefs.getBoolean("seeded", false) || mesh.nickname == "watch-${mesh.myPeerID.take(4)}") {
            "refusing to seed: the nickname was chosen by a person"
        }
        prefs.edit().putBoolean("seeded", true).apply()
        if (mesh.nickname != ME) mesh.setNickname(ME)

        keepPresent(mesh)
        openSessions(mesh)
        val identity = SecureIdentityStateManager(context)
        listOf("maya", "theo").forEach { identity.setVerifiedFingerprint(person(it).fingerprint, true) }

        AppStateStore.clearPublicMessages()
        meshChat(context, mesh)
        AppStateStore.deletePrivateConversation(person("maya").peerID)
        privateChat(mesh)
        crew(context, mesh)
    }

    /** Peers are dropped after some quiet minutes, so they are heard again and again. */
    private fun keepPresent(mesh: WearMeshService) {
        val core = core(mesh)
        fun hear() {
            people.values.forEach { core.updatePeerInfo(it.peerID, it.name, it.noiseKey, it.signingKey, true) }
            AppStateStore.setTransportPeers(TRANSPORT_ID, people.values.map { it.peerID })
            AppStateStore.setTransportDirectPeers(TRANSPORT_ID, people.values.map { it.peerID })
        }
        hear()
        presence?.cancel()
        presence = scope.launch {
            while (isActive) {
                delay(15_000)
                hear()
            }
        }
    }

    /** Finished handshakes without a cipher: people count as reachable, but nothing can be sent. */
    private fun openSessions(mesh: WearMeshService) {
        val noise = EncryptionService::class.java.getDeclaredMethod("getNoiseService")
            .apply { isAccessible = true }.invoke(mesh.encryptionService) as NoiseEncryptionService
        val manager = field(NoiseEncryptionService::class.java, noise, "sessionManager")
        @Suppress("UNCHECKED_CAST")
        val sessions = field(NoiseSessionManager::class.java, manager, "sessions") as MutableMap<String, NoiseSession>
        people.values.forEach { person ->
            val session = NoiseSession(person.peerID, false, ByteArray(32), ByteArray(32), SystemClock::elapsedRealtime)
            NoiseSession::class.java.getDeclaredField("state").apply { isAccessible = true }
                .set(session, NoiseSession.NoiseSessionState.Established)
            sessions[person.peerID] = session
        }
        val peers = field(MeshCore::class.java, core(mesh), "peerManager") as com.bitchat.android.mesh.PeerManager
        people.values.forEach { peers.storeFingerprintForPeer(it.peerID, it.noiseKey) }
    }

    // MARK: - Conversations

    private fun minutesAgo(minutes: Double) = Date(System.currentTimeMillis() - (minutes * 60_000).toLong())

    private fun meshChat(context: Context, mesh: WearMeshService) {
        fun say(name: String?, minutes: Double, text: String, type: BitchatMessageType = BitchatMessageType.Message) =
            BitchatMessage(
                sender = name ?: ME,
                senderPeerID = name?.let { person(it).peerID } ?: mesh.myPeerID,
                content = text,
                type = type,
                timestamp = minutesAgo(minutes),
                author = if (name == null) MessageAuthor.Me else MessageAuthor.Other
            ).also(AppStateStore::addPublicMessage)
        say("theo", 13.0, "No signal up here at all 😅")
        say("maya", 12.0, "Good thing this doesn't need any")
        File(context.filesDir, "store_demo/ridge.jpg").takeIf(File::exists)
            ?.let { say("juno", 9.0, it.absolutePath, BitchatMessageType.Image) }
        val lookout = say("juno", 8.9, "Up at the lookout, come quick!")
        listOf("maya", "theo", "kai").forEachIndexed { index, name ->
            say(name, 8.8 - index * .1, MessageReactionCodec.encode("🔥", lookout.id))
        }
        say(null, 7.0, "On my way!")
    }

    private fun privateChat(mesh: WearMeshService) {
        val maya = person("maya")
        fun add(mine: Boolean, minutes: Double, text: String) {
            val at = minutesAgo(minutes)
            AppStateStore.addPrivateMessage(
                maya.peerID,
                BitchatMessage(
                    sender = if (mine) ME else maya.name,
                    senderPeerID = if (mine) mesh.myPeerID else maya.peerID,
                    content = text,
                    timestamp = at,
                    isPrivate = true,
                    recipientNickname = if (mine) maya.name else ME,
                    deliveryStatus = if (mine) DeliveryStatus.Read(maya.name, at) else null,
                    author = if (mine) MessageAuthor.Me else MessageAuthor.Other
                ),
                forceRead = true
            )
        }
        add(false, 20.0, "Take the left trail, it's prettier")
        add(true, 18.0, "Wow, what a view")
        add(false, 13.0, "Stay right there!")
        add(true, 12.0, "Not going anywhere ☕️")
    }

    // MARK: - Group and radar

    private suspend fun crew(context: Context, mesh: WearMeshService) {
        val runtime = WearGroupRuntime.getInstance(context)
        val me = GroupMember(mesh.getIdentityFingerprint(), checkNotNull(mesh.getSigningPublicKey()), ME)
        val roster = listOf("maya", "juno", "theo", "kai")
            .map { person(it).run { GroupMember(fingerprint, signingKey, name) } } + me
        val group = BitchatGroup(sha256("store-demo-group:Summit").copyOf(16), "Summit", 1, roster, me.fingerprint)
        runtime.withCoordinator {
            val store = field(GroupEngine::class.java, runtime, "store")
            store.javaClass.methods.first { it.name.startsWith("accept") }
                .invoke(store, group, GroupKey(sha256("store-demo-key:${group.name}")))
        }
        runtime.markSeen(group.peerID)
        AppStateStore.deletePrivateConversation(group.peerID)
        fun say(name: String?, minutes: Double, text: String) = AppStateStore.addPrivateMessage(
            group.peerID,
            BitchatMessage(
                sender = name ?: ME,
                senderPeerID = (name?.let { person(it).fingerprint } ?: me.fingerprint).take(BitchatGroup.SENDER_ID_LENGTH),
                content = text,
                timestamp = minutesAgo(minutes),
                isPrivate = true,
                deliveryStatus = if (name == null) DeliveryStatus.Sent else null,
                author = if (name == null) MessageAuthor.Me else MessageAuthor.Other
            ),
            forceRead = true
        )
        say("juno", 8.0, "Everyone share your spot on the radar?")
        say(null, 7.0, "Done 🧭")
        say("kai", 6.0, "Last one up makes coffee")

        val radar = field(GroupEngine::class.java, runtime, "crewRadar") as CrewRadarStore
        radar.startSharing(group.peerID, CrewShareDuration.THREE_HOURS)
        fun pin(name: String?, east: Double, north: Double, battery: Int, status: CrewCheckInStatus, secondsAgo: Int) {
            val beacon = checkNotNull(
                CrewLocationBeacon.of(
                    latitude = LATITUDE + north / 111_320.0,
                    longitude = LONGITUDE + east / (111_320.0 * cos(LATITUDE * PI / 180)),
                    accuracyMeters = 8,
                    headingDegrees = null,
                    batteryPercent = battery,
                    ttlSeconds = 14_400
                )
            )
            radar.record(
                group.peerID, name?.let { person(it).fingerprint } ?: me.fingerprint, name ?: ME,
                CrewTelemetry(beacon, CrewCheckInPayload(status, battery)),
                System.currentTimeMillis() - secondsAgo * 1000L
            )
        }
        pin(null, 0.0, 0.0, 78, CrewCheckInStatus.MOVING, 5)
        pin("maya", 105.0, 120.0, 82, CrewCheckInStatus.AT_MEETUP, 20)
        pin("juno", 190.0, -60.0, 64, CrewCheckInStatus.SAFE, 40)
        pin("theo", -95.0, 170.0, 91, CrewCheckInStatus.MOVING, 12)
        pin("kai", -185.0, -35.0, 47, CrewCheckInStatus.SAFE, 65)
    }

    // MARK: - Walkie-talkie

    /** Lets [name] talk live, or everyone be quiet when it is null. The levels follow made-up speech. */
    private fun talk(context: Context, name: String?, groupName: String?) {
        val voice = LiveVoiceManager.getInstance(context)
        val talkers = flow<List<LiveTalker>>(voice, "_activeTalkers")
        val level = flow<Float>(voice, "_playbackLevel")
        speech?.cancel()
        if (name == null) {
            talkers.value = emptyList()
            level.value = 0f
            return
        }
        val groupID = groupName?.let { wanted ->
            WearGroupRuntime.getInstance(context).groups.value.first { it.name == wanted }.peerID
        }
        talkers.value = listOf(
            LiveTalker(
                person(name).peerID, name,
                if (groupID == null) LiveVoiceScope.PUBLIC_MESH else LiveVoiceScope.GROUP, groupID
            )
        )
        speech = scope.launch {
            val random = Random(name.hashCode())
            var t = random.nextDouble(10.0)
            while (isActive) {
                t += .04
                val phrase = abs(sin(t * 1.1) * sin(t * .43 + 1)).let { if (it < .12) 0.0 else it }
                level.value = (phrase * (.35 + .65 * abs(sin(t * 7.3))) * (.7 + random.nextDouble(.5))).coerceIn(0.0, 1.0).toFloat()
                delay(40)
            }
        }
    }

    // MARK: - Helpers

    private fun core(mesh: WearMeshService) = field(WearMeshService::class.java, mesh, "meshCore") as MeshCore

    private fun field(type: Class<*>, target: Any, name: String): Any =
        checkNotNull(type.getDeclaredField(name).apply { isAccessible = true }.get(target))

    @Suppress("UNCHECKED_CAST")
    private fun <T> flow(target: LiveVoiceManager, name: String) =
        field(LiveVoiceManager::class.java, target, name) as MutableStateFlow<T>

    private fun sha256(text: String): ByteArray = sha256(text.toByteArray())
    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}
