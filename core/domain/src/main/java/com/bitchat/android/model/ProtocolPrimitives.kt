package com.bitchat.android.model

import java.util.Locale

/**
 * Converts a wire [Byte] to its unsigned integer value (`0..255`).
 *
 * Prefer this over raw `byte.toInt()`, which sign-extends high-bit bytes (`0x80..0xFF`) to
 * negative values and has caused TLV length/type crashes.
 */
fun Byte.toUnsignedInt(): Int = toInt() and 0xFF

/**
 * Type-safe monotonic timestamp in milliseconds (e.g., from `SystemClock.elapsedRealtime()` or
 * `System.nanoTime() / 1_000_000L`).
 *
 * Distinct from wall-clock epoch millis (`System.currentTimeMillis()`) so timeouts, cooldowns,
 * retry backoffs, and fragment lifetimes cannot silently break when the device clock jumps.
 */
@JvmInline
value class MonotonicMillis(val value: Long) : Comparable<MonotonicMillis> {
    operator fun minus(other: MonotonicMillis): Long = value - other.value
    operator fun plus(deltaMs: Long): MonotonicMillis = MonotonicMillis(value + deltaMs)
    override fun compareTo(other: MonotonicMillis): Int = value.compareTo(other.value)

    companion object {
        val ZERO = MonotonicMillis(0L)
    }
}

/** Injectable monotonic clock source for deterministic unit tests and wall-clock-safe timers. */
fun interface MonotonicClock {
    fun now(): MonotonicMillis

    companion object {
        /** JVM-safe monotonic clock backed by [System.nanoTime]. */
        val SYSTEM_NANO: MonotonicClock = MonotonicClock { MonotonicMillis(System.nanoTime() / 1_000_000L) }
    }
}

/**
 * Locale-independent ASCII/root lowercasing for protocol identifiers, hex keys, geohashes,
 * Nostr tags, and commands. Prevents Turkish/regional locale corruption (`"I".lowercase()`).
 */
fun String.lowercaseAscii(): String = lowercase(Locale.ROOT)

/** Locale-independent ASCII/root uppercasing for protocol identifiers and wire codes. */
fun String.uppercaseAscii(): String = uppercase(Locale.ROOT)

/**
 * Truncates this string to at most [maxCodePoints] Unicode code points without splitting
 * UTF-16 surrogate pairs (such as emoji or supplementary-plane characters).
 */
fun String.truncateCodePoints(maxCodePoints: Int): String {
    if (maxCodePoints <= 0) return ""
    val count = codePointCount(0, length)
    if (count <= maxCodePoints) return this
    return substring(0, offsetByCodePoints(0, maxCodePoints))
}
