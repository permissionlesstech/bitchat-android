package com.bitchat.android.panic

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract test ensuring `StartupWipe.finishPendingWipe(this)` runs before `super.onCreate()`
 * and before any Hilt/Tor/Nostr/SQLite/FGS startup in `BitchatApplication`.
 */
class StartupWipeOrderTest {

    @Test
    fun `BitchatApplication runs StartupWipe before super onCreate and guards incomplete launch`() {
        val candidates = listOf(
            File("src/main/java/com/bitchat/android/BitchatApplication.kt"),
            File("app/src/main/java/com/bitchat/android/BitchatApplication.kt")
        )
        val sourceFile = candidates.firstOrNull(File::exists)
            ?: error("Could not locate BitchatApplication.kt")
        val codeOnly = sourceFile.readLines()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")

        val finishIdx = codeOnly.indexOf("StartupWipe.finishPendingWipe(this)")
        val superIdx = codeOnly.indexOf("super.onCreate()")
        val incompleteGuardIdx = codeOnly.indexOf("if (StartupWipe.isIncompleteOnLaunch)")
        val torInitIdx = codeOnly.indexOf("torManager.get().init")

        assertTrue("StartupWipe.finishPendingWipe must be called in BitchatApplication", finishIdx >= 0)
        assertTrue("StartupWipe.finishPendingWipe must run BEFORE super.onCreate()", finishIdx < superIdx)
        assertTrue("Incomplete launch guard must run after super.onCreate()", incompleteGuardIdx > superIdx)
        assertTrue("Incomplete launch guard must run BEFORE Tor/service initialization", incompleteGuardIdx < torInitIdx)
    }
}
