package com.bitchat.android.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import java.nio.charset.StandardCharsets
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CashuRedeemRobolectricTest {
    private val validToken = "cashuA" + Base64.getUrlEncoder().withoutPadding().encodeToString(
        """{"token":[{"mint":"https://mint.example.com","proofs":[{"amount":21}]}],"unit":"sat"}"""
            .toByteArray(StandardCharsets.UTF_8)
    )

    @Test
    fun `missing cashu wallet requires confirmation instead of opening clearnet browser`() {
        val app = RuntimeEnvironment.getApplication()
        TorPreferenceManager.set(app, TorMode.ON)
        val launched = mutableListOf<Intent>()

        val torOnReason = redeemCashu(app, validToken, preferWallet = true) { intent ->
            if (intent.data?.scheme == "cashu") throw ActivityNotFoundException("No wallet")
            launched += intent
        }
        assertEquals(CashuWebConfirmReason.NO_WALLET_TOR_ON, torOnReason)
        assertTrue(launched.isEmpty())

        TorPreferenceManager.set(app, TorMode.OFF)
        val torOffReason = redeemCashu(app, validToken, preferWallet = true) { intent ->
            if (intent.data?.scheme == "cashu") throw ActivityNotFoundException("No wallet")
            launched += intent
        }
        assertEquals(CashuWebConfirmReason.NO_WALLET_TOR_OFF, torOffReason)
        assertTrue(launched.isEmpty())
    }

    @Test
    fun `explicit web redeem requires confirmation whether Tor is on or off`() {
        val app = RuntimeEnvironment.getApplication()
        val launched = mutableListOf<Intent>()

        TorPreferenceManager.set(app, TorMode.ON)
        val torOnReason = redeemCashu(app, validToken, preferWallet = false) { launched += it }
        assertEquals(CashuWebConfirmReason.WEB_TOR_ON, torOnReason)
        assertTrue(launched.isEmpty())

        TorPreferenceManager.set(app, TorMode.OFF)
        val torOffReason = redeemCashu(app, validToken, preferWallet = false) { launched += it }
        assertEquals(CashuWebConfirmReason.WEB_TOR_OFF, torOffReason)
        assertTrue(launched.isEmpty())
    }

    @Test
    fun `installed cashu wallet opens directly and confirmed web fallback launches redeem uri`() {
        val app = RuntimeEnvironment.getApplication()
        TorPreferenceManager.set(app, TorMode.ON)
        val launched = mutableListOf<Intent>()

        val walletReason = redeemCashu(app, validToken, preferWallet = true) { launched += it }
        assertNull(walletReason)
        assertEquals(listOf(CashuTokenDecoder.walletUri(validToken)), launched.map { it.dataString })

        launched.clear()
        assertTrue(openCashuWebRedeem(app, validToken) { launched += it })
        assertEquals(listOf(CashuTokenDecoder.webRedeemUri(validToken)), launched.map { it.dataString })

        launched.clear()
        assertNull(redeemCashu(app, "not-a-token", preferWallet = true) { launched += it })
        assertNull(redeemCashu(app, "not-a-token", preferWallet = false) { launched += it })
        assertTrue(launched.isEmpty())
        assertFalse(openCashuWebRedeem(app, "not-a-token") { launched += it })
    }
}
