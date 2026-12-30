package com.bitchat.android.nostr

/** A secp256k1 key pair, all that private groups need of a Nostr identity. */
interface NostrKeys {
    val privateKeyHex: String
    val publicKeyHex: String
}
