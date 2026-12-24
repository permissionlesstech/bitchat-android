package com.bitchat.android.groups

import android.content.Context
import com.bitchat.android.conversations.AndroidConversationStorageCipher
import com.bitchat.android.conversations.ConversationStorageCipher
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import javax.crypto.AEADBadTagException

/** One sealed file. Groups and the outbox each own one. */
internal interface GroupVault {
    sealed interface Contents {
        class Data(val bytes: ByteArray) : Contents
        /** Nothing was saved, or what was saved can never be opened again. */
        data object Empty : Contents
        /** The key store did not answer. The data may still be intact, so try again later. */
        data object Unavailable : Contents
    }

    fun load(): Contents
    fun save(bytes: ByteArray): Boolean
    /** Must work even when [load] never succeeded. */
    fun wipe(): Boolean
}

/**
 * Encrypts each file with a dedicated Android Keystore key. Group names, rosters, keys and queued
 * messages never touch the disk in the clear, and destroying the key erases all of them at once.
 */
internal class SealedFileVault(
    private val file: File,
    private val cipher: ConversationStorageCipher
) : GroupVault {
    private val label = "bitchat-groups/${file.name}".toByteArray()

    override fun load(): GroupVault.Contents {
        val sealed = try {
            if (!file.exists()) return GroupVault.Contents.Empty
            file.readBytes()
        } catch (_: IOException) {
            return GroupVault.Contents.Unavailable
        }
        return try {
            GroupVault.Contents.Data(cipher.decrypt(sealed, label))
        } catch (_: AEADBadTagException) {
            GroupVault.Contents.Empty
        } catch (_: IllegalArgumentException) {
            GroupVault.Contents.Empty
        } catch (_: Exception) {
            GroupVault.Contents.Unavailable
        }
    }

    override fun save(bytes: ByteArray): Boolean {
        val temporary = File(file.path + ".tmp")
        return try {
            val sealed = cipher.encrypt(bytes, label)
            file.parentFile?.mkdirs()
            FileOutputStream(temporary).use { output ->
                output.write(sealed)
                output.fd.sync()
            }
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            true
        } catch (_: IOException) {
            temporary.delete()
            false
        } catch (_: GeneralSecurityException) {
            false
        } catch (_: RuntimeException) {
            // Android Keystore reports some failures as unchecked exceptions.
            temporary.delete()
            false
        }
    }

    override fun wipe(): Boolean {
        val keyDestroyed = runCatching { cipher.destroyKey() }.isSuccess
        val filesDeleted = listOf(file, File(file.path + ".tmp")).all { !it.exists() || it.delete() }
        return keyDestroyed && filesDeleted
    }

    companion object {
        private const val KEY_ALIAS = "bitchat_private_groups_v1"

        /** One vault per name. They share a key, so wiping any of them erases all of them. */
        fun open(context: Context, vararg names: String): List<SealedFileVault> {
            val directory = File(context.noBackupFilesDir, "private_groups")
            val cipher = AndroidConversationStorageCipher(KEY_ALIAS)
            return names.map { SealedFileVault(File(directory, it), cipher) }
        }
    }
}
