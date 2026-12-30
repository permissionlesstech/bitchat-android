package com.bitchat.android.panic

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SandboxWipeTest {

    @Test
    fun `wipe keeps the whole Cashu wallet and nothing else under no_backup`() {
        val context = RuntimeEnvironment.getApplication()
        val dataDir = File(context.applicationInfo.dataDir)
        context.getSharedPreferences("cashu_wallet", Context.MODE_PRIVATE).edit().putString("mints", "[\"https://mint.example\"]")
            .putStringSet("takeback", setOf("https://mint.example cashuBsynthetic")).commit()
        context.getSharedPreferences("cashu_security_v2", Context.MODE_PRIVATE).edit().putString("revocations", "synthetic").commit()
        val wallet = File(dataDir, "no_backup/cashu/wallet-mint.example.sqlite").apply { parentFile?.mkdirs(); writeText("synthetic") }
        val journal = File(dataDir, "no_backup/cashu/wallet-mint.example.sqlite-wal").apply { writeText("synthetic") }
        val seed = File(dataDir, "no_backup/cashu/seed-phrase").apply { writeText("synthetic") }
        val neighbour = File(dataDir, "no_backup/cashu-other/file").apply { parentFile?.mkdirs(); writeText("synthetic") }

        val result = SandboxWipe.wipe(context, wipeKeystore = { true })

        assertTrue(result.confirmed)
        assertTrue(listOf(wallet, journal, seed).all { it.readText() == "synthetic" })
        assertFalse(neighbour.exists())
        assertEquals("[\"https://mint.example\"]", context.getSharedPreferences("cashu_wallet", Context.MODE_PRIVATE).getString("mints", null))
        assertEquals(setOf("https://mint.example cashuBsynthetic"), context.getSharedPreferences("cashu_wallet", Context.MODE_PRIVATE).getStringSet("takeback", null))
        assertEquals("synthetic", context.getSharedPreferences("cashu_security_v2", Context.MODE_PRIVATE).getString("revocations", null))
        assertTrue(KeepList.CASHU_SEED_KEY_ALIAS in KeepList.keptKeystoreAliases)
    }

    @Test
    fun `wipe deletes sensitive prefs, databases, and media while preserving KeepList entries`() {
        val context = RuntimeEnvironment.getApplication()
        val dataDir = File(context.applicationInfo.dataDir)

        // Create kept preferences & files
        context.getSharedPreferences("bitchat_settings", Context.MODE_PRIVATE)
            .edit().putString("theme", "dark").commit()
        context.getSharedPreferences("bitchat_permissions", Context.MODE_PRIVATE)
            .edit().putBoolean("first_time_onboarding_complete", true).commit()

        val artiCache = File(dataDir, "files/arti/cache/consensus.bin").apply {
            parentFile?.mkdirs()
            writeText("tor-consensus")
        }
        val artiState = File(dataDir, "files/arti/state/guards.json").apply {
            parentFile?.mkdirs()
            writeText("tor-guards")
        }
        val relayCsv = File(dataDir, "files/nostr_relays_latest.csv").apply {
            parentFile?.mkdirs()
            writeText("wss://relay.example")
        }
        val profileInstalled = File(dataDir, "files/profileInstalled").apply {
            parentFile?.mkdirs()
            writeText("1")
        }
        val universalApk = File(dataDir, "cache/universal_apk/bitchat.apk").apply {
            parentFile?.mkdirs()
            writeText("apk")
        }
        val workDb = File(dataDir, "databases/androidx.work.workdb").apply {
            parentFile?.mkdirs()
            writeText("workdb")
        }
        val noBackupWorkDb = File(dataDir, "no_backup/androidx.work.workdb").apply {
            parentFile?.mkdirs()
            writeText("workdb-nobackup")
        }
        val noBackupWorkDbWal = File(dataDir, "no_backup/androidx.work.workdb-wal").apply {
            parentFile?.mkdirs()
            writeText("workdb-wal")
        }
        val workPrefsBak = File(dataDir, "shared_prefs/androidx.work.util.preferences.xml.bak").apply {
            parentFile?.mkdirs()
            writeText("<map/>")
        }

        // Create sensitive prefs, DBs, no_backup vaults, and media files that MUST be erased
        context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
            .edit().putString("nickname", "secret-user").commit()
        context.getSharedPreferences("emoji_picker_history", Context.MODE_PRIVATE)
            .edit().putString("recent", "🔥").commit()
        context.getSharedPreferences("geohash_prefs", Context.MODE_PRIVATE)
            .edit().putString("bookmarks", "9q8yy").commit()
        context.getSharedPreferences("peer_availability_notifications", Context.MODE_PRIVATE)
            .edit().putLong("last_alert_at_millis", 123456L).commit()
        val convDb = File(dataDir, "databases/bitchat_conversations.db").apply {
            parentFile?.mkdirs()
            writeText("messages")
        }
        val noBackupGroups = File(dataDir, "no_backup/private_groups/vault.bin").apply {
            parentFile?.mkdirs()
            writeText("group-vault")
        }
        val noBackupOutbox = File(dataDir, "no_backup/message_outbox/outbox.bin").apply {
            parentFile?.mkdirs()
            writeText("outbox")
        }
        val noBackupInterop = File(dataDir, "no_backup/nostr_interop/peer_interop.bin").apply {
            parentFile?.mkdirs()
            writeText("interop")
        }
        val noBackupGossip = File(dataDir, "no_backup/gossip_archive/archive.bin").apply {
            parentFile?.mkdirs()
            writeText("gossip")
        }
        val groupVault = File(dataDir, "files/bitchat_groups.bin").apply {
            parentFile?.mkdirs()
            writeText("group-keys")
        }
        val imageFile = File(dataDir, "files/images/photo.jpg").apply {
            parentFile?.mkdirs()
            writeText("img")
        }
        val remoteMedia = File(dataDir, "cache/remote_media/blob.bin").apply {
            parentFile?.mkdirs()
            writeText("blob")
        }

        var keystoreWiped = false
        val result = SandboxWipe.wipe(context, KeepList) {
            keystoreWiped = true
            true
        }

        assertTrue("Expected confirmed wipe, leftovers=${result.leftoverPaths}", result.confirmed)
        assertTrue(keystoreWiped)

        // Kept items survive
        assertTrue(artiCache.exists())
        assertTrue(relayCsv.exists())
        assertTrue(profileInstalled.exists())
        assertTrue(universalApk.exists())
        assertTrue(workDb.exists())
        assertTrue(noBackupWorkDb.exists())
        assertTrue(noBackupWorkDbWal.exists())
        assertTrue(workPrefsBak.exists())
        assertEquals(
            "dark",
            context.getSharedPreferences("bitchat_settings", Context.MODE_PRIVATE).getString("theme", null)
        )
        assertTrue(
            context.getSharedPreferences("bitchat_permissions", Context.MODE_PRIVATE)
                .getBoolean("first_time_onboarding_complete", false)
        )

        // Sensitive items are completely gone (including Arti guard state & no_backup vaults)
        assertFalse(artiState.exists())
        assertFalse(convDb.exists())
        assertFalse(noBackupGroups.exists())
        assertFalse(noBackupOutbox.exists())
        assertFalse(noBackupInterop.exists())
        assertFalse(noBackupGossip.exists())
        assertFalse(groupVault.exists())
        assertFalse(imageFile.exists())
        assertFalse(remoteMedia.exists())
        assertFalse(File(dataDir, "shared_prefs/bitchat_prefs.xml").exists())
        assertFalse(File(dataDir, "shared_prefs/emoji_picker_history.xml").exists())
        assertFalse(File(dataDir, "shared_prefs/geohash_prefs.xml").exists())
        assertFalse(File(dataDir, "shared_prefs/peer_availability_notifications.xml").exists())
    }

    @Test
    fun `wipe reports unconfirmed when AndroidKeyStore wipe fails`() {
        val context = RuntimeEnvironment.getApplication()
        val result = SandboxWipe.wipe(context, KeepList) { false }
        assertFalse(result.confirmed)
        assertFalse(result.keystoreCleared)
    }

    @Test
    fun `KeepList never includes sensitive identity, message, group, geohash, or emoji stores`() {
        val forbiddenPrefs = listOf(
            "bitchat_prefs",
            "bitchat_identity",
            "bitchat_crypto",
            "bitchat_groups",
            "geohash_prefs",
            "geohash_alias_registry",
            "geohash_conversation_registry",
            "emoji_picker_history"
        )
        forbiddenPrefs.forEach { pref ->
            assertFalse("$pref must NEVER be on KeepList", KeepList.isKeptPreferenceFile("$pref.xml"))
        }

        assertFalse(KeepList.isKeptDatabaseFile("bitchat_conversations.db"))
        assertFalse(KeepList.isKeptRelativePath("files/images"))
        assertFalse(KeepList.isKeptRelativePath("files/voicenotes"))
        assertFalse(KeepList.isKeptRelativePath("files/remote_media"))
        assertFalse(KeepList.isKeptRelativePath("cache/remote_media"))
    }

    @Test
    fun `post-delete verification re-scan catches files recreated concurrently during wipe`() {
        val context = RuntimeEnvironment.getApplication()
        val dataDir = File(context.applicationInfo.dataDir)
        val recreatedFile = File(dataDir, "files/recreated_mid_wipe.bin")

        val result = SandboxWipe.wipe(context, KeepList) {
            // Simulate a racing background thread recreating a non-kept file after deletion walked files/.
            recreatedFile.parentFile?.mkdirs()
            recreatedFile.writeText("late-write")
            true
        }

        assertFalse("Wipe must report unconfirmed when re-scan finds recreated leftovers", result.confirmed)
        assertTrue(
            "Expected recreated file in leftoverPaths=${result.leftoverPaths}",
            "files/recreated_mid_wipe.bin" in result.leftoverPaths
        )
        recreatedFile.delete()
    }

    @Test
    fun `PanicMarker durable write persists marker without leaving temporary files`() {
        val context = RuntimeEnvironment.getApplication()
        PanicMarker.clearPending(context)
        PanicMarker.takeSavedScreensStale(context)

        assertTrue(PanicMarker.markPending(context))
        assertTrue(PanicMarker.isPending(context))
        PanicMarker.markSavedScreensStale(context)

        val tmpFiles = context.filesDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue("No temporary marker files may remain: $tmpFiles", tmpFiles.isEmpty())
        assertTrue(PanicMarker.takeSavedScreensStale(context))
        assertTrue(PanicMarker.clearPending(context))
    }
}
