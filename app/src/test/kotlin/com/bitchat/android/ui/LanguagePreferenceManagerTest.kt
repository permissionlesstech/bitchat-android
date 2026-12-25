package com.bitchat.android.ui

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.util.Xml
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LanguagePreferenceManagerTest {
    private val languages =
        LanguagePreferenceManager.supportedLanguages(ShippedLocales(RuntimeEnvironment.getApplication()))

    @Test
    fun `English can be picked`() {
        assertEquals("English", languages.single { it.languageTag == "en" }.endonym)
    }

    @Test
    fun `each language is offered once`() {
        val tags = languages.map { it.languageTag }
        assertEquals(tags.distinct(), tags)
    }
}

/** Unit tests are built without the app's resources, so the locale list is read from its file. */
private class ShippedLocales(base: Context) : ContextWrapper(base) {
    @Suppress("DEPRECATION")
    private val shipped = object : Resources(
        base.assets, base.resources.displayMetrics, base.resources.configuration
    ) {
        override fun getXml(id: Int): XmlResourceParser {
            val parser = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                setInput(File("src/main/res/xml/locales_config.xml").reader())
            }
            return object : XmlResourceParser, XmlPullParser by parser {
                override fun close() = Unit
                override fun getAttributeNameResource(index: Int) = 0
                override fun getAttributeListValue(
                    namespace: String?, attribute: String?, options: Array<out String>?, defaultValue: Int
                ) = defaultValue
                override fun getAttributeBooleanValue(namespace: String?, attribute: String?, defaultValue: Boolean) = defaultValue
                override fun getAttributeResourceValue(namespace: String?, attribute: String?, defaultValue: Int) = defaultValue
                override fun getAttributeIntValue(namespace: String?, attribute: String?, defaultValue: Int) = defaultValue
                override fun getAttributeUnsignedIntValue(namespace: String?, attribute: String?, defaultValue: Int) = defaultValue
                override fun getAttributeFloatValue(namespace: String?, attribute: String?, defaultValue: Float) = defaultValue
                override fun getAttributeListValue(
                    index: Int, options: Array<out String>?, defaultValue: Int
                ) = defaultValue
                override fun getAttributeBooleanValue(index: Int, defaultValue: Boolean) = defaultValue
                override fun getAttributeResourceValue(index: Int, defaultValue: Int) = defaultValue
                override fun getAttributeIntValue(index: Int, defaultValue: Int) = defaultValue
                override fun getAttributeUnsignedIntValue(index: Int, defaultValue: Int) = defaultValue
                override fun getAttributeFloatValue(index: Int, defaultValue: Float) = defaultValue
                override fun getIdAttribute(): String? = null
                override fun getClassAttribute(): String? = null
                override fun getIdAttributeResourceValue(defaultValue: Int) = defaultValue
                override fun getStyleAttribute() = 0
            }
        }
    }

    override fun getResources(): Resources = shipped
}
