package com.bitchat.android.panic

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanicClearTest {

    @Test
    fun `execute releases relays BEFORE blankFrame, keeps PanicMarker pending for StartupWipe pass 2, and restarts`() = runTest {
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
            clearSessionScope = { events += "clearSessionScope" },
            stopTransports = { events += "stopTransports" },
            runSandboxWipe = { events += "runSandboxWipe"; WipeResult(confirmed = true) },
            cleanups = setOf(PanicCleanup { events += "cleanup"; true }),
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
                "clearSessionScope",
                "stopTransports",
                "runSandboxWipe",
                "cleanup",
                "restart"
            ),
            events
        )
        assertNull(
            "COMPLETE must be recorded only by StartupWipe pass 2 in the clean restarted process",
            recordedOutcome
        )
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
            recordOutcome = { recordedOutcome = it },
            restarter = ProcessRestarter { restarted = true },
            ioDispatcher = Dispatchers.Unconfined
        )

        panicClear.execute()

        assertEquals(PanicOutcome.INCOMPLETE, recordedOutcome)
        assertTrue(restarted)
    }

    @Test
    fun `unconfirmed sandbox wipe records INCOMPLETE and still restarts`() = runTest {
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
            recordOutcome = { recordedOutcome = it },
            restarter = ProcessRestarter { restarted = true },
            ioDispatcher = Dispatchers.Unconfined
        )

        panicClear.execute()

        assertEquals(PanicOutcome.INCOMPLETE, recordedOutcome)
        assertTrue(restarted)
    }

    @Test
    fun `cancelling caller coroutine cannot abort an in-flight panic wipe`() = runTest {
        val enteredBlankFrame = CompletableDeferred<Unit>()
        val allowContinue = CompletableDeferred<Unit>()
        var wiped = false
        var restarted = false

        val panicClear = PanicClear(
            markPending = { true },
            markSavedScreensStale = {},
            disableLocationAndConsent = {},
            releaseRelays = {},
            stopAdmissionAndClearMemory = {},
            clearVisibleState = {},
            blankFrame = {
                enteredBlankFrame.complete(Unit)
                allowContinue.await()
            },
            stopTransports = {},
            runSandboxWipe = {
                wiped = true
                WipeResult(confirmed = true)
            },
            cleanups = setOf(PanicCleanup { true }),
            recordOutcome = {},
            restarter = ProcessRestarter { restarted = true },
            ioDispatcher = Dispatchers.Unconfined
        )

        val callerJob = launch { panicClear.execute() }
        enteredBlankFrame.await()
        callerJob.cancel()
        allowContinue.complete(Unit)
        callerJob.join()

        assertTrue("SandboxWipe must finish even when caller scope is cancelled", wiped)
        assertTrue("ProcessRestarter must run even when caller scope is cancelled", restarted)
    }

    @Test
    fun `initial markPending failure is retried after SandboxWipe frees space and records INCOMPLETE if still failing`() =
        runTest {
            var attempts = 0
            var recordedOutcome: PanicOutcome? = null

            val panicClear = PanicClear(
                markPending = {
                    attempts++
                    false
                },
                markSavedScreensStale = {},
                disableLocationAndConsent = {},
                releaseRelays = {},
                stopAdmissionAndClearMemory = {},
                clearVisibleState = {},
                blankFrame = {},
                stopTransports = {},
                runSandboxWipe = { WipeResult(confirmed = true) },
                cleanups = setOf(PanicCleanup { true }),
                recordOutcome = { recordedOutcome = it },
                restarter = ProcessRestarter {},
                ioDispatcher = Dispatchers.Unconfined
            )

            panicClear.execute()

            assertEquals("markPending must retry after SandboxWipe frees disk space", 2, attempts)
            assertEquals(PanicOutcome.INCOMPLETE, recordedOutcome)
        }
}
