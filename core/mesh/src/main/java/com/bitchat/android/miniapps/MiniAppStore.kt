package com.bitchat.android.miniapps

import android.content.Context
import com.bitchat.android.groups.GroupVault
import com.bitchat.android.groups.SealedFileVault
import com.bitchat.android.services.AndroidConversationStorageCipher
import com.bitchat.android.services.ConversationStorageCipher
import java.io.File

/** Files by name, each sealed on its own. */
interface MiniAppFiles {
    fun names(): List<String>
    /** Null if it cannot be read right now, and empty if it never can. */
    fun load(name: String): ByteArray?
    fun save(name: String, bytes: ByteArray): Boolean
    fun delete(name: String)
}

/** Seals sessions and apps with a key of their own, outside of backups. */
class SealedMiniAppFiles(
    private val directory: File,
    private val cipher: ConversationStorageCipher
) : MiniAppFiles {
    private fun vault(name: String) = SealedFileVault(File(directory, name), cipher)

    override fun names(): List<String> =
        directory.list().orEmpty().filterNot { it.endsWith(".tmp") }.sorted()

    override fun load(name: String): ByteArray? =
        when (val contents = vault(name).load()) {
            is GroupVault.Contents.Data -> contents.bytes
            GroupVault.Contents.Empty -> ByteArray(0)
            else -> null
        }

    override fun save(name: String, bytes: ByteArray): Boolean = vault(name).save(bytes)

    override fun delete(name: String) {
        File(directory, name).delete()
    }

    companion object {
        private const val KEY_ALIAS = "bitchat_mini_apps_v1"

        fun open(context: Context, name: String) = SealedMiniAppFiles(
            File(context.noBackupFilesDir, "mini_apps/$name"),
            AndroidConversationStorageCipher(KEY_ALIAS)
        )
    }
}
