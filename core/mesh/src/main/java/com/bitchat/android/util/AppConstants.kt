package com.bitchat.android.util

import java.util.UUID

/**
 * Centralized application-wide constants.
 */
object AppConstants {
    // Packet time-to-live (hops)
    val MESSAGE_TTL_HOPS: UByte = 7u     // Default TTL for regular packets
    val SYNC_TTL_HOPS: UByte = 0u        // TTL for neighbor-only sync packets

    object Mesh {
        // Peer lifecycle
        const val STALE_PEER_TIMEOUT_MS: Long = 180_000L // 3 minutes
        const val PEER_CLEANUP_INTERVAL_MS: Long = 60_000L
        const val PEER_DISCONNECT_GRACE_MS: Long = 10_000L

        // BLE connection tracking
        const val CONNECTION_RETRY_DELAY_MS: Long = 5_000L
        const val MAX_CONNECTION_ATTEMPTS: Int = 3
        const val CONNECTION_CLEANUP_DELAY_MS: Long = 500L
        const val CONNECTION_CLEANUP_INTERVAL_MS: Long = 30_000L
        const val BROADCAST_CLEANUP_DELAY_MS: Long = 500L

        object Gatt {
            val SERVICE_UUID: UUID = UUID.fromString("F47B5E2D-4A9E-4C5A-9B3F-8E1D2C3A4B5C")
            val CHARACTERISTIC_UUID: UUID = UUID.fromString("A1B2C3D4-E5F6-4A5B-8C9D-0E1F2A3B4C5D")
            val DESCRIPTOR_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        }
    }

    object Sync {
        const val CLEANUP_INTERVAL_MS: Long = 60_000L
    }

    object Fragmentation {
        const val FRAGMENT_SIZE_THRESHOLD: Int = 512
        const val MAX_FRAGMENT_SIZE: Int = 469
        const val FRAGMENT_TIMEOUT_MS: Long = 30_000L
        /** Hard upper bound from first fragment so slow-loris drips cannot pin slots indefinitely. */
        const val MAX_ASSEMBLY_LIFETIME_MS: Long = 5 * 60_000L
        const val CLEANUP_INTERVAL_MS: Long = 10_000L
        /** Private-media v1 outbound fragment cap, matching iOS BLEOutboundFragmentPlanner. */
        const val MAX_FRAGMENTS_PER_ID: Int = 256
        /** Receive-side and public outbound fragment cap, matching iOS BLEFragmentHeader. */
        const val MAX_REASSEMBLY_FRAGMENTS: Int = 10_000
        /**
         * Largest encoded frame buffered for a media fragment stream, matching iOS
         * PacketPayloadLimits.maxFrameBytes(forType: .fileTransfer)
         * (FileTransferLimits.maxFramedFileBytes 1,179,760 + 2,396 max frame overhead).
         */
        const val MAX_FRAGMENT_TOTAL_BYTES: Int = 1_182_156
        const val MAX_ACTIVE_FRAGMENT_SETS: Int = 64
        const val MAX_GLOBAL_FRAGMENT_TOTAL_BYTES: Long = 4L * 1_048_576L
        /**
         * Per-entry map overhead charged against MAX_GLOBAL_FRAGMENT_TOTAL_BYTES so a
         * burst of tiny fragments cannot fill hundreds of thousands of map entries.
         */
        const val FRAGMENT_MAP_ENTRY_OVERHEAD_BYTES: Int = 64
    }

    object Security {
        const val MESSAGE_TIMEOUT_MS: Long = 300_000L
        const val CLEANUP_INTERVAL_MS: Long = 300_000L
        const val MAX_PROCESSED_MESSAGES: Int = 10_000
        const val MAX_PROCESSED_KEY_EXCHANGES: Int = 1_000
        const val KEY_EXCHANGE_DEDUP_TIMEOUT_MS: Long = 60_000L
    }

    object Noise {
        const val REKEY_TIME_LIMIT_MS: Long = 3_600_000L // 1 hour
        const val REKEY_MESSAGE_LIMIT_ENCRYPTION: Long = 1_000L // per session, encryption service policy
        const val REKEY_MESSAGE_LIMIT_SESSION: Long = 10_000L // session-level ceiling
        const val MAX_PAYLOAD_SIZE_BYTES: Int = 256
        const val HIGH_NONCE_WARNING_THRESHOLD: Long = 1_000_000_000L
    }

    object Verification {
        const val QR_MAX_AGE_SECONDS: Long = 300L // 5 minutes
    }

    object Protocol {
        const val COMPRESSION_THRESHOLD_BYTES: Int = 100
        const val MAX_PAYLOAD_LENGTH: Int = 10_485_760
    }

    object Power {
        const val CRITICAL_BATTERY_PERCENT: Int = 10
        const val LOW_BATTERY_PERCENT: Int = 20
        const val MEDIUM_BATTERY_PERCENT: Int = 50
        const val SCAN_ON_DURATION_NORMAL_MS: Long = 8_000L
        const val SCAN_OFF_DURATION_NORMAL_MS: Long = 2_000L
        const val SCAN_ON_DURATION_POWER_SAVE_MS: Long = 2_000L
        const val SCAN_OFF_DURATION_POWER_SAVE_MS: Long = 28_000L
        const val SCAN_ON_DURATION_ULTRA_LOW_MS: Long = 1_000L
        const val SCAN_OFF_DURATION_ULTRA_LOW_MS: Long = 29_000L
        const val MAX_CONNECTIONS_NORMAL: Int = 8
        const val MAX_CONNECTIONS_POWER_SAVE: Int = 8
        const val MAX_CONNECTIONS_ULTRA_LOW: Int = 8
    }

