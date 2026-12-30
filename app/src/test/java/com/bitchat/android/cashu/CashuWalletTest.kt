package com.bitchat.android.cashu

import kotlinx.coroutines.runBlocking
import org.cashudevkit.Id
import org.cashudevkit.QuoteState
import org.cashudevkit.WalletDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.bitchat.android.ui.wallet.pasted
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock

class CashuWalletTest {
    @Test
    fun aRestoreRaisesTheCounterAndNeverAddsToIt() = runBlocking<Unit> {
        var counter = 0u
        val db = mock<WalletDatabase> { onBlocking { incrementKeysetCounter(any(), any()) }.doAnswer { counter += it.getArgument<Int>(1).toUInt(); counter } }
        val keeper = CashuWallet.CounterKeeper(db)
        val keyset = Id("00ad268c4d1f5826")
        assertEquals(120u, keeper.incrementKeysetCounter(keyset, 120u))
        repeat(5) { assertEquals(120u, keeper.incrementKeysetCounter(keyset, 120u)) }
        assertEquals(120u, keeper.incrementKeysetCounter(keyset, 7u))
        assertEquals(150u, keeper.incrementKeysetCounter(keyset, 150u))
    }

    @Test
    fun pastedTextLosesLineBreaksAndLinkPrefixes() {
        assertEquals("cashuBabcdef", pasted(" cashuBabc\n def \n"))
        assertEquals("cashuBabc", pasted("cashu:cashuBabc"))
        assertEquals("LNBC10N1ABC", pasted("LIGHTNING:LNBC10N1ABC"))
        assertEquals("lnbc10n1abc", pasted("lightning://lnbc10n1abc"))
        assertEquals("https://mint.example/path", pasted("https://mint.example/path"))
    }

    @Test
    fun anInvoiceIsForgottenOnlyOnTheMintsWord() {
        val now = 1_000L
        assertTrue(CashuWallet.quoteOver(QuoteState.ISSUED, 0, now))
        assertTrue(CashuWallet.quoteOver(QuoteState.UNPAID, 999, now))
        assertFalse(CashuWallet.quoteOver(QuoteState.UNPAID, 1_000, now))
        // No expiry named.
        assertFalse(CashuWallet.quoteOver(QuoteState.UNPAID, 0, now))
        // Paid in time but not minted yet, however old the invoice is.
        assertFalse(CashuWallet.quoteOver(QuoteState.PAID, 1, now))
        assertFalse(CashuWallet.quoteOver(QuoteState.PENDING, 1, now))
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
