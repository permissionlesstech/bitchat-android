package com.bitchat.android.testhook

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.SystemClock
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.features.voice.LiveTalker
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.geohash.Geohash
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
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
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerManager
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.model.ReactionTargets
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.noise.NoiseEncryptionService
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.noise.NoiseSessionManager
import com.bitchat.android.nostr.GeohashActivityMonitor
import com.bitchat.android.nostr.GeohashActivitySnapshot
import com.bitchat.android.nostr.GeohashChannelActivity
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedReaction
import com.bitchat.android.nostr.placefeed.PlaceFeedState
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.PrivateMessageArrivalOrder
import com.bitchat.android.ui.GeohashPickerActivity
import com.bitchat.android.ui.theme.ChatUiMode
import com.bitchat.android.ui.theme.ChatUiModeManager
import com.bitchat.android.ui.theme.ThemePreference
import com.bitchat.android.ui.theme.ThemePreferenceManager
import com.bitchat.android.util.hexEncodedString
import java.io.File
import java.security.MessageDigest
import java.util.Date
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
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
 * Debug-only demo content for the Google Play screenshots. See `tools/store_screenshots`.
 *
 * Everything is made up: people, messages, posts and places. People exist only in the local peer
 * table and stores, and nothing is sent. Run it on an offline emulator with fresh app data only;
 * it refuses an installation whose nickname a person chose.
 */
internal object StoreDemoSeeder {
    private const val TRANSPORT_ID = "store_demo"
    private const val PREFS = "bitchat_store_demo"
    private const val ME = "robin"
    /** A public landmark, far from anything a developer does: the middle of Yoyogi Park, Tokyo. */
    private const val LATITUDE = 35.6717
    private const val LONGITUDE = 139.6949

    private class Person(val name: String) {
        val noiseKey: ByteArray = sha256("store-demo:$name")
        val signingKey: ByteArray = sha256("store-demo-signing:$name")
        val fingerprint: String = sha256(noiseKey).hexEncodedString()
        val peerID: String = fingerprint.take(16)
    }

    private val people = listOf("maya", "juno", "theo", "kai", "lena", "otis", "noor", "sam").associateWith(::Person)
    private fun person(name: String) = people.getValue(name)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var presence: Job? = null
    private var speech: Job? = null
    private var globe: Job? = null

    suspend fun execute(context: Context, cmd: String, intent: Intent): JSONObject? {
        when (cmd) {
            "demo_seed" -> seed(context)
            "demo_theme" -> theme(context, intent)
            "demo_places" -> places(context)
            "demo_feed" -> feed(context)
            "demo_globe" -> watchGlobe(context)
            "demo_talk" -> talk(context, intent.getStringExtra("name"), intent.getStringExtra("group"))
            else -> return null
        }
        return JSONObject().put("status", "ok")
    }

