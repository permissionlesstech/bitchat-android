package com.bitchat.android.onboarding

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bitchat.android.AppPhase
import com.bitchat.android.MainActivity
import com.bitchat.android.navigation.ChatRoute
import com.bitchat.android.navigation.OnboardedApp
import com.bitchat.android.navigation.PrivateChatRoute
import com.bitchat.android.testhook.ReadinessOverride
import com.bitchat.android.ui.NotificationManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A notification intent opens its chat when it arrives, and not when the system hands it back to
 * an Activity relaunched from Recents: that one was started with it some time ago, possibly under
 * an identity a panic has ended since.
 */
@RunWith(AndroidJUnit4::class)
class RelaunchedIntentTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before
    fun ready() {
        OnboardedApp.prepare()
        ReadinessOverride.snapshot = com.bitchat.android.onboarding.ready()
    }

    @After
    fun clear() = ReadinessOverride.clear()

    @Test
    fun aNotificationThatJustArrivedOpensItsChat() {
        ActivityScenario.launch<MainActivity>(notificationIntent()).use { scenario ->
            await("the notified chat") {
                scenario.read { it.navigator.backStack.lastOrNull() } == PrivateChatRoute(PEER)
            }
        }
    }

    @Test
    fun theSameIntentRelaunchedFromRecentsOpensOnlyChat() {
        val relaunched = notificationIntent().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        ActivityScenario.launch<MainActivity>(relaunched).use { scenario ->
            await("init") { scenario.read { it.startupGate.phase.value } == AppPhase.READY }
            // The intent is looked at when init reports READY, on the main thread; let that run.
            instrumentation.waitForIdleSync()

            assertTrue(
                "the launch flag did not reach the Activity, so this run proves nothing",
                scenario.read { it.intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 },
            )
            assertEquals(listOf<Any>(ChatRoute), scenario.read { it.navigator.backStack.toList() })
        }
    }

    private fun notificationIntent() = Intent(context, MainActivity::class.java)
        .putExtra(NotificationManager.EXTRA_OPEN_PRIVATE_CHAT, true)
        .putExtra(NotificationManager.EXTRA_PEER_ID, PEER)

    private fun <T> ActivityScenario<MainActivity>.read(block: (MainActivity) -> T): T {
        var value: T? = null
        onActivity { value = block(it) }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < deadline)
            Thread.sleep(50)
        }
    }

    private companion object {
        const val PEER = "0123456789abcdef"
    }
}
