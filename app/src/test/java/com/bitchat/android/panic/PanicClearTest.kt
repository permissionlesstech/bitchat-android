package com.bitchat.android.panic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanicClearTest {

    @Test
    fun `execute releases relays BEFORE blankFrame, wipes sandbox, runs cleanups, and restarts`() = runTest {
        val events = mutableListOf<String>()
        var recordedOutcome: PanicOutcome? = null
        var restartOnlyIfInFront: Boolean? = null

        val panicClear = PanicClear(
            markPending = { events += "markPending"; true },
            markSavedScreensStale = { events += "markSavedScreensStale" },
            disableLocationAndConsent = { events += "disableLocationAndConsent" },
            releaseRelays = { events += "releaseRelays" },
            stopAdmissionAndClearMemory = { events += "stopAdmissionAndClearMemory" },
            clearVisibleState = { events += "clearVisibleState" },
            blankFrame = { events += "blankFrame" },
            stopTransports = { events += "stopTransports" },
            runSandboxWipe = { events += "runSandboxWipe"; WipeResult(confirmed = true) },
            cleanups = setOf(PanicCleanup { events += "cleanup"; true }),
            clearPendingMarker = { events += "clearPendingMarker"; true },
            recordOutcome = { recordedOutcome = it; events += "recordOutcome:${it.name.lowercase()}" },
            restarter = ProcessRestarter { onlyInFront ->
                restartOnlyIfInFront = onlyInFront
                events += "restart"
            },
            ioDispatcher = Dispatchers.Unconfined
        )

        panicClear.execute()

        assertTrue(
            "Relays must be released BEFORE blankFrame so late Nostr events cannot repaint during blanking",
            events.indexOf("releaseRelays") < events.indexOf("blankFrame")
        )
        assertEquals(
            listOf(
                "markPending",
                "markSavedScreensStale",
                "disableLocationAndConsent",
                "releaseRelays",
                "stopAdmissionAndClearMemory",
                "clearVisibleState",
                "blankFrame",
                "stopTransports",
                "runSandboxWipe",
                "cleanup",
                "clearPendingMarker",
                "recordOutcome:complete",
                "restart"
            ),
            events
        )
        assertEquals(PanicOutcome.COMPLETE, recordedOutcome)
        assertEquals(true, restartOnlyIfInFront)
    }

    @Test
    fun `failing system cleanup records INCOMPLETE and still restarts`() = runTest {
        var recordedOutcome: PanicOutcome? = null
        var restarted = false

        val panicClear = PanicClear(
            markPending = { true },
            markSavedScreensStale = {},
            disableLocationAndConsent = {},
            releaseRelays = {},
            stopAdmissionAndClearMemory = {},
            clearVisibleState = {},
            blankFrame = {},
            stopTransports = {},
            runSandboxWipe = { WipeResult(confirmed = true) },
            cleanups = setOf(PanicCleanup { false }),
            clearPendingMarker = { true },
            recordOutcome = { recordedOutcome = it },
            restarter = ProcessRestarter { restarted = true },
            ioDispatcher = Dispatchers.Unconfined
        )

        panicClear.execute()

        assertEquals(PanicOutcome.INCOMPLETE, recordedOutcome)
        assertTrue(restarted)
    }

    @Test
    fun `unconfirmed sandbox wipe keeps PanicMarker pending, records INCOMPLETE, and still restarts`() = runTest {
        var markerCleared = false
        var recordedOutcome: PanicOutcome? = null
        var restarted = false

        val panicClear = PanicClear(
            markPending = { true },
            markSavedScreensStale = {},
            disableLocationAndConsent = {},
            releaseRelays = {},
            stopAdmissionAndClearMemory = {},
            clearVisibleState = {},
            blankFrame = {},
            stopTransports = {},
            runSandboxWipe = { WipeResult(confirmed = false, leftoverPaths = listOf("leftover")) },
            cleanups = setOf(PanicCleanup { true }),
            clearPendingMarker = { markerCleared = true; true },
            recordOutcome = { recordedOutcome = it },
            restarter = ProcessRestarter { restarted = true },
            ioDispatcher = Dispatchers.Unconfined
        )

        panicClear.execute()

        assertEquals(false, markerCleared)
        assertEquals(PanicOutcome.INCOMPLETE, recordedOutcome)
        assertTrue(restarted)
    }
}
