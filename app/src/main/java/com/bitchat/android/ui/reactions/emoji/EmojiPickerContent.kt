package com.bitchat.android.ui.reactions.emoji

import androidx.compose.foundation.lazy.grid.LazyGridState

/** What is under the search field: every emoji, or what a search found. */
internal class PickerPage(
    val content: PickerContent,
    val isSearch: Boolean,
    val query: String,
    val gridState: LazyGridState,
)

/** A grid row: a section label or one emoji. */
internal sealed interface PickerItem {
    val key: String

    data class Label(val category: EmojiCategory?, val count: Int) : PickerItem {
        override val key = "label:${category ?: "results"}"
    }

    data class Cell(val choice: EmojiChoice, val shown: String, val category: EmojiCategory?) : PickerItem {
        override val key = "${category ?: "results"}:$shown"
    }
}

/** What the grid shows, and where each section starts in it. */
internal class PickerContent(
    val items: List<PickerItem>,
    val categories: List<EmojiCategory>,
    val sectionStarts: IntArray,
) {
    /** The section [index] belongs to. */
    fun sectionAt(index: Int): Int {
        var section = 0
        while (section + 1 < sectionStarts.size && sectionStarts[section + 1] <= index) section++
        return section
    }

    companion object {
        /** Recently used first, then every category. */
        fun browse(
            catalog: EmojiCatalog,
            recent: List<String>,
            preferredForm: (EmojiChoice) -> String,
        ): PickerContent {
            val items = ArrayList<PickerItem>()
            val categories = ArrayList<EmojiCategory>()
            val starts = ArrayList<Int>()
            fun section(category: EmojiCategory, cells: List<PickerItem.Cell>) {
                if (cells.isEmpty()) return
                categories += category
                starts += items.size
                items += PickerItem.Label(category, cells.size)
                items += cells
            }
            section(
                EmojiCategory.RECENT,
                recent.mapNotNull { emoji ->
                    catalog.choiceFor(emoji)?.let { PickerItem.Cell(it, emoji, EmojiCategory.RECENT) }
                }.distinctBy { it.shown },
            )
            for (catalogSection in catalog.sections) {
                section(
                    catalogSection.category,
                    catalogSection.choices
                        .map { PickerItem.Cell(it, preferredForm(it), catalogSection.category) }
                        .distinctBy { it.shown },
                )
            }
            return PickerContent(items, categories, starts.toIntArray())
        }

        fun results(choices: List<EmojiChoice>, preferredForm: (EmojiChoice) -> String): PickerContent {
            val cells = choices.map { PickerItem.Cell(it, preferredForm(it), null) }.distinctBy { it.shown }
            val items = if (cells.isEmpty()) emptyList() else listOf(PickerItem.Label(null, cells.size)) + cells
            return PickerContent(items, emptyList(), IntArray(0))
        }
    }
}
