package com.bitchat.android.hotspot

import android.content.Context
import android.content.res.Configuration
import android.icu.util.ULocale
import androidx.core.content.ContextCompat
import com.bitchat.android.R
import com.bitchat.android.ui.LanguagePreferenceManager
import java.util.Locale

/**
 * Chooses the language of the hotspot download page. The visitor reads the page on their own phone,
 * so their browser decides; the language of this app only serves when the browser asks for none we have.
 */
internal class HotspotPageLanguages(private val context: Context) {

    /**
     * The tags whose texts Android finds. An install from Google Play may lack languages the sharing
     * phone doesn't use, and a page must not call English texts Arabic.
     */
    private val supported: List<String> by lazy {
        val english = localizedContext(ENGLISH).getString(R.string.hotspot_page_note_body)
        LanguagePreferenceManager.readLanguageTags(context, R.xml.locales_config)
            .filter { localizedContext(it).getString(R.string.hotspot_page_note_body) != english } + ENGLISH
    }

    /** Always one of our own language tags, never text from the header. */
    fun choose(acceptLanguage: String?): String =
        bestMatch(parseAcceptLanguage(acceptLanguage), supported)
            ?: bestMatch(appLanguages(), supported)
            ?: ENGLISH

    fun localizedContext(languageTag: String): Context = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(languageTag))
        }
    )

    private fun appLanguages(): List<ULocale> {
        // Up to Android 12 the application context doesn't know the language chosen in the app.
        val locales = ContextCompat.getContextForLanguage(context).resources.configuration.locales
        return List(locales.size()) { ULocale.forLocale(locales[it]) }
    }

    companion object {
        const val ENGLISH = "en"

        // Browsers send a few hundred characters at most.
        private const val MAX_HEADER_LENGTH = 1000

        private val LANGUAGE_RANGE = Regex(
            """([a-z]{2,8}(?:-[a-z0-9]{1,8})*)(?:\s*;\s*q=(0(?:\.[0-9]{0,3})?|1(?:\.0{0,3})?))?""",
            RegexOption.IGNORE_CASE,
        )

        /** Codes Android or older browsers use for languages we list under another code. */
        private val ALIASES = mapOf("iw" to "he", "in" to "id", "tl" to "fil")

        /** The languages an Accept-Language header asks for, best first. Skips what it can't read. */
        fun parseAcceptLanguage(header: String?): List<ULocale> {
            if (header == null || header.length > MAX_HEADER_LENGTH) return emptyList()
            return header.split(',')
                .mapNotNull { LANGUAGE_RANGE.matchEntire(it.trim()) }
                .map { it.groupValues[1] to (it.groupValues[2].toFloatOrNull() ?: 1f) }
                .filter { (_, quality) -> quality > 0f }
                .sortedByDescending { (_, quality) -> quality }
                .map { (tag, _) -> ULocale.forLanguageTag(tag) }
        }

        /**
         * The supported tag for the first requested locale that has one. The script has to match, or
         * the visitor could not read the page: zh-HK is written like zh-TW, and pa-IN not like pa-PK.
         */
        fun bestMatch(requested: List<ULocale>, supported: List<String>): String? {
            val candidates = supported.map { it to ULocale.forLanguageTag(it) }
            return requested.firstNotNullOfOrNull { locale ->
                val readable = candidates.filter { (_, candidate) ->
                    candidate.languageCode() == locale.languageCode() && candidate.likelyScript() == locale.likelyScript()
                }
                val match = readable.find { (_, candidate) -> candidate.country == locale.country }
                    ?: readable.find { (_, candidate) -> candidate.country.isEmpty() }
                    ?: readable.firstOrNull()
                match?.first
            }
        }

        fun isRightToLeft(languageTag: String): Boolean = ULocale.forLanguageTag(languageTag).isRightToLeft

        private fun ULocale.languageCode(): String = ALIASES[language] ?: language

        private fun ULocale.likelyScript(): String = ULocale.addLikelySubtags(this).script
    }
}
