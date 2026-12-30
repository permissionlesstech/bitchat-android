package com.bitchat.android.mesh

/** What the security checks made of an incoming packet. */
sealed class PacketAdmission {
    data object Rejected : PacketAdmission()

    /** [announcement] is set when the packet is an announcement: its signature was just checked. */
    class Accepted(val announcement: VerifiedAnnouncement? = null) : PacketAdmission()
}
