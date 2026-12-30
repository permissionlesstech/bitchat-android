package com.bitchat.android.cashu

import kotlinx.coroutines.runBlocking
import org.cashudevkit.Id
import org.cashudevkit.QuoteState
import org.cashudevkit.WalletDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.bitchat.android.ui.wallet.pasted
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock

/** NUT-12 test vector plus the denomination inventory, exact selection and fee logic. */
class CashuWalletTest {
    private val mintKey = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val secret = "daf4dd00a2b68a0858a80450f52c8a7d2ccf87d375e43e216e0c571f089f63e9"
    private val c = "024369d2d22a80ecf78f3937da9d5f30c1b9f74f0c32684d583cca0fa6a61cdcfc"
    private val e = "b31e58ac6527f34975ffab13e70a48b6d2b0d35abc4b03f0151f09ee1a9763d4"
    private val s = "8fbae004c59e754d71df67e392b6ae4e29293113ddc2ec86592a0431d16306d8"
    private val r = "a6d13fcd7a18442e6076f5e1e7c887ad5de40a019824bdfa9fe740d302e8d861"

    @Test
    fun dleqVectorVerifiesAndTamperingFails() {
        assertTrue(CashuDleq.verify(secret, c, e, s, r, mintKey))
        assertFalse(CashuDleq.verify(secret + "0", c, e, s, r, mintKey))
        assertFalse(CashuDleq.verify(secret, c, e, s, r, c))
        assertFalse(CashuDleq.verify(secret, "zz", e, s, r, mintKey))
    }

    @Test
    fun splitTargetBuildsCompleteSets() {
        // Empty wallet, 2100 sat: two full 1…512 sets, mint splits the 54 left over.
        assertEquals((CashuWallet.SET_AMOUNTS + CashuWallet.SET_AMOUNTS).sorted(), CashuWallet.splitTarget(2100, emptyMap()).sorted())
        assertTrue(CashuWallet.splitTarget(500, emptyMap()).isEmpty())
        // One set minus the 64 and the 1; receiving 100 restores both, 40 is too little to.
        val have = CashuWallet.SET_AMOUNTS.associateWith { 1 } - 64L - 1L
        assertEquals(listOf(1L, 64L), CashuWallet.splitTarget(100, have).sorted())
        assertTrue(CashuWallet.splitTarget(40, have).isEmpty())
    }

    @Test
    fun aLargeBalanceAsksForNoMoreThanOneSwapCanCarry() {
        val target = CashuWallet.splitTarget(5_000_000, emptyMap())
        assertEquals(CashuWallet.SET_AMOUNTS.associateWith { 10 }, target.groupingBy { it }.eachCount())
        // The sets are complete already.
        assertTrue(CashuWallet.splitTarget(5_000_000, CashuWallet.SET_AMOUNTS.associateWith { 10 }).isEmpty())
    }

    @Test
    fun ecashLockedToAKeyIsNotTaken() {
        val proof = CashuProof(1, "00ab", secret, c)
        assertTrue(CashuWallet.plain(proof))
        assertFalse(CashuWallet.plain(proof.copy(secret = """["P2PK",{"nonce":"00","data":"$c"}]""")))
        // Readers of JSON skip white space.
        assertFalse(CashuWallet.plain(proof.copy(secret = " \n[\"HTLC\",{}]")))
        // A mint takes a compressed point only.
        assertFalse(CashuWallet.plain(proof.copy(C = "04" + c.drop(2) + c.drop(2))))
        assertFalse(CashuWallet.plain(proof.copy(C = "")))
    }

    @Test
    fun oneSetPaysEveryAmountExactly() {
        val amounts = CashuWallet.SET_AMOUNTS
        for (amount in 1..CashuWallet.MAX_OFFLINE_AMOUNT) {
            assertEquals(amount, CashuWallet.selectExact(amount, amounts)?.sumOf { amounts[it] })
            // The change the mint is asked for when the exact amount is not at hand.
            assertEquals(amount, CashuWallet.parts(amount).sum())
        }
        assertEquals(listOf(1L, 4L, 32L), CashuWallet.parts(37))
        assertNull(CashuWallet.selectExact(1024, amounts))
        assertNull(CashuWallet.selectExact(3, listOf(2, 2, 4)))
        assertEquals(2, CashuWallet.selectExact(12, listOf(4, 4, 4, 8))?.size)
    }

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
    fun feeRoundsUpPerBatch() {
        assertEquals(1, CashuWallet.fee(1, 150))
        assertEquals(1, CashuWallet.fee(6, 150))
        assertEquals(2, CashuWallet.fee(7, 150))
        assertEquals(0, CashuWallet.fee(3, 0))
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

    @Test fun aMissedLimitIsNotReusedForALongerOne() {
        val missed = CashuWallet.Probe(at = 1_000, limit = 2_000, answer = false)
        assertEquals(false, missed.reused(2_000, now = 11_000))
        assertEquals(null, missed.reused(6_000, now = 1_001))
        assertEquals(null, missed.reused(2_000, now = 11_001))
        val answered = CashuWallet.Probe(at = 1_000, limit = 2_000, answer = true)
        assertEquals(true, answered.reused(6_000, now = 11_000))
        assertEquals(null, answered.reused(6_000, now = 11_001))
    }
}
