package com.bitchat.android.ui.reactions.emoji

import android.content.Context
import android.graphics.Paint
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

/** The picker's sections, in Unicode order. [RECENT] is this user's own history. */
enum class EmojiCategory(internal val asset: String?) {
    RECENT(null),
    SMILEYS("smileys"),
    PEOPLE("people"),
    ANIMALS("animals"),
    FOOD("food"),
    TRAVEL("travel"),
    ACTIVITY("activity"),
    OBJECTS("objects"),
    SYMBOLS("symbols"),
    FLAGS("flags"),
}

/**
 * One emoji as the picker offers it.
 *
 * [variants] holds its other forms (skin tones, genders), starting with [emoji] itself, or is
 * empty when there are none. [keywords] is lower-case words to find it by.
 */
@Immutable
data class EmojiChoice(
    val emoji: String,
    val variants: List<String> = emptyList(),
    val keywords: String = "",
)

@Immutable
data class EmojiSection(val category: EmojiCategory, val choices: List<EmojiChoice>)

/**
 * Every emoji this device can draw, by category, with variants and search words.
 *
 * The lists in `assets/emoji/` come from AndroidX `emoji2-emojipicker` (Apache License 2.0).
 * Each line is an emoji, optionally followed by its variants, comma-separated.
 */
class EmojiCatalog internal constructor(val sections: List<EmojiSection>) {
    private val byForm: Map<String, EmojiChoice> = buildMap {
        for (section in sections) for (choice in section.choices) {
            put(choice.emoji, choice)
            for (variant in choice.variants) putIfAbsent(variant, choice)
        }
    }

    /** The choice [emoji] belongs to, also when it is one of the variants. */
    fun choiceFor(emoji: String): EmojiChoice? = byForm[emoji]

    /**
     * Emoji whose words start with every word of [query], best matches first: a whole-word match
     * beats a prefix, and otherwise catalog order holds. An emoji typed into the query finds
     * itself.
     */
    fun search(query: String, limit: Int = MAX_RESULTS): List<EmojiChoice> {
        val terms = query.lowercase(Locale.ROOT).split(WHITESPACE).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        choiceFor(query.trim())?.let { return listOf(it) }

        val exact = ArrayList<EmojiChoice>()
        val prefix = ArrayList<EmojiChoice>()
        for (section in sections) for (choice in section.choices) {
            val words = choice.keywords.split(' ')
            if (!terms.all { term -> words.any { it.startsWith(term) } }) continue
            if (terms.all { term -> term in words }) exact += choice else prefix += choice
        }
        return (exact + prefix).distinctBy { it.emoji }.take(limit)
    }

    companion object {
        private const val MAX_RESULTS = 240
        private val WHITESPACE = Regex("\\s+")
        private val mutex = Mutex()
        @Volatile private var cached: Pair<Locale, EmojiCatalog>? = null

        /** Loads once per process and language, off the main thread. */
        suspend fun load(context: Context): EmojiCatalog {
            val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
            cached?.takeIf { it.first == locale }?.let { return it.second }
            return mutex.withLock {
                cached?.takeIf { it.first == locale }?.let { return@withLock it.second }
                withContext(Dispatchers.Default) {
                    val paint = Paint()
                    read(context, locale, canDraw = paint::hasGlyph)
                }.also { cached = locale to it }
            }
        }

        /** Reads every category from the bundled lists, keeping what [canDraw] can show. */
        private fun read(context: Context, locale: Locale, canDraw: (String) -> Boolean): EmojiCatalog =
            read(locale, canDraw) { name ->
                context.assets.open("emoji/$name.csv").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }

        /** Builds the catalog from the list files, each read by [readList] from its name. */
        internal fun read(
            locale: Locale,
            canDraw: (String) -> Boolean,
            readList: (String) -> String,
        ): EmojiCatalog = EmojiCatalog(
            EmojiCategory.entries.mapNotNull { category ->
                val name = category.asset ?: return@mapNotNull null
                parseSection(category, readList(name), canDraw) { EmojiKeywords.of(it, locale) }
            }
        )

        /** Reads one category file, keeping only what [canDraw] can show. */
        internal fun parseSection(
            category: EmojiCategory,
            csv: String,
            canDraw: (String) -> Boolean,
            keywordsOf: (String) -> String,
        ): EmojiSection {
            val choices = csv.lineSequence()
                .map { line -> line.split(',').map(String::trim).filter(String::isNotEmpty) }
                .filter { it.isNotEmpty() && canDraw(it.first()) }
                .map { forms ->
                    val emoji = forms.first()
                    val others = forms.drop(1).filter(canDraw)
                    val variants = when {
                        others.isEmpty() || others == listOf(emoji) -> emptyList()
                        others.first() == emoji -> others
                        else -> listOf(emoji) + others
                    }
                    EmojiChoice(emoji, variants, keywordsOf(emoji))
                }
                .toList()
            return EmojiSection(category, choices)
        }
    }
}

