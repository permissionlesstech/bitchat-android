package com.bitchat.android.ui.reactions

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReactionSendPacerTest {
    private val sent = mutableListOf<Pair<String, Long>>()

    private fun TestScope.pacer() =
        ReactionSendPacer(backgroundScope, intervalMs = 1_000L) { testScheduler.currentTime }

    private fun TestScope.submit(pacer: ReactionSendPacer, payload: String) =
        pacer.submit(payload) { sent += payload to testScheduler.currentTime }

    @Test
    fun `a first reaction goes out at once`() = runTest {
        val pacer = pacer()
        submit(pacer, "add")

        assertEquals(listOf("add" to 0L), sent)
    }

    @Test
    fun `a quick repeat is delayed, never dropped`() = runTest {
        val pacer = pacer()
        submit(pacer, "same")
        advanceTimeBy(300)
        submit(pacer, "same")
        submit(pacer, "same")
        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(listOf("same" to 0L, "same" to 1_000L, "same" to 2_000L), sent)
    }

    @Test
    fun `different reactions do not wait for each other`() = runTest {
        val pacer = pacer()
        submit(pacer, "thumbs")
        submit(pacer, "heart")

        assertEquals(listOf("thumbs" to 0L, "heart" to 0L), sent)
    }

    @Test
    fun `a repeat after the interval goes out at once`() = runTest {
        val pacer = pacer()
        submit(pacer, "same")
        advanceTimeBy(1_000)
        submit(pacer, "same")

        assertEquals(listOf("same" to 0L, "same" to 1_000L), sent)
    }
}
