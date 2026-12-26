package com.bitchat.android.cashu

import org.junit.Assert.assertEquals
import com.bitchat.android.ui.wallet.pasted
import org.junit.Test

class CashuWalletTest {
    @Test
    fun pastedTextLosesLineBreaksAndLinkPrefixes() {
        assertEquals("cashuBabcdef", pasted(" cashuBabc\n def \n"))
        assertEquals("cashuBabc", pasted("cashu:cashuBabc"))
        assertEquals("LNBC10N1ABC", pasted("LIGHTNING:LNBC10N1ABC"))
        assertEquals("lnbc10n1abc", pasted("lightning://lnbc10n1abc"))
        assertEquals("https://mint.example/path", pasted("https://mint.example/path"))
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CashuMintListTest {
    private val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun theWalletStartsWithoutAMintAndTheChosenOneGoesFirst() {
        assertEquals(emptyList<String>(), CashuWallet.mints(context))
        org.junit.Assert.assertThrows(Exception::class.java) { CashuWallet.defaultMint(context) }
        CashuWallet.useMint(context, "https://mint.example")
        CashuWallet.useMint(context, " https://other.example/ ")
        assertEquals(listOf("https://other.example", "https://mint.example"), CashuWallet.mints(context))
        CashuWallet.useMint(context, "https://mint.example")
        assertEquals(listOf("https://mint.example", "https://other.example"), CashuWallet.mints(context))
        assertEquals("https://mint.example", CashuWallet.defaultMint(context))
    }

    @Test
    fun aTokenToTakeBackIsRememberedUntilItIsSettled() {
        CashuWallet.owe(context, "cashuBone", "https://mint.example")
        CashuWallet.owe(context, "cashuBtwo", "https://other.example")
        assertEquals(mapOf("cashuBone" to "https://mint.example", "cashuBtwo" to "https://other.example"), CashuWallet.owed(context))
        CashuWallet.owe(context, "cashuBone", null)
        assertEquals(mapOf("cashuBtwo" to "https://other.example"), CashuWallet.owed(context))
    }
}
