package com.bitchat.android.panic

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PanicOutcomeTest {
    private val file = File(Files.createTempDirectory("panic-outcome").toFile().apply { deleteOnExit() }, PanicOutcome.NAME)
    private val outcome = PanicOutcome(file)

    @Test
    fun withNothingRecordedThereIsNothingToSay() {
        assertNull(outcome.take())
        assertFalse(file.exists())
    }

    @Test
    fun aRecordedOutcomeIsToldOnce() {
        outcome.record(confirmed = true)

        assertEquals(true, outcome.take())
        assertNull(outcome.take())
        assertFalse(file.exists())
    }

    @Test
    fun anUnconfirmedOutcomeIsToldAsSuch() {
        outcome.record(confirmed = false)

        assertEquals(false, outcome.take())
    }

    @Test
    fun onceMarkedUnconfirmedALaterConfirmationDoesNotCount() {
        outcome.markUnconfirmed()

        outcome.record(confirmed = true)

        assertEquals(false, outcome.take())
    }

    @Test
    fun anotherInstanceOnTheSameFileReadsIt() {
        outcome.record(confirmed = true)

        assertEquals("as the next process does", true, PanicOutcome(file).take())
    }

    @Test
    fun aFileThatHoldsAnythingElseIsNotAConfirmation() {
        file.writeBytes(byteArrayOf(7))
        assertEquals(false, outcome.take())

        file.writeBytes(ByteArray(0))
        assertEquals(false, outcome.take())
    }

    @Test
    fun itHoldsOneByte() {
        outcome.record(confirmed = true)

        assertEquals(1L, file.length())
    }
}
