package com.bitchat.android.language

import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.core.app.LocaleManagerCompat
import androidx.core.os.LocaleListCompat
import com.bitchat.android.service.notifications.AppNotificationChannel
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * An application whose own texts are in the language chosen in the app.
 *
 * Android 13 applies that choice to the whole process. Before it, AppCompat applies it to
 * activities only, and everything that lives outside a screen (notifications, services, receivers,
 * workers, notices written into a chat) would speak the language of the phone. Here `getString`,
 * plurals and the rest come out right wherever the application context is used.
 */
open class LocalizedApplication : Application() {
    private class Localized(val locales: LocaleList, val resources: Resources)

    /** What the user chose, empty for the language of the phone. */
    @Volatile
    private var chosen: LocaleListCompat = LocaleListCompat.getEmptyLocaleList()

    @Volatile
    private var localized: Localized? = null

    private val _textLanguage = MutableStateFlow<Locale?>(null)

    /** The language texts are in now, for what stays on show and has to be written again. */
    val textLanguage: StateFlow<Locale?> = _textLanguage.asStateFlow()

    /** Not read any earlier: an unfinished wipe, which comes first, deletes the choice as well. */
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            chosen = LocaleManagerCompat.getApplicationLocales(this)
        }
        _textLanguage.value = resources.configuration.locales[0]
    }

    override fun getResources(): Resources {
        val phone = super.getResources()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return phone
        val choice = chosen
        if (choice.isEmpty) return phone

        // The languages of the phone come after the chosen one, as AppCompat has it. It also takes
        // them from here when it works out the language of an activity.
        val locales = choice.followedBy(phone.configuration.locales)
        localized?.takeIf { it.locales == locales }?.let { return it.resources }
        // Only the language is set, so that everything else still follows the phone.
        val override = Configuration().apply {
            fontScale = 0f
            setLocales(locales)
        }
        return createConfigurationContext(override).resources
            .also { localized = Localized(locales, it) }
    }

    /**
     * Must be told before AppCompat is: it stores the choice later, so that reading it back here
     * could still give the old one.
     */
    fun onLanguageChosen(locales: LocaleListCompat) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        chosen = locales
        updateTextLanguage()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateTextLanguage()
    }

    /** After a change in the app or on the phone. */
    private fun updateTextLanguage() {
        val language = resources.configuration.locales[0]
        if (language == _textLanguage.value) return
        _textLanguage.value = language
        AppNotificationChannel.renameExisting(this)
    }

    private fun LocaleListCompat.followedBy(others: LocaleList): LocaleList {
        val all = (0 until size()).mapNotNull { get(it) } + (0 until others.size()).map { others[it] }
        return LocaleList(*all.distinct().toTypedArray())
    }
}
