package com.bitchat.android.core.ui.component.paper

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperIconsTest {

    /** Glyphs are parsed on first use, so a malformed outline would otherwise only fail on screen. */
    private val glyphs: List<ImageVector> = PaperIcons::class.java.methods
        .filter { it.returnType == ImageVector::class.java && it.parameterCount == 0 }
        .map { it.invoke(PaperIcons) as ImageVector }

    @Test
    fun `every glyph is an open outline at the family weight`() {
        assertTrue(glyphs.size > 50)
        glyphs.forEach { glyph ->
            val paths = glyph.root.paths()
            assertTrue(glyph.name, paths.isNotEmpty())
            paths.forEach { path ->
                assertTrue(glyph.name, path.pathData.isNotEmpty())
                assertNull(glyph.name, path.fill)
                assertEquals(glyph.name, 1.5f, path.strokeLineWidth, 0f)
            }
        }
    }

    @Test
    fun `scaling the stroke keeps the outline`() {
        glyphs.forEach { glyph ->
            val original = glyph.root.paths()
            val scaled = glyph.withStrokeScale(0.5f)
            assertEquals(glyph.name, original.map { it.pathData }, scaled.root.paths().map { it.pathData })
            assertTrue(glyph.name, scaled.root.paths().all { it.strokeLineWidth == 0.75f })
            assertEquals(glyph.name, glyph.autoMirror, scaled.autoMirror)
        }
    }

    private fun VectorGroup.paths(): List<VectorPath> = flatMap { node ->
        when (node) {
            is VectorGroup -> node.paths()
            is VectorPath -> listOf(node)
        }
    }
}
