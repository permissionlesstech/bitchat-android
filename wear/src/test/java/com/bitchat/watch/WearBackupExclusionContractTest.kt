package com.bitchat.watch

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class WearBackupExclusionContractTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    @Test
    fun manifestDeclaresAllowBackupFalseAndDataExtractionRules() {
        val manifest = File(root, "wear/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
    }

    @Test
    fun dataExtractionRulesExcludeCloudBackupAndDeviceTransfer() {
        val rules = File(root, "wear/src/main/res/xml/data_extraction_rules.xml").readText()
        assertTrue(rules.contains("<cloud-backup>"))
        assertTrue(rules.contains("<device-transfer>"))
        for (domain in listOf("root", "file", "database", "sharedpref", "external")) {
            assertTrue("Missing exclusion for $domain", rules.contains("""domain="$domain" path="." """))
        }
    }
}