    object Nostr {
        // Relay backoff
        const val INITIAL_BACKOFF_INTERVAL_MS: Long = 1_000L
        const val MAX_BACKOFF_INTERVAL_MS: Long = 300_000L
        const val BACKOFF_MULTIPLIER: Double = 2.0
        const val MAX_RECONNECT_ATTEMPTS: Int = 10

        // Transport
        const val READ_ACK_INTERVAL_MS: Long = 350L

        // Deduplicator
        const val DEFAULT_DEDUP_CAPACITY: Int = 10_000

        // Relay subscription validation
        const val SUBSCRIPTION_VALIDATION_INTERVAL_MS: Long = 30_000L

        // Preserve Android's two-day offline delivery window for inbound DMs.
        // Inner rumor created_at is the sender's true send time; outer gift-wrap
        // created_at is NIP-17-randomized into the past and may be older.
        const val DM_SUBSCRIBE_LOOKBACK_SECONDS: Long = 172_800L // 48h
        const val DM_MAX_CLOCK_SKEW_SECONDS: Long = 900L // 15min
        // Outer age includes delivery delay as well as NIP-17 randomization.
        const val DM_GIFT_WRAP_RANDOMIZATION_SECONDS: Long = 172_800L // 48h
        const val DM_GIFT_WRAP_MAX_AGE_SECONDS: Long =
            DM_GIFT_WRAP_RANDOMIZATION_SECONDS + DM_SUBSCRIBE_LOOKBACK_SECONDS + DM_MAX_CLOCK_SKEW_SECONDS
    }

    object Tor {
        const val DEFAULT_SOCKS_PORT: Int = 9060
        const val RESTART_DELAY_MS: Long = 2_000L
        const val INACTIVITY_TIMEOUT_MS: Long = 5_000L
        const val MAX_RETRY_ATTEMPTS: Int = 5
        const val STOP_TIMEOUT_MS: Long = 7_000L

        // Post-bootstrap circuit health. A Tor session that has bootstrapped can still lose every
        // exit circuit — the guard stays usable, so nothing in the bootstrap path notices.
        // Individual circuit failures are normal and must not move the indicator, so a downgrade
        // needs both enough failures and enough elapsed time to rule out a momentary blip.
        const val CIRCUIT_FAILURE_THRESHOLD: Int = 4
        const val CIRCUIT_FAILURE_MIN_SPAN_MS: Long = 20_000L
        const val CIRCUIT_FAILURE_WINDOW_MS: Long = 120_000L
    }

    object UI {
        const val MAX_NICKNAME_LENGTH: Int = 15
        const val BASE_FONT_SIZE_SP: Int = 14
        const val MESSAGE_DEDUP_TIMEOUT_MS: Long = 30_000L
        const val SYSTEM_EVENT_DEDUP_TIMEOUT_MS: Long = 5_000L
        const val ACTION_FORCE_FINISH: String = "com.bitchat.android.ACTION_FORCE_FINISH"
        const val PERMISSION_FORCE_FINISH: String = "com.bitchat.android.permission.FORCE_FINISH"
    }

    object Media {
        // A file is currently encoded into one protocol payload before BLE fragmentation.
        // Reserve room for maximum filename/MIME TLVs and encryption envelope overhead.
        const val MAX_FILE_SIZE_BYTES: Long = (10L * 1024 * 1024) - (132L * 1024)
        // Photos picked in one gallery session are sent one after another.
        const val MAX_IMAGES_PER_PICK: Int = 10
    }

    object Router {
        const val OUTBOX_TICK_MS: Long = 2_000L
        const val OUTBOX_MESSAGE_TTL_MS: Long = 86_400_000L // 24 hours
        const val OUTBOX_MAX_PER_PEER: Int = 100
        const val OUTBOX_MAX_TOTAL: Int = 1_000
        const val OUTBOX_MAX_SEND_ATTEMPTS: Int = 8
        val OUTBOX_RETRY_BACKOFF_MS: LongArray = longArrayOf(
            10_000L,
            30_000L,
            60_000L,
            120_000L,
            300_000L,
            600_000L,
            1_800_000L
        )
        // Store-and-forward Nostr relays retain gift-wraps for offline recipients, so Nostr
        // retries use a much slower cadence spanning the 24-hour outbox TTL instead of burning
        // all attempts in ~48 minutes.
        val NOSTR_OUTBOX_RETRY_BACKOFF_MS: LongArray = longArrayOf(
            120_000L,
            600_000L,
            1_800_000L,
            3_600_000L,
            10_800_000L,
            21_600_000L,
            21_600_000L
        )
        val HANDSHAKE_RETRY_BACKOFF_MS: LongArray = longArrayOf(5_000L, 15_000L, 30_000L, 60_000L)
    }

    object Services {
        const val SEEN_MESSAGE_MAX_IDS: Int = 10_000
    }
}
