package com.bitchat.watch.ui.crew

import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.groups.crew.CrewCheckInPayload
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewLastSeen
import com.bitchat.android.groups.crew.CrewLocationBeacon
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewShareDuration
import com.bitchat.android.groups.crew.CrewShareHealth
import com.bitchat.android.groups.crew.CrewSighting
import com.bitchat.android.groups.crew.CrewTimed

/** A made-up crew around the point where the equator meets the prime meridian, out at sea. */
internal object CrewTestData {
    const val NOW = 1_700_000_000_000L
    val me = "ad".repeat(32)

    /** One meter in degrees, near enough at the equator. */
    private const val METER = 1 / 111_195.0

    fun place(eastMeters: Double, northMeters: Double): CrewLocationBeacon =
        checkNotNull(CrewLocationBeacon.of(northMeters * METER, eastMeters * METER, batteryPercent = 64))

    fun fingerprint(name: String): String =
        name.toByteArray().joinToString("") { "%02x".format(it) }.padEnd(64, '7')

    fun pin(
        name: String,
        eastMeters: Double? = null,
        northMeters: Double = 0.0,
        status: CrewCheckInStatus? = null,
        minutesAgo: Int = 0,
        fingerprint: String = fingerprint(name)
    ): CrewMemberPin {
        val at = NOW - minutesAgo * 60_000L
        return CrewMemberPin(
            fingerprint = fingerprint,
            nickname = name,
            location = eastMeters?.let { CrewTimed(place(it, northMeters), at, NOW + 600_000) },
            checkIn = status?.let { CrewTimed(CrewCheckInPayload(it), at, NOW + 600_000) },
            updatedAtMs = at
        )
    }

    /** Someone who does not share, and was heard [minutesAgo] by a phone at that place. */
    fun seen(name: String, eastMeters: Double, northMeters: Double, minutesAgo: Int): CrewMemberPin {
        val at = NOW - minutesAgo * 60_000L
        val sighting = CrewSighting(place(eastMeters, northMeters), at, NOW + 600_000, isOwn = false)
        return pin(name, minutesAgo = minutesAgo)
            .copy(lastSeen = CrewLastSeen(at, NOW + 600_000, batteryPercent = 21, sighting = sighting))
    }

    fun state(
        pins: List<CrewMemberPin> = emptyList(),
        localPosition: CrewLocationBeacon? = null
    ) = CrewState(
        myFingerprint = me,
        myNickname = "ada",
        pins = pins,
        nowMs = NOW,
        share = null,
        shareHealth = CrewShareHealth.IDLE,
        duration = CrewShareDuration.DEFAULT,
        showsPosition = localPosition != null,
        localPosition = localPosition,
        blocker = null,
        hasCompass = true,
        followsWatch = true,
        lastCheckIn = null
    )

    val crew = listOf(
        pin("alice", 70.0, 95.0, CrewCheckInStatus.MOVING, minutesAgo = 2),
        pin("bob", -120.0, 40.0),
        pin("nightowl", 60.0, -45.0, CrewCheckInStatus.SAFE, minutesAgo = 6)
    )

    val group = BitchatGroup(
        groupID = ByteArray(16) { 1 },
        name = "night hike",
        epoch = 1,
        members = listOf("alice", "bob", "nightowl", "satoshi").map { GroupMember(fingerprint(it), ByteArray(32) { 2 }, it) } +
            GroupMember(me, ByteArray(32) { 3 }, "ada"),
        creatorFingerprint = fingerprint("alice")
    )
}