    private suspend fun seed(context: Context) {
        val mesh = MeshServiceHolder.getUnifiedOrCreate(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val nickname = DataManager(context).loadNickname()
        check(prefs.getBoolean("seeded", false) || nickname.startsWith("anon")) {
            "refusing to seed: the nickname was chosen by a person"
        }
        prefs.edit().putBoolean("seeded", true).apply()
        DataManager(context).saveNickname(ME)
        AppStateStore.setNickname(ME)
        AppStateStore.clearPublicMessages()

        keepPresent(mesh)
        openSessions(mesh)
        val identity = SecureIdentityStateManager(context)
        listOf("maya", "lena").forEach { identity.setVerifiedFingerprint(person(it).fingerprint, true) }
        FavoritesPersistenceService.initialize(context)
        listOf("maya", "lena").forEach {
            FavoritesPersistenceService.shared.updateFavoriteStatus(person(it).noiseKey, it, true)
        }

        meshChat(context, mesh)
        people.values.forEach { AppStateStore.deletePrivateConversation(it.peerID) }
        GroupRuntime.getInstance(context).groups.value.forEach { AppStateStore.deletePrivateConversation(it.peerID) }
        arrivals.clear()
        privateChats(context, mesh)
        groups(context, mesh)
        deliver()
    }

    private class Arrival(val conversationID: String, val message: BitchatMessage, val isRead: Boolean)

    private val arrivals = mutableListOf<Arrival>()

    /** Hands in every private message in the order of its time, as if it had arrived just then. */
    private fun deliver() = arrivals.sortedBy { it.message.timestamp }.forEach { arrival ->
        PrivateMessageArrivalOrder.record(arrival.message.id, arrival.message.timestamp.time)
        AppStateStore.addPrivateMessage(arrival.conversationID, arrival.message, forceRead = arrival.isRead)
    }

    /** Peers are dropped after three quiet minutes, so they are heard again and again. */
    private fun keepPresent(mesh: MeshService) {
        presence?.cancel()
        presence = scope.launch {
            while (isActive) {
                val near = people.values.filter { it.name != "sam" }
                near.forEach { mesh.updatePeerInfo(it.peerID, it.name, it.noiseKey, it.signingKey, true) }
                AppStateStore.setTransportPeers(TRANSPORT_ID, near.map { it.peerID })
                AppStateStore.setTransportDirectPeers(TRANSPORT_ID, near.take(4).map { it.peerID })
                delay(15_000)
            }
        }
    }

    /**
     * Gives everyone near a finished handshake, so that screens count them as reachable. The sessions
     * hold no cipher: nothing can be sent or read through them.
     */
    private fun openSessions(mesh: MeshService) {
        val bluetooth = field(UnifiedMeshService::class.java, mesh, "bluetooth") as BluetoothMeshService
        val encryption = field(BluetoothMeshService::class.java, bluetooth, "encryptionService") as EncryptionService
        val noise = EncryptionService::class.java.getDeclaredMethod("getNoiseService")
            .apply { isAccessible = true }.invoke(encryption) as NoiseEncryptionService
        val manager = field(NoiseEncryptionService::class.java, noise, "sessionManager")
        @Suppress("UNCHECKED_CAST")
        val sessions = field(NoiseSessionManager::class.java, manager, "sessions") as MutableMap<String, NoiseSession>
        people.values.filter { it.name != "sam" }.forEach { person ->
            val session = NoiseSession(person.peerID, false, ByteArray(32), ByteArray(32), SystemClock::elapsedRealtime)
            NoiseSession::class.java.getDeclaredField("state").apply { isAccessible = true }
                .set(session, NoiseSession.NoiseSessionState.Established)
            sessions[person.peerID] = session
        }
        val peers = field(BluetoothMeshService::class.java, bluetooth, "peerManager") as PeerManager
        people.values.forEach { peers.storeFingerprintForPeer(it.peerID, it.noiseKey) }
    }

    // MARK: - Conversations

    private class Clock(minutesAgo: Int) {
        private var at = System.currentTimeMillis() - minutesAgo * 60_000L
        fun next(minutes: Double = 1.0): Date {
            at += (minutes * 60_000).toLong()
            return Date(at)
        }
    }

    private fun meshChat(context: Context, mesh: MeshService) {
        val clock = Clock(14)
        fun say(name: String?, text: String, minutes: Double = 1.0, type: BitchatMessageType = BitchatMessageType.Message) =
            BitchatMessage(
                sender = name ?: ME,
                senderPeerID = name?.let { person(it).peerID } ?: mesh.myPeerID,
                content = text,
                type = type,
                timestamp = clock.next(minutes),
                mentions = Regex("@(\\w+)").findAll(text).map { it.groupValues[1] }.toList().ifEmpty { null },
                deliveryStatus = if (name == null) DeliveryStatus.Sent else null,
                author = if (name == null) MessageAuthor.Me else MessageAuthor.Other
            ).also { AppStateStore.addPublicMessage(it) }

        fun react(target: BitchatMessage, emoji: String, vararg names: String?) = names.forEach { name ->
            say(name, MessageReactionCodec.encode(emoji, checkNotNull(ReactionTargets.targetID(target))), .001)
        }
        say("maya", "We made it in! Where are you all?")
        say("theo", "80,000 people and zero bars 📵")
        say(null, "Good thing we don't need any 😎")
        val view = say("juno", media(context, "stage.jpg"), 2.0, BitchatMessageType.Image)
        val front = say("juno", "Front left. This is UNREAL", .2)
        react(front, "🤩", "maya", "theo", "otis", "noor", null)
        react(front, "❤️", "kai", "maya")
        say("kai", MessageReplyCodec.encode(ReplyTarget(view.id, "juno", "Front left. This is UNREAL"), "Look for the giant flamingo @robin 🦩"), 1.0)
        say(null, "On my way, I've got fries 🍟")
    }

    private fun privateChats(context: Context, mesh: MeshService) {
        fun thread(name: String, minutesAgo: Int, unread: Boolean = false, build: Thread.() -> Unit) =
            Thread(person(name), mesh, Clock(minutesAgo), unread).build()

        thread("lena", 22) {
            hear("Power's out. No wifi, no signal 🕯️")
            hear(media(context, "cat.jpg"), BitchatMessageType.Image, 2.0)
            val manager = hear("The manager demands an explanation", minutes = .2)
            react(manager, "😂")
            say("Tell him we're working on it")
            hear(media(context, "voice.m4a"), BitchatMessageType.Audio, 2.0)
            val candle = say("Save me a candle, five minutes 🏃")
            react(candle, "❤️", mine = false)
        }
        thread("theo", 48, unread = true) {
            say("Got the spare battery?")
            hear("Yes, two of them 🔋")
            hear("Trade you one for a taco 🌮")
        }
        thread("maya", 64) {
            hear("Did you really just crowdsurf?")
            say("No comment 🏄")
        }
        thread("juno", 95) {
            hear(media(context, "clip.mp4"), BitchatMessageType.Video)
            say("What a night ✨")
        }
        thread("sam", 1500) {
            say("Back in town on Friday?")
            hear("Yep! Dumplings? 🥟")
        }
    }

    private class Thread(val person: Person, val mesh: MeshService, val clock: Clock, val unread: Boolean) {
        fun hear(text: String, type: BitchatMessageType = BitchatMessageType.Message, minutes: Double = 1.0) =
            add(false, text, type, minutes)

        fun say(text: String, type: BitchatMessageType = BitchatMessageType.Message, minutes: Double = 1.0) =
            add(true, text, type, minutes)

        fun react(target: BitchatMessage, emoji: String, mine: Boolean = true) =
            add(mine, MessageReactionCodec.encode(emoji, target.id), BitchatMessageType.Message, .001)

        private fun add(mine: Boolean, text: String, type: BitchatMessageType, minutes: Double): BitchatMessage {
            val at = clock.next(minutes)
            val message = BitchatMessage(
                sender = if (mine) ME else person.name,
                senderPeerID = if (mine) mesh.myPeerID else person.peerID,
                content = text,
                type = type,
                timestamp = at,
                isPrivate = true,
                recipientNickname = if (mine) person.name else ME,
                deliveryStatus = if (mine) DeliveryStatus.Read(person.name, at) else null,
                author = if (mine) MessageAuthor.Me else MessageAuthor.Other
            )
            arrivals += Arrival(person.peerID, message, isRead = !unread)
            return message
        }
    }

    // MARK: - Groups and their radar

    private suspend fun groups(context: Context, mesh: MeshService) {
        val runtime = GroupRuntime.getInstance(context)
        val me = GroupMember(
            fingerprint = checkNotNull(mesh.getIdentityFingerprint()),
            signingKey = checkNotNull(mesh.getSigningPublicKey()),
            nickname = ME
        )
        fun group(name: String, vararg members: String): BitchatGroup {
            val roster = members.map { person(it).run { GroupMember(fingerprint, signingKey, this.name) } } + me
            return BitchatGroup(sha256("store-demo-group:$name").copyOf(16), name, 1, roster, me.fingerprint)
        }
        val festival = group("Festival crew", "maya", "juno", "theo", "kai", "otis", "noor")
        val market = group("Night market", "lena", "otis", "noor")
        runtime.withCoordinator {
            val store = field(GroupEngine::class.java, runtime, "store")
            listOf(festival, market).forEach { group ->
                store.javaClass.methods.first { it.name.startsWith("accept") }
                    .invoke(store, group, GroupKey(sha256("store-demo-key:${group.name}")))
            }
        }
        listOf(festival, market).forEach { runtime.markSeen(it.peerID) }

        fun say(
            group: BitchatGroup,
            clock: Clock,
            name: String?,
            text: String,
            isRead: Boolean = true,
            type: BitchatMessageType = BitchatMessageType.Message
        ) {
            val fingerprint = name?.let { person(it).fingerprint } ?: me.fingerprint
            arrivals += Arrival(
                group.peerID,
                BitchatMessage(
                    sender = name ?: ME,
                    senderPeerID = fingerprint.take(BitchatGroup.SENDER_ID_LENGTH),
                    content = text,
                    type = type,
                    timestamp = clock.next(),
                    isPrivate = true,
                    deliveryStatus = if (name == null) DeliveryStatus.Sent else null,
                    author = if (name == null) MessageAuthor.Me else MessageAuthor.Other
                ),
                isRead
            )
        }
        Clock(26).let {
            say(festival, it, "theo", "Lost you all in the second song 😅")
            say(festival, it, "maya", "We're at the giant flamingo 🦩")
            say(festival, it, null, "Which one? I see two")
            say(festival, it, "theo", "There are THREE flamingos")
        }
        Clock(9).let {
            say(festival, it, "kai", media(context, "camp.jpg"), type = BitchatMessageType.Image)
            say(festival, it, "kai", "Camp is ready. Noodles at midnight 🍜")
            say(festival, it, "juno", "Everyone share your spot on the radar?")
            say(festival, it, null, "Done 🧭")
            say(festival, it, "noor", "Last one back does the dishes", isRead = false)
        }
        Clock(70).let {
            say(market, it, "otis", "Lights just came on")
            say(market, it, "noor", "By the dumpling stand 🥟")
        }

        val radar = field(GroupEngine::class.java, runtime, "crewRadar") as CrewRadarStore
        val now = System.currentTimeMillis()
        fun pin(name: String?, east: Double, north: Double, battery: Int, status: CrewCheckInStatus?, secondsAgo: Int) {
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
            val telemetry = CrewTelemetry(beacon, status?.let { CrewCheckInPayload(it, battery) })
            radar.record(festival.peerID, name?.let { person(it).fingerprint } ?: me.fingerprint, name ?: ME, telemetry, now - secondsAgo * 1000L)
        }
        radar.startSharing(festival.peerID, CrewShareDuration.DEFAULT)
        pin(null, 0.0, 0.0, 78, CrewCheckInStatus.MOVING, 5)
        pin("maya", 105.0, 120.0, 82, CrewCheckInStatus.AT_MEETUP, 20)
        pin("juno", 190.0, -60.0, 64, CrewCheckInStatus.SAFE, 40)
        pin("theo", -150.0, 70.0, 91, CrewCheckInStatus.MOVING, 12)
        pin("kai", -75.0, -165.0, 47, CrewCheckInStatus.SAFE, 65)
        pin("otis", -45.0, 195.0, 58, CrewCheckInStatus.SAFE, 30)
        pin("noor", 70.0, -190.0, 73, CrewCheckInStatus.MOVING, 15)
    }

    // MARK: - Walkie-talkie

    /** Lets [name] talk live, or everyone be quiet when it is null. The levels follow made-up speech. */
    private fun talk(context: Context, name: String?, groupName: String?) {
        val voice = LiveVoiceManager.getInstance(context)
        val talkers = flow<List<LiveTalker>>(LiveVoiceManager::class.java, voice, "_activeTalkers")
        val level = flow<Float>(LiveVoiceManager::class.java, voice, "_playbackLevel")
        speech?.cancel()
        if (name == null) {
            talkers.value = emptyList()
            level.value = 0f
            return
        }
        val groupID = groupName?.let { wanted ->
            GroupRuntime.getInstance(context).groups.value.first { it.name == wanted }.peerID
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

    // MARK: - Places

    private fun places(context: Context) {
        val names = flow<Map<GeohashChannelLevel, String>>(
            LocationChannelManager::class.java, LocationChannelManager.getInstance(context), "_locationNames"
        )
        val known = listOf("Yoyogi Park", "Jingumae", "Shibuya", "Tokyo", "Kanto", "Japan")
        val levels = GeohashChannelLevel.entries.sortedByDescending { it.precision }
        names.value = levels.zip(if (levels.size > 5) known else known.drop(1)).toMap()
    }

    /** Fills the place that is open in Place Feed. */
    private fun feed(context: Context) {
        val manager = PlaceFeedManager.getInstance()
        val type = PlaceFeedManager::class.java
        val now = System.currentTimeMillis() / 1000
        val cell = Geohash.encode(LATITUDE, LONGITUDE, 6)
        fun key(name: String) = sha256("store-demo-place:$name").hexEncodedString()
        fun post(name: String, minutesAgo: Int, text: String, hours: Int?, pow: Int = 0, root: String? = null, photo: String? = null) = PlaceFeedPost(
            id = sha256("store-demo-post:$name:$text").hexEncodedString(),
            pubkey = key(name),
            content = text,
            createdAtSeconds = now - minutesAgo * 60L,
            nickname = name,
            geohash = cell,
            expiresAtSeconds = hours?.let { now + it * 3600L + 1200 },
            rootEventId = root,
            replyToEventId = root,
            powDifficulty = pow,
            attachments = listOfNotNull(photo?.let { feedPhoto(context, it) })
        )
        val food = post("aiko", 4, "The tiny ramen stand is back, and there's hardly a queue 🍜", 5, 16, photo = "ramen.jpg")
        val music = post("hana", 18, "Secret jazz set by the fountain at 21:00. Bring a blanket and warm socks 🎷", 3, 16)
        val keys = post("milo", 37, "Found keys near the north gate. Tell me what's on the keychain and they're yours.", 22)
        val run = post("ren", 64, "Sunday morning run, all paces welcome. 8:00 at the big oak.", 23)
        val target = flow<PlaceFeedTarget?>(type, manager, "_target")
        target.value = checkNotNull(target.value) { "open a place first" }.copy(locationName = "Yoyogi Park")
        flow<List<PlaceFeedPost>>(type, manager, "_posts").value = listOf(food, music, keys, run)
        flow<Map<String, List<PlaceFeedPost>>>(type, manager, "_repliesByRootId").value = mapOf(
            music.id to listOf(post("ren", 9, "On my way!", 3, root = music.id), post("aiko", 6, "Saving seats", 3, root = music.id)),
            keys.id to listOf(post("hana", 21, "A little blue whale?", 22, root = keys.id)),
            food.id to listOf(
                post("milo", 3, "Best news today", 5, root = food.id),
                post("ren", 2, "Running. Literally", 5, root = food.id),
                post("hana", 1, "Save me an egg!", 5, root = food.id)
            )
        )
        flow<Map<String, List<PlaceFeedReaction>>>(type, manager, "_reactionsByPostId").value = mapOf(
            music.id to listOf(PlaceFeedReaction("🔥", 18, false), PlaceFeedReaction("❤️", 7, true)),
            keys.id to listOf(PlaceFeedReaction("👍", 5, false)),
            food.id to listOf(PlaceFeedReaction("🤤", 24, true), PlaceFeedReaction("❤️", 11, false)),
            run.id to listOf(PlaceFeedReaction("👍", 8, true))
        )
        flow<PlaceFeedState>(type, manager, "_state").value = PlaceFeedState.READY
        flow<Boolean>(type, manager, "_initialLoadComplete").value = true
        flow<Any?>(type, manager, "_error").value = null
    }

    /** Puts a photo where Place Feed keeps the ones it has loaded, so that nothing is fetched. */
    private fun feedPhoto(context: Context, name: String): NostrProtocol.MediaAttachment {
        val bytes = File(media(context, name)).readBytes()
        val hash = sha256(bytes).hexEncodedString()
        PlaceFeedMediaService::class.java.getDeclaredMethod("putCached", String::class.java, ByteArray::class.java)
            .apply { isAccessible = true }.invoke(PlaceFeedMediaService, hash, bytes)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        return NostrProtocol.MediaAttachment(
            "https://example.invalid/$name", "image/jpeg", hash, bytes.size, "${size.outWidth}x${size.outHeight}"
        )
    }

    /** Shows made-up activity on the globe the next time it opens, and turns it to the Americas. */
    private fun watchGlobe(context: Context) {
        val app = context.applicationContext as Application
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                val monitor = runCatching {
                    (field(activity.javaClass, activity, "activityMonitor\$delegate") as Lazy<*>).value as GeohashActivityMonitor
                }.getOrNull() ?: return
                app.unregisterActivityLifecycleCallbacks(this)
                globe?.cancel()
                globe = scope.launch(Dispatchers.Main) {
                    delay(600)
                    monitor.stop()
                    flow<GeohashActivitySnapshot>(monitor.javaClass, monitor, "_snapshot").value = activity()
                    flow<GeohashActivityMonitor.Status>(monitor.javaClass, monitor, "_status").value =
                        GeohashActivityMonitor.Status.LIVE
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity is GeohashPickerActivity) {
                    activity.intent.putExtra(GeohashPickerActivity.EXTRA_INITIAL_GEOHASH, Geohash.encode(22.0, -62.0, 3))
                }
            }

            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun activity(): GeohashActivitySnapshot {
        val random = Random(7)
        val cities = listOf(
            35.68 to 139.69, 37.57 to 126.98, 31.23 to 121.47, 22.32 to 114.17, 25.03 to 121.56, 14.6 to 120.98,
            1.35 to 103.82, -6.2 to 106.85, 13.76 to 100.5, 21.03 to 105.85, 10.82 to 106.63, 19.08 to 72.88,
            28.61 to 77.21, 12.97 to 77.59, 23.81 to 90.41, 27.72 to 85.32, 24.86 to 67.0, 25.2 to 55.27,
            41.01 to 28.98, 30.04 to 31.24, 6.52 to 3.38, -1.29 to 36.82, -33.92 to 18.42, 5.6 to -0.19,
            52.52 to 13.4, 48.86 to 2.35, 51.51 to -0.13, 40.42 to -3.7, 38.72 to -9.14, 41.9 to 12.5,
            59.33 to 18.07, 52.23 to 21.01, 50.45 to 30.52, 40.71 to -74.0, 34.05 to -118.24, 41.88 to -87.63,
            19.43 to -99.13, 4.71 to -74.07, -12.05 to -77.04, -23.55 to -46.63, -34.6 to -58.38, -33.45 to -70.67,
            -33.87 to 151.21, -37.81 to 144.96, -36.85 to 174.76, 43.06 to 141.35, 34.69 to 135.5, 33.59 to 130.4,
            47.61 to -122.33, 37.77 to -122.42, 43.65 to -79.38, 29.76 to -95.37, 25.76 to -80.19, 39.74 to -104.99,
            45.5 to -73.57, 49.28 to -123.12, 18.49 to -69.93, 10.48 to -66.9, -0.18 to -78.47, -12.97 to -38.5,
            64.15 to -21.94, 53.35 to -6.26, 59.91 to 10.75, 60.17 to 24.94, 47.5 to 19.04, 37.98 to 23.73,
            33.57 to -7.59, 36.75 to 3.06, 14.72 to -17.47, 9.06 to 7.49, 0.35 to 32.58, -26.2 to 28.05,
            9.01 to 38.75, -18.88 to 47.51, 41.3 to 69.24, 43.24 to 76.89, 47.89 to 106.91, 34.56 to 69.21,
            6.93 to 79.86, 30.57 to 104.07, 39.9 to 116.41, -31.95 to 115.86, -27.47 to 153.03, 21.31 to -157.86
        )
        val channels = cities.map { (latitude, longitude) ->
            // Few places are very busy.
            val people = 3 + random.nextDouble().pow(1.8).times(46).toInt()
            GeohashChannelActivity(
                geohash = Geohash.encode(latitude, longitude, 5),
                latitude = latitude,
                longitude = longitude,
                online = people * 2 / 3,
                chatters = people / 2,
                messages = people * 3,
                people = people,
                lastActiveAt = System.currentTimeMillis() / 1000 - random.nextInt(20, 900)
            )
        }.sortedByDescending { it.people }
        return GeohashActivitySnapshot(channels, channels.sumOf { it.online }, channels.size)
    }

    // MARK: - Support

    private fun theme(context: Context, intent: Intent) {
        intent.getStringExtra("theme")?.let { ThemePreferenceManager.set(context, ThemePreference.valueOf(it)) }
        intent.getStringExtra("mode")?.let { ChatUiModeManager.set(context, ChatUiMode.valueOf(it)) }
    }

    /**
     * A fresh copy of a file the capture script put into the app's files. The app deletes the media
     * of a deleted chat, so the original is never handed out.
     */
    private fun media(context: Context, name: String): String {
        val original = File(context.filesDir, "store_demo/$name")
        check(original.exists()) { "missing demo media: $name" }
        val copy = File(context.cacheDir, "store_demo/${UUID.randomUUID()}-$name")
        return original.copyTo(copy).absolutePath
    }

    private fun field(type: Class<*>, target: Any, name: String): Any =
        checkNotNull(type.getDeclaredField(name).apply { isAccessible = true }.get(target))

    @Suppress("UNCHECKED_CAST")
    private fun <T> flow(type: Class<*>, target: Any, name: String): MutableStateFlow<T> =
        field(type, target, name) as MutableStateFlow<T>

    private fun sha256(text: String): ByteArray = sha256(text.toByteArray())
    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}
