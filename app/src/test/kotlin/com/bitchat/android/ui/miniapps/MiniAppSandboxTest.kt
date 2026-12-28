package com.bitchat.android.ui.miniapps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniAppSandboxTest {
    private val policy = MiniAppSandbox.HEADERS.getValue("Content-Security-Policy").split("; ")
        .associate { it.substringBefore(' ') to it.substringAfter(' ', "") }

    @Test
    fun `only the page itself is served, and only as the page`() {
        assertTrue(MiniAppSandbox.isPage(MiniAppSandbox.PAGE_URL, isForMainFrame = true))
        assertFalse(MiniAppSandbox.isPage(MiniAppSandbox.PAGE_URL, isForMainFrame = false))
        listOf("https://app.bitchat.invalid/other", "https://app.bitchat.invalid/?q", "https://example.com/", "about:blank")
            .forEach { assertFalse(it, MiniAppSandbox.isPage(it, isForMainFrame = true)) }
    }

    @Test
    fun `a page may load nothing from any address`() {
        assertEquals("'none'", policy["default-src"])
        listOf("connect-src", "frame-src", "worker-src", "object-src", "form-action", "base-uri")
            .forEach { assertEquals(it, "'none'", policy[it]) }
        assertEquals("allow-scripts", policy["sandbox"])
        val sources = policy.filterKeys { it.endsWith("-src") }.values.flatMap { it.split(' ') }.toSet()
        assertEquals(
            setOf("'none'", "'unsafe-inline'", "'unsafe-eval'", "'wasm-unsafe-eval'", "data:", "blob:"), sources
        )
    }
}
