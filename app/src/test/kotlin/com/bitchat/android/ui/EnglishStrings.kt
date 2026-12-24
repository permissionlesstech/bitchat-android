package com.bitchat.android.ui

import android.app.Application
import android.content.res.Resources
import com.bitchat.android.R
import com.bitchat.android.language.AppStrings
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The app's English texts, read from the source file: unit tests run without the app's resources. */
object EnglishStrings : AppStrings {
    private val names: Map<Int, String> =
        R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private val texts: Map<String, String> = run {
        val file = listOf("src/main/res/values/strings.xml", "app/src/main/res/values/strings.xml")
            .map(::File)
            .first(File::isFile)
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            .getElementsByTagName("string")
        (0 until nodes.length).associate { index ->
            val node = nodes.item(index)
            node.attributes.getNamedItem("name").nodeValue to
                node.textContent.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")
        }
    }

    fun find(id: Int): String? = names[id]?.let(texts::get)

    override fun get(id: Int, vararg arguments: Any): String =
        checkNotNull(find(id)).let { if (arguments.isEmpty()) it else it.format(*arguments) }
}

/** [base] with the English texts in it. */
@Suppress("DEPRECATION")
class EnglishResources(base: Resources) :
    Resources(base.assets, base.displayMetrics, base.configuration) {
    override fun getText(id: Int): CharSequence = EnglishStrings.find(id) ?: super.getText(id)
    override fun getString(id: Int): String = getText(id).toString()
    override fun getString(id: Int, vararg formatArgs: Any?): String = getString(id).format(*formatArgs)
}

/** An app whose texts are the English ones, for tests that go through the whole app. */
class EnglishApplication : Application() {
    private val english by lazy { EnglishResources(super.getResources()) }

    override fun getResources(): Resources = english
}
