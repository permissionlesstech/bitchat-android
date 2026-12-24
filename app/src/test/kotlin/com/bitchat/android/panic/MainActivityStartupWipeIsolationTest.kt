package com.bitchat.android.panic

import android.app.Application
import com.bitchat.android.BitchatApplication
import com.bitchat.android.MainActivity
import com.bitchat.android.MainActivity_MembersInjector
import com.bitchat.android.chat.session.MainActivitySession
import com.bitchat.android.service.AppShutdownCoordinator
import dagger.Lazy
import dagger.internal.Provider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

/**
 * Verifies that fail-closed incomplete-wipe recovery keeps MainActivity's and BitchatApplication's
 * session/identity dependency graphs uninitialized during Hilt field injection.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MainActivityStartupWipeIsolationTest {

    @After
    fun tearDown() {
        StartupWipe.resetForTest()
        PanicMarker.clearPending(RuntimeEnvironment.getApplication())
    }

    @Test
    fun `every Inject field on MainActivity and BitchatApplication is dagger Lazy`() {
        for (entryPoint in listOf(MainActivity::class.java, BitchatApplication::class.java)) {
            val injectedFields = entryPoint.declaredFields.filter { field ->
                field.isAnnotationPresent(Inject::class.java)
            }
            assertTrue(
                "${entryPoint.simpleName} must declare Hilt @Inject fields",
                injectedFields.isNotEmpty()
            )
            for (field in injectedFields) {
                assertEquals(
                    "${entryPoint.simpleName}.${field.name} must be dagger.Lazy so Hilt injection " +
                        "cannot eagerly initialize identity/storage during incomplete StartupWipe",
                    Lazy::class.java,
                    field.type
                )
            }
        }
    }

    @Test
    fun `generated MainActivity_MembersInjector does not resolve session or identity providers`() {
        val resolutions = AtomicInteger(0)
        val shutdownProvider = Provider<AppShutdownCoordinator> {
            resolutions.incrementAndGet()
            error("shutdownCoordinator must stay lazy during Hilt injection")
        }
        val restarterProvider = Provider<ProcessRestarter> {
            resolutions.incrementAndGet()
            error("processRestarter must stay lazy during Hilt injection")
        }
        val cleanupsProvider = Provider<Set<PanicCleanup>> {
            resolutions.incrementAndGet()
            error("panicCleanups must stay lazy during Hilt injection")
        }
        val sessionProvider = Provider<MainActivitySession> {
            resolutions.incrementAndGet()
            error("sessionProvider must stay lazy during Hilt injection")
        }

        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        MainActivity_MembersInjector.create(
            shutdownProvider,
            restarterProvider,
            cleanupsProvider,
            sessionProvider
        ).injectMembers(activity)

        assertEquals(
            "Hilt injection must not resolve any MainActivity provider eagerly",
            0,
            resolutions.get()
        )
        assertNotNull(activity.shutdownCoordinator)
        assertNotNull(activity.processRestarter)
        assertNotNull(activity.panicCleanups)
        assertNotNull(activity.sessionProvider)

        val sessionField = MainActivity::class.java.getDeclaredField("session").apply {
            isAccessible = true
        }
        assertNull(
            "Active session must remain null until MainActivity passes the StartupWipe guard",
            sessionField.get(activity)
        )
    }

    @Test
    fun `BitchatApplication recognizes restart helper process name`() {
        assertTrue(BitchatApplication.isRestartHelperProcessName("com.bitchat.droid:restart"))
        assertTrue(BitchatApplication.isRestartHelperProcessName("com.bitchat.droid.debug:restart"))
        org.junit.Assert.assertFalse(BitchatApplication.isRestartHelperProcessName("com.bitchat.droid"))
        org.junit.Assert.assertFalse(BitchatApplication.isRestartHelperProcessName(null))
    }
}
