package com.bitchat.android.onboarding

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AccessPromptsTest {
    private val dispatcher = StandardTestDispatcher()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val readiness = FakeReadinessSource()
    private val peers = MutableStateFlow(emptyList<String>())
    private val visits = MutableSharedFlow<Unit>()
    private var now = 1_000_000L
    private val history = PromptHistory(app) { now }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(): AccessPromptsViewModel {
        val gate = testGate(readiness, backgroundScope)
        gate.startIfNeeded()
        return AccessPromptsViewModel(gate, readiness, history, peers, visits)
            .also { runCurrent() }
    }

    private val AccessPromptsViewModel.moments get() = state.value.notificationMoments

    private suspend fun TestScope.nextVisit() {
        visits.emit(Unit)
        runCurrent()
    }

    @Test
    fun `a nearby request from the welcome is made once`() = runTest(dispatcher) {
        val viewModel = viewModel()
        assertFalse(viewModel.takeNearbyRequest())

        viewModel.requestNearby()
        assertTrue(viewModel.nearbyRequested.value)
        assertTrue(viewModel.takeNearbyRequest())
        assertFalse(viewModel.takeNearbyRequest())
        assertFalse(viewModel.nearbyRequested.value)
    }

    @Test
    fun `background activity is offered only after someone has been in range`() = runTest(dispatcher) {
        readiness.notificationsMissing = false
        val viewModel = viewModel()
        assertFalse(viewModel.state.value.askBackgroundActivity)

        peers.value = listOf("peer")
        runCurrent()
        assertTrue(viewModel.state.value.askBackgroundActivity)

        // Walking out of range does not take the question away mid-read.
        peers.value = emptyList()
        runCurrent()
        assertTrue(viewModel.state.value.askBackgroundActivity)
    }

    @Test
    fun `nothing that needs the background is offered while the app cannot run there`() = runTest(dispatcher) {
        readiness.backgroundPossible = false
        peers.value = listOf("peer")
        val viewModel = viewModel()
        assertTrue(viewModel.moments.isEmpty())

        readiness.notificationsMissing = false
        viewModel.refresh()
        runCurrent()
        assertFalse(viewModel.state.value.askBackgroundActivity)
    }

    @Test
    fun `background activity waits for notifications and for the next visit`() = runTest(dispatcher) {
        peers.value = listOf("peer")
        val viewModel = viewModel()
        assertEquals(AccessPrompt.notificationMoments, viewModel.moments)
        assertFalse(viewModel.state.value.askBackgroundActivity)

        readiness.notificationsMissing = false
        viewModel.onAnswered(AccessPrompt.NOTIFICATIONS, granted = true)
        runCurrent()
        assertTrue(viewModel.moments.isEmpty())
        assertFalse(history.hasDeclined(AccessPrompt.NOTIFICATIONS))
        assertFalse(viewModel.state.value.askBackgroundActivity)

        nextVisit()
        assertTrue(viewModel.state.value.askBackgroundActivity)
    }

    @Test
    fun `not now quiets the visit but holds back only the moment it was given in`() = runTest(dispatcher) {
        val viewModel = viewModel()
        viewModel.onDeclined(AccessPrompt.MENTIONS)
        runCurrent()
        assertTrue(viewModel.moments.isEmpty())

        nextVisit()
        assertEquals(AccessPrompt.notificationMoments - AccessPrompt.MENTIONS, viewModel.moments)

        now += PromptHistory.SECOND_CHANCE_AFTER_MS
        nextVisit()
        assertEquals(AccessPrompt.notificationMoments, viewModel.moments)
    }

    @Test
    fun `refusing Android's own dialog holds back every moment`() = runTest(dispatcher) {
        val viewModel = viewModel()
        repeat(PromptHistory.MAX_ASKS) {
            assertEquals(AccessPrompt.notificationMoments, viewModel.moments)
            viewModel.onAnswered(AccessPrompt.NOTIFICATIONS, granted = false)
            nextVisit()
            assertTrue(viewModel.moments.isEmpty())
            now += PromptHistory.SECOND_CHANCE_AFTER_MS
            nextVisit()
        }
        assertTrue(viewModel.moments.isEmpty())
    }

    @Test
    fun `settings keep offering what the prompts have given up on`() = runTest(dispatcher) {
        val viewModel = viewModel()
        repeat(PromptHistory.MAX_ASKS) {
            viewModel.onAnswered(AccessPrompt.NOTIFICATIONS, granted = false)
            viewModel.onAnswered(AccessPrompt.BACKGROUND_ACTIVITY, granted = false)
        }
        runCurrent()
        assertTrue(viewModel.moments.isEmpty())
        assertTrue(viewModel.state.value.notificationsOff)
        assertTrue(viewModel.state.value.backgroundRestricted)

        readiness.notificationsMissing = false
        readiness.batteryOptimized = false
        viewModel.refresh()
        runCurrent()
        assertFalse(viewModel.state.value.notificationsOff)
        assertFalse(viewModel.state.value.backgroundRestricted)
    }

    @Test
    fun `answering the nearby card leaves room for one more question`() = runTest(dispatcher) {
        val viewModel = viewModel()
        viewModel.onAnswered(AccessPrompt.NEARBY, granted = true)
        runCurrent()
        assertEquals(AccessPrompt.notificationMoments, viewModel.moments)
    }

    @Test
    fun `saying no to nearby chat leaves the banner in place of the card`() = runTest(dispatcher) {
        readiness.nearby = NearbyStatus.NEEDS_PERMISSION
        val viewModel = viewModel()
        assertFalse(viewModel.state.value.nearbyMinimized)

        viewModel.onAnswered(AccessPrompt.NEARBY, granted = false)
        runCurrent()

        assertTrue(viewModel.state.value.nearbyMinimized)
        assertTrue(viewModel.state.value.nearby == NearbyStatus.NEEDS_PERMISSION)
    }

    @Test
    fun `a declined prompt gets one second chance and then stays quiet`() {
        val prompt = AccessPrompt.NOTIFICATIONS
        assertTrue(history.isDue(prompt))

        history.recordDeclined(prompt)
        assertFalse(history.isDue(prompt))
        now += PromptHistory.SECOND_CHANCE_AFTER_MS - 1
        assertFalse(history.isDue(prompt))
        now += 1
        assertTrue(history.isDue(prompt))

        history.recordDeclined(prompt)
        now += PromptHistory.SECOND_CHANCE_AFTER_MS * 100
        assertFalse(history.isDue(prompt))
    }

    @Test
    fun `answers given to the old onboarding screens still count`() {
        now = System.currentTimeMillis()
        app.getSharedPreferences("bitchat_permissions", Context.MODE_PRIVATE).edit()
            .putBoolean("optional_permission_requested_android.permission.POST_NOTIFICATIONS", true).commit()
        app.getSharedPreferences("bitchat_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("battery_optimization_skipped", true).commit()

        // Asked before there was anyone to hear from: worth asking once more, in context.
        assertTrue(history.isDue(AccessPrompt.NOTIFICATIONS))
        history.recordDeclined(AccessPrompt.NOTIFICATIONS)
        now += PromptHistory.SECOND_CHANCE_AFTER_MS
        assertFalse(history.isDue(AccessPrompt.NOTIFICATIONS))

        // An explicit skip is final.
        assertFalse(history.isDue(AccessPrompt.BACKGROUND_ACTIVITY))
    }
}
