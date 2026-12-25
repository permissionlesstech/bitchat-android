package com.bitchat.android.language

import android.content.res.Resources
import android.icu.text.PluralRules
import com.bitchat.android.R
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * The app's own application class as far as language goes, with the shipped texts in it: unit tests
 * run without the app's resources, so they are read from the source files.
 */
class ShippedStringsApplication : LocalizedApplication() {
    override fun getResources(): Resources = ShippedResources(super.getResources())
}

@Suppress("DEPRECATION")
private class ShippedResources(base: Resources) :
    Resources(base.assets, base.displayMetrics, base.configuration) {
    private val locale: Locale = base.configuration.locales[0]

    override fun getText(id: Int): CharSequence =
        ShippedStrings.text(locale, id) ?: super.getText(id)

    override fun getQuantityText(id: Int, quantity: Int): CharSequence =
        ShippedStrings.plural(locale, id, quantity) ?: super.getQuantityText(id, quantity)
}

/** What the source files say for [Locale]s the app has a plain `values-xx` folder for. */
object ShippedStrings {
    private val stringNames = R.string::class.java.fields.associate { it.getInt(null) to it.name }
    private val pluralNames = R.plurals::class.java.fields.associate { it.getInt(null) to it.name }
    private val files = mutableMapOf<String, Map<String, Element>>()

    /** In English where there is no translation, as for the name of the app. */
    fun text(locale: Locale, id: Int): String? = stringNames[id]?.let { name ->
        (elements(locale)["string/$name"] ?: elements(Locale.ENGLISH)["string/$name"])?.text()
    }

    fun plural(locale: Locale, id: Int, quantity: Int): String? {
        val items = pluralNames[id]?.let { elements(locale)["plurals/$it"] }
            ?.getElementsByTagName("item") ?: return null
        val byQuantity = (0 until items.length).map { items.item(it) as Element }
            .associateBy { it.getAttribute("quantity") }
        val quantityName = PluralRules.forLocale(locale).select(quantity.toDouble())
        return (byQuantity[quantityName] ?: byQuantity.getValue("other")).text()
    }

    private fun elements(locale: Locale): Map<String, Element> = files.getOrPut(locale.language) {
        val folder = if (locale.language == "en") "values" else "values-${locale.language}"
        val file = listOf("src/main/res/$folder/strings.xml", "app/src/main/res/$folder/strings.xml")
            .map(::File)
            .first(File::isFile)
        val children = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            .documentElement.childNodes
        (0 until children.length).mapNotNull { children.item(it) as? Element }
            .associateBy { "${it.tagName}/${it.getAttribute("name")}" }
    }

    private fun Element.text() = textContent.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")
}
