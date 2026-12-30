package com.bitchat.android.nostr.protocol

import com.bitchat.android.util.AppConstants
import com.google.gson.JsonElement

/**
 * Client-side timestamp windows for inbound Nostr DMs.
 *
 * A relay that ignores the subscription `since` filter — or replays archived
 * events — must not inject stale or future-dated DMs. Preserve Android's
 * two-day offline delivery window rather than shortening it to iOS's one day.
 * The inner rumor timestamp is the sender's true send time; only the outer
 * gift wrap is NIP-17-randomized.
 */
object NostrTimestampPolicy {

    /** Millisecond cutoff consumed by NostrFilter.giftWrapsFor. */
    fun giftWrapSinceMillis(nowMillis: Long = System.currentTimeMillis()): Long =
        nowMillis - AppConstants.Nostr.DM_GIFT_WRAP_MAX_AGE_SECONDS * 1000L

    /**
     * Gson `asInt` truncates and wraps. A rumor timestamp is only usable when
     * `created_at` is a JSON number that fits in an Int with no fractional part.
     */
    fun exactJsonInt(element: JsonElement?): Int? {
        val primitive = element?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive ?: return null
        if (!primitive.isNumber) return null
        val decimal = runCatching { primitive.asBigDecimal }.getOrNull() ?: return null
        if (decimal.stripTrailingZeros().scale() > 0) return null
        val value = runCatching { decimal.longValueExact() }.getOrNull() ?: return null
        if (value !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) return null
        return value.toInt()
    }

    /**
     * Accept an inner rumor `created_at` inside
     * `[now − lookback − skew, now + skew]`.
     */
    fun isPlausibleRumorTimestamp(
        tsSeconds: Int,
        nowSeconds: Long = System.currentTimeMillis() / 1000L
    ): Boolean {
        val age = nowSeconds - tsSeconds.toLong()
        val skew = AppConstants.Nostr.DM_MAX_CLOCK_SKEW_SECONDS
        val lookback = AppConstants.Nostr.DM_SUBSCRIBE_LOOKBACK_SECONDS
        return age >= -skew && age <= lookback + skew
    }

    /**
     * Accept an outer gift-wrap `created_at` that is not in the far future and
     * not older than the NIP-17 randomization ceiling plus delivery lookback
     * and clock skew. A two-day-old rumor may have a four-day-old wrapper.
     */
    fun isAcceptableGiftWrapTimestamp(
        createdAtSeconds: Int,
        nowSeconds: Long = System.currentTimeMillis() / 1000L
    ): Boolean {
        val age = nowSeconds - createdAtSeconds.toLong()
        val skew = AppConstants.Nostr.DM_MAX_CLOCK_SKEW_SECONDS
        // iOS sets the wrapper up to one skew into the future. Allow a second
        // skew so a receiver whose clock is behind still accepts that wrap.
        val future = skew * 2
        val maxAge = AppConstants.Nostr.DM_GIFT_WRAP_MAX_AGE_SECONDS
        return age >= -future && age <= maxAge
    }
}
