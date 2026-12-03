package com.bitchat.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The watch's app-private storage (the Noise keys, the identity store, favourites and private
 * conversations) must never be handed to cloud backup or to a device-to-device transfer.
 *
 * As on the phone, the invariant is deny-by-default over whole domains, which cannot go stale
 * when storage is renamed or added. The watch's minSdk is above the versions that read
 * `fullBackupContent`, so the data extraction rules are the only rule file.
 */
class WearBackupExclusionContractTest {

    private val rules = File("src/main/res/xml/data_extraction_rules.xml")
    private val manifest = File("src/main/AndroidManifest.xml")

    private val allDomains = setOf(
        "root",
        "file",
        "database",
        "sharedpref",
        "external",
        "device_root",
        "device_file",
        "device_database",
        "device_sharedpref"
    )

    /** Domains excluded at path "." within [section]. */
    private fun excludedDomains(section: String): Set<String> {
        val scope = Regex("""<$section[^>]*>(.*?)</$section>""", RegexOption.DOT_MATCHES_ALL)
            .find(rules.readText())
            ?.groupValues
            ?.get(1)
            ?: throw AssertionError("missing <$section> section")
        return Regex("""<exclude\s+domain="([^"]+)"\s+path="\."\s*/>""")
            .findAll(scope)
            .map { it.groupValues[1] }
            .toSet()
    }

    @Test
    fun `cloud backup excludes every storage domain`() {
        assertEquals(allDomains, excludedDomains("cloud-backup"))
    }

    @Test
    fun `device to device transfer excludes every storage domain`() {
        // allowBackup=false does not reliably disable device-to-device migration on Android 12+,
        // so this section is the only thing protecting a watch migration.
        assertEquals(allDomains, excludedDomains("device-transfer"))
    }

    @Test
    fun `no rule opts any path back in`() {
        assertFalse(rules.readText().contains("<include"))
    }

    @Test
    fun `the manifest still disables backup and points at the rules`() {
        val text = manifest.readText()
        assertTrue(text.contains("""android:allowBackup="false""""))
        assertTrue(text.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
    }
}
