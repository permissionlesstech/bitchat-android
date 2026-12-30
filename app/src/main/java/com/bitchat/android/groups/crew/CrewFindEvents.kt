package com.bitchat.android.groups.crew

import com.bitchat.android.nostr.protocol.Nip44v2
import com.bitchat.android.nostr.protocol.NostrCrypto
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.util.dataFromHexString
import java.util.Base64

/**
 * Carries a [CrewFindReport] over Nostr, as described in `docs/CREW_FIND_MY.md`.
 *
 * To a relay it looks like any gift wrap: a kind it stores without knowing the sender, addressed to a
 * key that is new every hour, from a key that is used for this one event.
 */
internal object CrewFindEvents {
    /** Relays may drop a report once the crew no longer looks for it. */
    private const val KEEP_HOURS = 25L
    private const val HOUR_SECONDS = 3_600L

    /** Seals [report] for whoever holds the private key of [recipientHex], the beacon's hourly key. */
    fun seal(report: CrewFindReport, recipientHex: String, nowMs: Long): NostrEvent? = runCatching {
        val (privateKeyHex, publicKeyHex) = NostrCrypto.generateKeyPair()
        val key = Nip44v2.conversationKey(privateKeyHex, recipientHex)
        try {
            // By the hour, so that the tag does not tell when exactly the beacon was heard.
            val expiresAt = (CrewFindKeys.hourOf(report.heardAtMs) + KEEP_HOURS) * HOUR_SECONDS
            NostrEvent(
                pubkey = publicKeyHex,
                createdAt = (nowMs / 1000).toInt(),
                kind = NostrKind.GIFT_WRAP,
                tags = listOf(listOf("p", recipientHex), listOf("expiration", expiresAt.toString())),
                content = Nip44v2.encrypt(Base64.getEncoder().encodeToString(report.encode()), key)
            ).sign(privateKeyHex)
        } finally {
            key.fill(0)
        }
    }.getOrNull()

    /** The key this event is for, if it could be a report at all. */
    fun recipientHex(event: NostrEvent): String? {
        if (event.kind != NostrKind.GIFT_WRAP || event.content.length > MAX_CONTENT_LENGTH) return null
        return event.tags.singleOrNull { it.firstOrNull() == "p" }?.getOrNull(1)
    }

    /** What [event] says, or null if [slot] cannot read it. Its author means nothing. */
    fun open(event: NostrEvent, slot: CrewFindSlot): ByteArray? = runCatching {
        val authorKey = requireNotNull(event.pubkey.dataFromHexString())
        val key = Nip44v2.conversationKey(slot.keys.privateKey, authorKey)
        try {
            Base64.getDecoder().decode(Nip44v2.decrypt(event.content, key))
        } finally {
            key.fill(0)
        }
    }.getOrNull()

    /** A report is 240 characters before encryption, which comes to about 520. */
    private const val MAX_CONTENT_LENGTH = 1_024
}
