package com.bitchat.android.testhook

import android.content.Context
import android.content.Intent
import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.bridge.GeohashValidation
import com.bitchat.android.bridge.fromNostrEvent
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.NostrCarrierPacket
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.service.MeshServiceHolder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Debug-only Mesh Lab hooks for Internet Gateway & Mesh Bridge validation.
 *
 * Uses strictly synthetic geohash strings and synthetic derived keys — never reads device GPS.
 */
internal object BridgeTestHook {
    private const val DEFAULT_TIMEOUT_MS = 30_000L

    suspend fun execute(context: Context, cmd: String, intent: Intent): JSONObject? {
        val runtime = BridgeRuntime.getInstance(context)
        return when (cmd) {
            "bridge_set" -> bridgeSet(runtime, intent)
            "bridge_state" -> bridgeState(runtime)
            "bridge_wait_peer" -> bridgeWaitPeer(runtime, intent)
            "bridge_select_channel" -> selectSyntheticChannel(context, intent)
            "gateway_uplink_send" -> gatewayUplinkSend(intent)
            "gateway_downlink_inject" -> gatewayDownlinkInject(runtime, intent)
            "bridge_uplink_send" -> bridgeUplinkSend(intent)
            "bridge_downlink_inject" -> bridgeDownlinkInject(runtime, intent)
            "channel_recv" -> channelRecv(intent)
            "public_recv" -> publicRecv(intent)
            "public_timeline" -> publicTimeline()
            else -> null
        }
    }

    private suspend fun bridgeSet(runtime: BridgeRuntime, intent: Intent): JSONObject {
        if (intent.hasExtra("enabled")) {
            runtime.setEnabled(intent.getBooleanExtra("enabled", false))
        }
        if (intent.hasExtra("nearby_only")) {
            runtime.setNearbyOnly(intent.getBooleanExtra("nearby_only", false))
        }
        if (intent.hasExtra("cell")) {
            val rawCell = intent.getStringExtra("cell")?.takeIf { it.isNotBlank() }
            runtime.updateLocationCell(rawCell, liveLocationToken = null)
        }
        // Let serial coordinator settle before snapshotting diagnostics.
        delay(200)
        return bridgeState(runtime)
    }

    private suspend fun bridgeState(runtime: BridgeRuntime): JSONObject {
        val diag = runtime.snapshotDiagnostics()
        val mesh = MeshServiceHolder.unifiedMeshService
        val peerCaps = JSONArray()
        mesh?.getPeerNicknames()?.keys?.forEach { peerId ->
            val info = mesh.getPeerInfo(peerId) ?: return@forEach
            peerCaps.put(
                JSONObject()
                    .put("peer_id", info.id)
                    .put("nickname", info.nickname)
                    .put("connected", info.isConnected)
                    .put("gateway", info.capabilities?.contains(PeerCapabilities.GATEWAY) == true)
                    .put("bridge", info.capabilities?.contains(PeerCapabilities.BRIDGE) == true)
                    .put("bridge_geohash", info.bridgeGeohash)
            )
        }
        return JSONObject()
            .put("status", "ok")
            .put("enabled", diag.enabled)
            .put("nearby_only", diag.nearbyOnly)
            .put("active_cell", diag.activeCell)
            .put("gateway_peers", JSONArray(diag.gatewayPeers))
            .put("bridge_peers", JSONArray(diag.bridgePeers))
            .put("peer_caps", peerCaps)
            .put(
                "bridged_participants",
                JSONArray(
                    diag.participants.map {
                        JSONObject()
                            .put("pubkey", it.pubkey)
                            .put("display_name", it.displayName)
                    }
                )
            )
            .put("gateway_uplinks_sent", diag.telemetry.gatewayUplinksSent)
            .put("gateway_uplinks_accepted", diag.telemetry.gatewayUplinksAccepted)
            .put("gateway_downlinks_sent", diag.telemetry.gatewayDownlinksSent)
            .put("gateway_downlinks_received", diag.telemetry.gatewayDownlinksReceived)
            .put("bridge_uplinks_sent", diag.telemetry.bridgeUplinksSent)
            .put("bridge_uplinks_accepted", diag.telemetry.bridgeUplinksAccepted)
            .put("bridge_downlinks_sent", diag.telemetry.bridgeDownlinksSent)
            .put("bridge_downlinks_received", diag.telemetry.bridgeDownlinksReceived)
            .put("bridge_rendezvous_injected", diag.telemetry.bridgeRendezvousInjected)
    }

