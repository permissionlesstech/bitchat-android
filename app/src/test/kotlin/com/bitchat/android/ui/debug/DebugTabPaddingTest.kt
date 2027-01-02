package com.bitchat.android.ui.debug

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class DebugTabPaddingTest {
    @Test
    fun `the navigation bar is added once under a debug list`() {
        assertEquals(80.dp, debugListBottomPadding(48.dp))
    }

    @Test
    fun `a device without a navigation bar keeps the plain gap`() {
        assertEquals(32.dp, debugListBottomPadding(0.dp))
    }
}
