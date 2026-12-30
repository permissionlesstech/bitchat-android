package com.bitchat.android.nostr.protocol

/** A secp256k1 key pair, all that private groups need of a Nostr identity. */
interface NostrKeys {
    val privateKeyHex: String
    val publicKeyHex: String
}