    private suspend fun bridgeWaitPeer(runtime: BridgeRuntime, intent: Intent): JSONObject {
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_TIMEOUT_MS)
        val expectedCell = intent.getStringExtra("cell")?.takeIf { it.isNotBlank() }
        val requireGateway = intent.getBooleanExtra("require_gateway", true)
        val requireBridge = intent.getBooleanExtra("require_bridge", true)
        val deadline = System.currentTimeMillis() + timeoutMs
        var matched = false
        while (System.currentTimeMillis() < deadline) {
            val mesh = MeshServiceHolder.unifiedMeshService
            val diag = runtime.snapshotDiagnostics()
            val hasGw = !requireGateway || diag.gatewayPeers.isNotEmpty()
            val hasBr = !requireBridge || diag.bridgePeers.isNotEmpty()
            val hasCell = expectedCell == null || diag.bridgePeers.any { peerId ->
                mesh?.getPeerInfo(peerId)?.bridgeGeohash == expectedCell
            }
            if (hasGw && hasBr && hasCell) {
                matched = true
                break
            }
            delay(300)
        }
        return bridgeState(runtime)
            .put("status", if (matched) "ok" else "error")
            .put("matched", matched)
    }

    private fun selectSyntheticChannel(context: Context, intent: Intent): JSONObject {
        val rawGeohash = intent.getStringExtra("geohash")?.trim().orEmpty()
        val manager = LocationChannelManager.getInstance(context)
        if (rawGeohash.isEmpty()) {
            manager.select(ChannelID.Mesh)
            return JSONObject().put("status", "ok").put("channel", "mesh")
        }
        val canonical = GeohashValidation.canonicalize(rawGeohash)
            ?: return JSONObject().put("status", "error").put("error", "invalid geohash")
        val level = when (canonical.length) {
            in 1..2 -> GeohashChannelLevel.REGION
            in 3..4 -> GeohashChannelLevel.PROVINCE
            5 -> GeohashChannelLevel.CITY
            6 -> GeohashChannelLevel.NEIGHBORHOOD
            7 -> GeohashChannelLevel.BLOCK
            else -> GeohashChannelLevel.BUILDING
        }
        manager.select(ChannelID.Location(GeohashChannel(level, canonical)))
        return JSONObject().put("status", "ok").put("channel", "geo:$canonical")
    }

    /**
     * Signs a synthetic kind-20000 geohash event and sends it as a directed `TO_GATEWAY` (0x01)
     * carrier over live BLE to [peer] (testing the exact wire path even when lab Wi-Fi is on).
     */
    private suspend fun gatewayUplinkSend(intent: Intent): JSONObject {
        val peerId = intent.required("peer")
        val geohash = GeohashValidation.canonicalize(intent.required("geohash"))
            ?: return JSONObject().put("status", "error").put("error", "invalid geohash")
        val content = intent.required("content")
        val nickname = intent.getStringExtra("nickname") ?: "lab_offline"
        val identity = NostrIdentity.generate()
        val event = NostrProtocol.createEphemeralGeohashEvent(
            content = content,
            geohash = geohash,
            senderIdentity = identity,
            nickname = nickname,
            teleported = true
        )
        val carrier = NostrCarrierPacket.fromNostrEvent(
            NostrCarrierPacket.Direction.TO_GATEWAY,
            geohash,
            event
        ) ?: return JSONObject().put("status", "error").put("error", "encode failed")
        val sent = MeshServiceHolder.unifiedMeshService
            ?.sendNostrCarrier(carrier.encode(), recipientPeerID = peerId) == true
        return JSONObject()
            .put("status", if (sent) "ok" else "error")
            .put("event_id", event.id)
            .put("geohash", geohash)
            .put("peer", peerId)
    }

    /**
     * Injects a locally signed synthetic kind-20000 event into `GatewayEngine.rebroadcastRelayEvent`
     * to trigger a real `FROM_GATEWAY` (0x02) broadcast over live BLE.
     */
    private suspend fun gatewayDownlinkInject(
        runtime: BridgeRuntime,
        intent: Intent
    ): JSONObject {
        val geohash = GeohashValidation.canonicalize(intent.required("geohash"))
            ?: return JSONObject().put("status", "error").put("error", "invalid geohash")
        val content = intent.required("content")
        val nickname = intent.getStringExtra("nickname") ?: "lab_remote_geo"
        val identity = NostrIdentity.generate()
        val event = NostrProtocol.createEphemeralGeohashEvent(
            content = content,
            geohash = geohash,
            senderIdentity = identity,
            nickname = nickname,
            teleported = true
        )
        runtime.handleSyntheticGatewayDownlink(event, geohash)
        return JSONObject()
            .put("status", "ok")
            .put("event_id", event.id)
            .put("geohash", geohash)
    }

    /** Sends a signed synthetic kind-20000 bridge event as a directed `TO_BRIDGE` (0x03) carrier. */
    private fun bridgeUplinkSend(intent: Intent): JSONObject {
        val peerId = intent.required("peer")
        val cell = GeohashValidation.canonicalBridgeCell(intent.required("cell"))
            ?: return JSONObject().put("status", "error").put("error", "invalid cell")
        val content = intent.required("content")
        val nickname = intent.getStringExtra("nickname") ?: "lab_island_a"
        val identity = NostrIdentity.generate()
        val event = NostrProtocol.createBridgeMeshEvent(
            content = content,
            cell = cell,
            senderIdentity = identity,
            nickname = nickname
        )
        val carrier = NostrCarrierPacket.fromNostrEvent(
            NostrCarrierPacket.Direction.TO_BRIDGE,
            cell,
            event
        ) ?: return JSONObject().put("status", "error").put("error", "encode failed")
        val sent = MeshServiceHolder.unifiedMeshService
            ?.sendNostrCarrier(carrier.encode(), recipientPeerID = peerId) == true
        return JSONObject()
            .put("status", if (sent) "ok" else "error")
            .put("event_id", event.id)
            .put("cell", cell)
            .put("peer", peerId)
    }

    /**
     * Injects a signed synthetic remote rendezvous event into `BridgeEngine.handleRendezvousEvent`
     * to trigger a real jittered `FROM_BRIDGE` (0x04) broadcast over live BLE.
     */
    private suspend fun bridgeDownlinkInject(
        runtime: BridgeRuntime,
        intent: Intent
    ): JSONObject {
        val cell = GeohashValidation.canonicalBridgeCell(intent.required("cell"))
            ?: return JSONObject().put("status", "error").put("error", "invalid cell")
        val content = intent.required("content")
        val nickname = intent.getStringExtra("nickname") ?: "lab_remote_bridge"
        val identity = NostrIdentity.generate()
        val event = NostrProtocol.createBridgeMeshEvent(
            content = content,
            cell = cell,
            senderIdentity = identity,
            nickname = nickname
        )
        runtime.handleSyntheticBridgeRendezvous(event)
        return JSONObject()
            .put("status", "ok")
            .put("event_id", event.id)
            .put("pubkey", identity.publicKeyHex)
            .put("cell", cell)
    }

    /** Waits until a message matching [contains] appears in `AppStateStore.channelMessages[channel]`. */
    private suspend fun channelRecv(intent: Intent): JSONObject {
        val channel = intent.required("channel")
        val contains = intent.required("contains")
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_TIMEOUT_MS)
        val found = withTimeoutOrNull(timeoutMs) {
            AppStateStore.channelMessages.first { map ->
                map[channel].orEmpty().any { it.content.contains(contains) }
            }[channel].orEmpty().last { it.content.contains(contains) }
        }
        return if (found != null) {
            JSONObject()
                .put("status", "ok")
                .put("channel", channel)
                .put("id", found.id)
                .put("sender", found.sender)
                .put("content", found.content)
        } else {
            JSONObject()
                .put("status", "error")
                .put("error", "timeout waiting for channel message in $channel")
        }
    }

    /** The Nearby timeline as shown: one entry a row, with the digest of its media file. */
    private fun publicTimeline(): JSONObject {
        val rows = JSONArray()
        AppStateStore.publicMessages.value.forEach { message ->
            val file = message.content.takeIf { message.type != BitchatMessageType.Message }?.let(::File)
            rows.put(
                JSONObject()
                    .put("id", message.id)
                    .put("type", message.type.name)
                    .put("notice", message.isAppNotice)
                    .put("sender", message.sender)
                    .put("sender_peer_id", message.senderPeerID)
                    .put("timestamp", message.timestamp.time)
                    .put("status", message.deliveryStatus?.let { it::class.java.simpleName })
                    .put("content", file?.name ?: message.content)
                    .put(
                        "file_sha256",
                        file?.takeIf(File::isFile)?.let { stored ->
                            MessageDigest.getInstance("SHA-256").digest(stored.readBytes())
                                .joinToString("") { "%02x".format(it) }
                        }
                    )
            )
        }
        return JSONObject().put("status", "ok").put("rows", rows)
    }

    /** Waits until a `#mesh` public message matching [contains] (and optional [bridged]) appears. */
    private suspend fun publicRecv(intent: Intent): JSONObject {
        val contains = intent.required("contains")
        val requireBridged = if (intent.hasExtra("bridged")) {
            intent.getBooleanExtra("bridged", false)
        } else {
            null
        }
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_TIMEOUT_MS)
        val found = withTimeoutOrNull(timeoutMs) {
            AppStateStore.publicMessages.first { list ->
                list.any {
                    it.content.contains(contains) &&
                        (requireBridged == null || it.isBridged == requireBridged)
                }
            }.last {
                it.content.contains(contains) &&
                    (requireBridged == null || it.isBridged == requireBridged)
            }
        }
        return if (found != null) {
            JSONObject()
                .put("status", "ok")
                .put("id", found.id)
                .put("sender", found.sender)
                .put("sender_peer_id", found.senderPeerID)
                .put("is_bridged", found.isBridged)
                .put("content", found.content)
        } else {
            JSONObject()
                .put("status", "error")
                .put("error", "timeout waiting for public message")
        }
    }

    private fun Intent.required(name: String): String =
        requireNotNull(getStringExtra(name)) { "missing extra: $name" }
}
