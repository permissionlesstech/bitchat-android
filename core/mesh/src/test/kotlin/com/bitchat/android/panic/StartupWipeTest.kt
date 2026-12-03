package com.bitchat.android.panic

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class StartupWipeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val marker = PanicMarker(context)

    private fun seed(relative: String): File =
        File(context.dataDir, relative).apply {
            parentFile!!.mkdirs()
            writeText("x")
        }

    private object NoAliases : KeyAliases {
        override fun aliases(): List<String> = emptyList()
        override fun delete(alias: String) = Unit
    }

    private val confirmed = WipeResult(leftovers = emptyList(), aliasesLeft = 0)
    private val unconfirmed = WipeResult(leftovers = listOf("files/x"), aliasesLeft = 0)

    @Test
    fun noMarkerTouchesNothing() {
        context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
            .edit().putString("nickname", "anon1234").commit()
        val file = seed("files/synthetic_leftover")
        var runs = 0

        val outcome = StartupWipe.finishPendingWipe(context, { runs++; confirmed }, marker)

        assertTrue(outcome.markerClear)
        assertFalse(outcome.foundPending)
        assertEquals(0, runs)
        assertTrue(file.exists())
        assertEquals(
            "anon1234",
            context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE).getString("nickname", null),
        )
    }

    @Test
    fun aPendingMarkerWipesThenClears() {
        marker.set()
        val file = seed("files/synthetic_leftover")

        val outcome = StartupWipe.finishPendingWipe(
            context,
            wipe = { SandboxWipe(context, keyStore = NoAliases).run() },
            marker = marker,
        )

        assertTrue(outcome.markerClear)
        assertTrue(outcome.foundPending)
        assertFalse(file.exists())
        assertFalse(marker.pending)
    }

    @Test
    fun aWipeThatNeverConfirmsLeavesTheMarker() {
        marker.set()
        var runs = 0

        val outcome = StartupWipe.finishPendingWipe(context, { runs++; unconfirmed }, marker)

        assertFalse(outcome.markerClear)
        assertTrue(outcome.foundPending)
        assertEquals(2, runs)
        assertTrue(marker.pending)
    }

    @Test
    fun aSecondAttemptThatConfirmsClearsTheMarker() {
        marker.set()
        var runs = 0

        val outcome = StartupWipe.finishPendingWipe(context, { if (runs++ == 0) unconfirmed else confirmed }, marker)

        assertTrue(outcome.markerClear)
        assertEquals(2, runs)
        assertFalse(marker.pending)
    }

    @Test
    fun aWipeThatThrowsLeavesTheMarkerAndDoesNotCrash() {
        marker.set()

        val outcome = StartupWipe.finishPendingWipe(context, { error("boom") }, marker)

        assertFalse(outcome.markerClear)
        assertTrue(outcome.foundPending)
        assertTrue(marker.pending)
    }

    private val outcome = PanicOutcome(context)
    private val wiped = StartupWipe.Outcome(foundPending = true, markerClear = true)
    private val notWiped = StartupWipe.Outcome(foundPending = true, markerClear = false)

    private fun cleanup(name: String, ran: MutableList<String> = mutableListOf(), run: () -> Boolean) = object : PanicCleanup {
        override val name = name
        override fun run(): Boolean {
            ran += name
            return run()
        }
    }

    @Test
    fun replayingTheCleanupsRunsEveryOneAndSurvivesFailures() {
        val ran = mutableListOf<String>()

        StartupWipe.replayCleanups(
            listOf(
                cleanup("throws", ran) { error("synthetic") },
                cleanup("fails", ran) { false },
                cleanup("works", ran) { true },
            ),
            wiped,
            outcome,
        )

        assertEquals(listOf("throws", "fails", "works"), ran)
    }

    @Test
    fun aConfirmedWipeWithEveryCleanupUndoneIsRecordedAsConfirmed() {
        StartupWipe.replayCleanups(listOf(cleanup("works") { true }), wiped, outcome)

        assertEquals(true, outcome.take())
    }

    @Test
    fun aCleanupThatFailsOrThrowsAtLaunchIsNotAConfirmation() {
        StartupWipe.replayCleanups(listOf(cleanup("works") { true }, cleanup("fails") { false }), wiped, outcome)
        assertEquals(false, outcome.take())

        StartupWipe.replayCleanups(listOf(cleanup("throws") { error("synthetic") }), wiped, outcome)
        assertEquals(false, outcome.take())
    }

    @Test
    fun whatThePanicCouldNotConfirmIsNotOverwrittenByAConfirmedLaunch() {
        outcome.markUnconfirmed()

        StartupWipe.replayCleanups(listOf(cleanup("works") { true }), wiped, outcome)

        assertEquals(false, outcome.take())
    }

    @Test
    fun aWipeThatCannotConfirmRecordsNoOutcomeYet() {
        val ran = mutableListOf<String>()

        StartupWipe.replayCleanups(listOf(cleanup("works", ran) { true }), notWiped, outcome)

        assertEquals("the cleanups still run", listOf("works"), ran)
        assertNull(outcome.take())
    }

    @Test
    fun aPendingMarkerAtLaunchEndsInAClearMarkerAndAConfirmedOutcome() {
        marker.set()
        seed("files/synthetic_leftover")
        var runs = 0

        val launch = StartupWipe.finishPendingWipe(context, { runs++; confirmed }, marker)
        StartupWipe.replayCleanups(listOf(cleanup("works") { true }), launch, outcome)

        assertEquals(1, runs)
        assertFalse(marker.pending)
        assertEquals(true, outcome.take())
        assertNull("told once", outcome.take())
    }

    @Test
    fun theWipeKeepsTheOutcome() {
        outcome.record(confirmed = true)

        SandboxWipe(context, keyStore = NoAliases).run()

        assertEquals(true, outcome.take())
    }

    @Test
    fun aRecoveredWipeMarksSavedScreensStaleUntilAnActivityTakesIt() {
        marker.set()

        StartupWipe.finishPendingWipe(context, { confirmed }, marker)

        // Still marked in a later process: the recovering one may die before any Activity opens.
        assertTrue(StartupWipe.takeStaleSavedScreens(context))
        assertFalse(StartupWipe.takeStaleSavedScreens(context))
    }

    @Test
    fun aWipeThatCannotConfirmStillMarksSavedScreensStale() {
        marker.set()

        StartupWipe.finishPendingWipe(context, { unconfirmed }, marker)

        assertTrue(StartupWipe.takeStaleSavedScreens(context))
    }

    @Test
    fun noPendingWipeLeavesSavedScreensAlone() {
        StartupWipe.finishPendingWipe(context, { confirmed }, marker)

        assertFalse(StartupWipe.takeStaleSavedScreens(context))
    }

    @Test
    fun theWipeKeepsTheStaleScreensMark() {
        marker.set()
        StartupWipe.finishPendingWipe(context, { confirmed }, marker)

        SandboxWipe(context, keyStore = NoAliases).run()

        assertTrue(StartupWipe.takeStaleSavedScreens(context))
    }
}