/**
 * Words to find an emoji by: the Unicode names of its characters, the country for a flag (in
 * English and the app's language), and a few everyday words names do not cover.
 */
internal object EmojiKeywords {
    private const val ZERO_WIDTH_JOINER = 0x200D
    private const val VARIATION_SELECTOR_16 = 0xFE0F
    private val SKIN_TONES = 0x1F3FB..0x1F3FF
    private val TAGS = 0xE0020..0xE007F
    private val REGIONAL_INDICATORS = 0x1F1E6..0x1F1FF

    private val EVERYDAY_WORDS = mapOf(
        "❤️" to "love like", "🧡" to "love", "💛" to "love", "💚" to "love", "💙" to "love",
        "💜" to "love", "🖤" to "love", "🤍" to "love", "😍" to "love", "🥰" to "love",
        "😘" to "love kiss", "😂" to "lol haha laugh", "🤣" to "lol haha laugh rofl",
        "😆" to "haha laugh", "👍" to "yes ok like agree +1", "👎" to "no dislike -1",
        "👌" to "ok perfect", "✅" to "yes done ok", "❌" to "no wrong", "🙏" to "thanks please pray",
        "🎉" to "party congrats celebrate", "🥳" to "party celebrate birthday",
        "😎" to "cool", "😮" to "wow surprised", "😲" to "wow shocked", "🤯" to "wow mind blown",
        "😢" to "sad", "😭" to "sad cry", "😞" to "sad", "😡" to "angry mad", "😠" to "angry mad",
        "🤬" to "angry swear", "🔥" to "lit hot", "💯" to "hundred perfect", "👀" to "look eyes",
        "🤔" to "think hmm", "🫡" to "salute respect", "🤝" to "deal agree handshake",
        "👋" to "hi hello bye wave", "💀" to "dead lol",
    )

    fun of(emoji: String, locale: Locale): String {
        val codePoints = emoji.codePoints().toArray()
        val words = StringBuilder()
        if (codePoints.size == 2 && codePoints.all { it in REGIONAL_INDICATORS }) {
            val country = String(CharArray(2) { 'A' + (codePoints[it] - REGIONAL_INDICATORS.first) })
            val region = Locale.Builder().setRegion(country).build()
            words.append("flag ").append(country).append(' ')
                .append(region.getDisplayCountry(Locale.ENGLISH)).append(' ')
                .append(region.getDisplayCountry(locale))
        } else {
            for (codePoint in codePoints) {
                if (codePoint == ZERO_WIDTH_JOINER || codePoint == VARIATION_SELECTOR_16 ||
                    codePoint in SKIN_TONES || codePoint in TAGS
                ) continue
                val name = Character.getName(codePoint) ?: continue
                words.append(name).append(' ')
            }
        }
        EVERYDAY_WORDS[emoji]?.let { words.append(' ').append(it) }
        return words.toString()
            .lowercase(locale)
            .replace(NOT_A_WORD, " ")
            .trim()
            .replace(SPACES, " ")
    }

    private val NOT_A_WORD = Regex("[^\\p{L}\\p{N}+\\-]+")
    private val SPACES = Regex(" +")
}
