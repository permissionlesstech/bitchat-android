package com.bitchat.android.language

import android.app.Notification
import android.app.NotificationManager
import android.content.res.Configuration
import android.os.LocaleList
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.NotificationManagerCompat
import androidx.core.os.LocaleListCompat
import com.bitchat.android.BitchatApplication
import com.bitchat.android.R
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.service.MeshServicePreferences
import com.bitchat.android.service.notifications.AppNotificationChannel
import com.bitchat.android.ui.LanguagePreferenceManager
import com.bitchat.android.ui.appStrings
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/** Android 12 and older know nothing of a language chosen in the app; see [LocalizedApplication]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = ShippedStringsApplication::class, qualifiers = "en-rUS")
class InAppLanguageTest {
    private val app get() = RuntimeEnvironment.getApplication() as LocalizedApplication
    private val systemNotifications get() = app.getSystemService(NotificationManager::class.java)

    @After
    fun tearDown() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    @Test
    fun `an app that starts without a screen speaks the language chosen earlier`() {
        startAppWithStoredLanguage("de")
        val service = Robolectric.buildService(MeshForegroundService::class.java).get()

        assertEquals(german(R.string.notification_mark_read), app.getString(R.string.notification_mark_read))
        assertEquals(german(R.string.media_not_sent), app.appStrings().get(R.string.media_not_sent))
        assertEquals(
            ShippedStrings.plural(Locale.GERMAN, R.plurals.notification_active_peers_body, 3)!!.format(3),
            app.resources.getQuantityString(R.plurals.notification_active_peers_body, 3, 3)
        )
        assertEquals(
            german(R.string.mesh_service_notification_content).format(2),
            service.buildNotification(activePeers = 2).extras.getString(Notification.EXTRA_TEXT)
        )
    }

    @Test
    fun `without a choice the app speaks the language of the phone`() {
        startAppWithStoredLanguage("")

        assertEquals(english(R.string.notification_mark_read), app.getString(R.string.notification_mark_read))
        speakOnPhone(Locale.FRENCH)
        assertEquals(
            ShippedStrings.text(Locale.FRENCH, R.string.notification_mark_read),
            app.getString(R.string.notification_mark_read)
        )
    }

    @Test
    fun `the chosen language stays when the phone changes its own`() {
        LanguagePreferenceManager.setLanguage(app, "de")
        speakOnPhone(Locale.FRENCH)

        assertEquals(german(R.string.notification_mark_read), app.getString(R.string.notification_mark_read))
        // AppCompat takes the languages of the phone from here.
        assertEquals(LocaleList(Locale.GERMAN, Locale.FRENCH), app.resources.configuration.locales)
    }

    @Test
    fun `only the language differs from the phone`() {
        LanguagePreferenceManager.setLanguage(app, "de")
        assertEquals(Configuration.UI_MODE_NIGHT_NO, app.nightMode())

        RuntimeEnvironment.setQualifiers("+night")

        assertEquals(Configuration.UI_MODE_NIGHT_YES, app.nightMode())
        assertEquals("de", app.resources.configuration.locales[0].language)
    }

    @Test
    fun `channels are named again when the language changes`() {
        NotificationManagerCompat.from(app).let {
            com.bitchat.android.service.notifications.NotificationManager(app, it)
        }
        val messages = AppNotificationChannel.DirectMessages.id
        assertEquals(
            english(R.string.notification_channel_direct_messages),
            systemNotifications.getNotificationChannel(messages).name
        )

        LanguagePreferenceManager.setLanguage(app, "de")
        assertEquals(
            german(R.string.notification_channel_direct_messages),
            systemNotifications.getNotificationChannel(messages).name
        )
        assertEquals(
            german(R.string.notification_channel_direct_messages_description),
            systemNotifications.getNotificationChannel(messages).description
        )

        LanguagePreferenceManager.setLanguage(app, "")
        assertEquals(
            english(R.string.notification_channel_direct_messages),
            systemNotifications.getNotificationChannel(messages).name
        )
        // One that was never needed does not appear because of a change of language.
        assertNull(systemNotifications.getNotificationChannel(AppNotificationChannel.ApkDownload.id))
    }

    @Test
    @Config(sdk = [32, 34])
    fun `channels are named again when the phone changes its language`() {
        AppNotificationChannel.ApkDownload.create(app)

        speakOnPhone(Locale.GERMAN)

        assertEquals(
            german(R.string.apk_download_channel_name),
            systemNotifications.getNotificationChannel(AppNotificationChannel.ApkDownload.id).name
        )
    }

    @Test
    fun `the notification of the running service follows a change of language`() {
        MeshServicePreferences.init(app)
        MeshServicePreferences.setBackgroundEnabled(true)
        shadowOf(app).grantPermissions(
            android.Manifest.permission.BLUETOOTH_CONNECT,
            android.Manifest.permission.BLUETOOTH_SCAN,
            android.Manifest.permission.BLUETOOTH_ADVERTISE,
        )
        val controller = Robolectric.buildService(MeshForegroundService::class.java).create()
        val service = controller.get()
        // As after the service was promoted, without starting any radio.
        MeshForegroundService::class.java.getDeclaredField("isInForeground").apply {
            isAccessible = true
            setBoolean(service, true)
        }

        LanguagePreferenceManager.setLanguage(app, "de")

        val shown = shadowOf(service).lastForegroundNotification
        assertEquals(
            german(R.string.mesh_service_notification_content).format(0),
            shown.extras.getString(Notification.EXTRA_TEXT)
        )
        controller.destroy()
    }

    @Test
    fun `every part of the app is of a kind that follows the language`() {
        assertTrue(LocalizedApplication::class.java.isAssignableFrom(BitchatApplication::class.java))
        val services = declared("service")
        val activities = declared("activity") - "com.bitchat.android.panic.ProcessRestartActivity" // Shows nothing.
        assertTrue(services.isNotEmpty() && activities.isNotEmpty())
        services.forEach {
            assertTrue("$it must be a LocalizedService", LocalizedService::class.java.isAssignableFrom(Class.forName(it)))
        }
        activities.forEach {
            assertTrue("$it must be an AppCompatActivity", AppCompatActivity::class.java.isAssignableFrom(Class.forName(it)))
        }
    }

    private fun english(id: Int) = ShippedStrings.text(Locale.ENGLISH, id)!!

    private fun german(id: Int) = ShippedStrings.text(Locale.GERMAN, id)!!
        .also { assertNotEquals(it, english(id)) }

    private fun LocalizedApplication.nightMode() =
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    /** The names under which the manifest declares the app's own components of a kind. */
    private fun declared(tag: String): List<String> {
        val manifest = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")
            .map(::File)
            .first(File::isFile)
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
            .getElementsByTagName(tag)
        return (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("android:name") }
            .filter { it.startsWith(".") }
            .map { "com.bitchat.android$it" }
    }

    private fun startAppWithStoredLanguage(tag: String) {
        // Where AppCompat keeps the choice before Android 13.
        app.openFileOutput("androidx.appcompat.app.AppCompatDelegate.application_locales_record_file", 0).use {
            it.write("""<?xml version='1.0' encoding='UTF-8'?><locales application_locales="$tag" />""".toByteArray())
        }
        app.onCreate()
    }

    private fun speakOnPhone(locale: Locale) {
        RuntimeEnvironment.setQualifiers("+${locale.language}")
        app.onConfigurationChanged(app.resources.configuration)
    }
}
