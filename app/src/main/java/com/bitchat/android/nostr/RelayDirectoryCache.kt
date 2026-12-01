package com.bitchat.android.nostr

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal object RelayDirectoryCache {
    fun replace(input: InputStream, destination: File) {
        val parentDir = destination.absoluteFile.parentFile
            ?: throw IOException("Destination has no parent directory: $destination")
        // Stage beside the destination to keep the rename on the same filesystem.
        val staged = File.createTempFile("relays_install_", ".csv", parentDir)
        try {
            staged.outputStream().use { output -> input.copyTo(output) }
            try {
                Files.move(staged.toPath(), destination.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(staged.toPath(), destination.toPath(), REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(staged.toPath())
        }
    }
}
