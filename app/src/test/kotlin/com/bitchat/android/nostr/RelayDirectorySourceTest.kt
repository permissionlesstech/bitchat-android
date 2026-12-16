package com.bitchat.android.nostr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RelayDirectorySourceTest {

    @Test
    fun `georelay remote URL points to reviewed bitchat directory`() {
        assertEquals(
            "https://raw.githubusercontent.com/permissionlesstech/bitchat/refs/heads/main/relays/online_relays_gps.csv",
            RelayDirectory.ASSET_FILE_URL
        )
    }

    @Test
    fun `bundled nostr_relays asset parses valid relay entries`() {
        val assetFile = listOf(
            File("src/main/assets/nostr_relays.csv"),
            File("app/src/main/assets/nostr_relays.csv")
        ).firstOrNull { it.isFile }
        assertTrue("Expected bundled relay asset nostr_relays.csv", assetFile != null)
        val lines = assetFile!!.readLines()
        assertTrue("Expected header + relay rows", lines.size > 50)
        assertEquals("relay url,latitude,longitude", lines.first().trim().lowercase())
        val dataLines = lines.drop(1).filter { it.isNotBlank() }
        assertTrue(dataLines.all { line ->
            val parts = line.split(",")
            parts.size >= 3 &&
                parts[0].trim().isNotEmpty() &&
                parts[1].trim().toDoubleOrNull()?.let { it in -90.0..90.0 } == true &&
                parts[2].trim().toDoubleOrNull()?.let { it in -180.0..180.0 } == true
        })
    }
}
