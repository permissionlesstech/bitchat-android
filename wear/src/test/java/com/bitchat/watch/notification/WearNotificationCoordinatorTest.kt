package com.bitchat.watch.notification

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.spy
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WearNotificationCoordinatorTest {
    @Test
    fun `each message of a group keeps its own sender`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val group = "group_" + "01".repeat(16)
        val coordinator = WearNotificationCoordinator(withoutAppResources(app))
        coordinator.onGroupMessage(group, "alice @ night hike", "camp is by the lake")
        coordinator.onGroupMessage(group, "bob @ night hike", "bring water please")

        val shown = app.getSystemService(NotificationManager::class.java).activeNotifications.single()
        val style = NotificationCompat.MessagingStyle
            .extractMessagingStyleFromNotification(shown.notification)!!
        assertEquals(
            listOf("alice @ night hike" to "camp is by the lake", "bob @ night hike" to "bring water please"),
            style.messages.map { it.person?.name.toString() to it.text.toString() }
        )
    }

    /** These tests run without the resources of the app: every text is the same. */
    private fun withoutAppResources(app: Application): Context {
        val texts = spy(app.resources)
        doReturn("text").`when`(texts).getString(anyInt())
        doReturn("text").`when`(texts).getText(anyInt())
        return object : ContextWrapper(app) {
            override fun getResources(): Resources = texts
            override fun getApplicationContext(): Context = this
        }
    }
}
