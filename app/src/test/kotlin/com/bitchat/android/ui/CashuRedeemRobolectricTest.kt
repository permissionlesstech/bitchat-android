package com.bitchat.android.ui

import com.bitchat.android.ui.message.openInCashuWallet
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import com.bitchat.android.features.cashu.CashuTokenDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CashuRedeemRobolectricTest {
    private val validToken = "cashuA" + Base64.getUrlEncoder().withoutPadding().encodeToString(
        """{"token":[{"mint":"https://mint.example.com","proofs":[{"amount":21}]}],"unit":"sat"}"""
            .toByteArray(StandardCharsets.UTF_8)
    )

    @Test
    fun `a token opens in an installed wallet`() {
        val launched = mutableListOf<Intent>()

        assertTrue(openInCashuWallet(validToken) { launched += it })

        assertEquals(listOf(CashuTokenDecoder.walletUri(validToken)), launched.map { it.dataString })
    }

    @Test
    fun `without a wallet the token is offered to nothing else`() {
        val tried = mutableListOf<Intent>()

        assertFalse(
            openInCashuWallet(validToken) {
                tried += it
                throw ActivityNotFoundException("No wallet")
            }
        )

        assertEquals(listOf("cashu"), tried.map { it.data?.scheme })
    }

    @Test
    fun `text that is no token opens nothing`() {
        val launched = mutableListOf<Intent>()

        assertFalse(openInCashuWallet("not-a-token") { launched += it })

        assertTrue(launched.isEmpty())
    }
}
