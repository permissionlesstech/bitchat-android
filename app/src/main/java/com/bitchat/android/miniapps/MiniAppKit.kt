package com.bitchat.android.miniapps

import java.lang.ref.SoftReference

/** Where an app that comes with BitChat stands in the library. The first ones are shown first. */
enum class MiniAppShelf(val files: List<String>) {
    FOR_TWO(
        listOf(
            "chess", "four-in-a-row", "sea-battle", "ping-pong", "checkers", "backgammon", "curling", "reversi",
            "potato-cannons", "rock-paper-scissors", "mancala", "garden-maze", "go", "mill", "honeycomb",
            "five-in-a-row", "nine-boards", "dots-and-boxes", "code-breaker", "melting-snowman"
        )
    ),
    FOR_GROUPS(
        listOf(
            "draw-and-guess", "hungry-frog", "five-dice", "duck-race", "liars-dice", "strange-creatures", "pairs",
            "two-truths", "whisper-sketch", "odd-one-out"
        )
    ),
    USEFUL(
        listOf(
            "vote", "split-the-bill", "find-a-date", "who-is-coming", "shared-list", "who-brings-what", "whose-turn",
            "group-order", "teams", "scorekeeper", "idea-board", "secret-draw", "countdown", "speaking-turns", "wheel"
        )
    ),
    TOGETHER(
        listOf(
            "doodle-wall", "our-pet", "aquarium", "beat-box", "night-sky", "pixel-patch", "one-line-each", "harp",
            "mood-garden", "time-capsule", "zen-garden", "breathe", "bubble-wrap"
        )
    ),
    ALONE(
        listOf(
            "2048", "mini-golf", "falling-blocks", "solitaire", "sudoku-together", "snake", "cake-tower",
            "garden-pipes", "mole-hills", "paint-spill", "echo", "night-lights", "slide-puzzle"
        )
    )
}

/**
 * Puts together the apps that come with BitChat. Each is one small file that names its place for the kit:
 * the look, sounds and turns that all of them share, and those of the texts in `texts.tsv` that it uses,
 * in every language. What comes out is one file like any other app, so it can be shared as it is.
 * How to write one is in `docs/MINI_APPS_KIT.md`.
 */
internal class MiniAppKit(private val read: (file: String) -> ByteArray?) {
    class Composed(
        val content: ByteArray,
        /** By language, as in `texts.tsv`. */
        val names: Map<String, String>,
        val descriptions: Map<String, String>
    )

    private class Parts(
        val style: String,
        val script: String,
        val used: Set<String>,
        val languages: List<String>,
        /** Each text in every language, by the English one. */
        val texts: Map<String, List<String>>
    )

    @Volatile
    private var loaded = SoftReference<Parts>(null)

    fun compose(name: String): Composed? {
        val page = text("$name.html") ?: return null
        val parts = parts() ?: return null
        val description = DESCRIPTION.find(page)?.groupValues?.get(1).orEmpty()
        val used = (listOf(description).filter(String::isNotEmpty) + parts.used + textsIn(page)).distinct()
        val table = parts.languages.withIndex().joinToString(",", "{", "}") { (at, language) ->
            quoted(language) + ":" + quoted(used.joinToString("|") { parts.texts[it]?.get(at) ?: it })
        }
        val head = """<meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">""" +
            "<style>${parts.style}</style><script>${parts.script.replace(TABLE_PLACE, table)}</script>"
        fun byLanguage(text: String) = parts.texts[text]?.let { parts.languages.zip(it).toMap() }.orEmpty()
        return Composed(
            content = page.replace(KIT_PLACE, head).toByteArray(),
            names = byLanguage(TITLE.find(page)?.groupValues?.get(1).orEmpty()),
            descriptions = byLanguage(description)
        )
    }

    private fun parts(): Parts? {
        loaded.get()?.let { return it }
        val style = text("kit.css") ?: return null
        val script = text("kit.js") ?: return null
        val rows = text("texts.tsv")?.lineSequence()?.filter(String::isNotBlank)?.map { it.split('\t') }?.toList() ?: return null
        return Parts(style, script, textsIn(script), rows.first(), rows.drop(1).associateBy { it.first() })
            .also { loaded = SoftReference(it) }
    }

    private fun text(file: String): String? = read(file)?.decodeToString()

    companion object {
        private const val KIT_PLACE = "<!--kit-->"
        private const val TABLE_PLACE = "/*texts*/{ en: '' }"
        private val TITLE = Regex("<title>([^<]*)</title>")
        private val DESCRIPTION = Regex("""<meta name="description" content="([^"]*)">""")
        private val CALL = Regex("""\bt\((?:'([^'\n]+)'|"([^"\n]+)")""")
        private val LABEL = Regex("""data-t="([^"]+)"""")
        private val LISTED = Regex("// texts: (.*)")

        /** The texts that [code] shows: in `t('…')`, in `data-t="…"`, or listed in a comment. */
        fun textsIn(code: String): Set<String> = buildSet {
            CALL.findAll(code).forEach { add(it.groupValues[1] + it.groupValues[2]) }
            LABEL.findAll(code).forEach { add(it.groupValues[1]) }
            LISTED.findAll(code).forEach { list -> list.groupValues[1].split(" | ").forEach { add(it.trim()) } }
        }

        /** A string for a script inside a page. */
        private fun quoted(text: String) =
            "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("<", "\\u003c") + "\""

        /** Which of [languages] someone reads who has set [tag], such as `pt-BR`. The kit does the same. */
        fun languageFor(tag: String, languages: Set<String>): String {
            val parts = tag.split('-')
            if (parts[0] == "zh") return if (parts.drop(1).any { it in TRADITIONAL }) "zh-TW" else "zh"
            return listOf("${parts[0]}-${parts.last()}", parts[0]).firstOrNull { it in languages } ?: "en"
        }

        private val TRADITIONAL = setOf("Hant", "TW", "HK", "MO")
    }
}
