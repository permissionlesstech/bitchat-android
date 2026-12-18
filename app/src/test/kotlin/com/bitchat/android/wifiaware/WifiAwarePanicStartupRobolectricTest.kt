package com.bitchat.android.wifiaware

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.aware.WifiAwareManager
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.mesh.MessageHandler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class WifiAwarePanicStartupRobolectricTest {
    private fun controllerField(name: String) =
        WifiAwareController::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun saveControllerState(): Map<String, Any?> = listOf(
        "appContext", "scope", "panicSuspended", "panicGeneration",
        "restartJob", "restartRequested", "restartNotBeforeMs",
        "restartAfterStart", "restartAfterStop"
    ).associateWith { controllerField(it).get(null) }

    private fun resetControllerState(scheduler: TestScope) {
        controllerField("panicSuspended").set(null, false)
        controllerField("restartJob").set(null, null)
        controllerField("restartRequested").set(null, false)
        controllerField("restartNotBeforeMs").set(null, Long.MIN_VALUE)
        controllerField("restartAfterStart").set(null, false)
        controllerField("restartAfterStop").set(null, false)
        controllerField("scope").set(null, scheduler.backgroundScope)
    }

    private fun restoreControllerState(saved: Map<String, Any?>, scheduler: TestScope, enabled: MutableStateFlow<Boolean>, priorEnabled: Boolean) {
        enabled.value = false
        (controllerField("restartJob").get(null) as? Job)?.cancel()
        WifiAwareController.stop()
        scheduler.backgroundScope.cancel()
        scheduler.runCurrent()
        saved.forEach { (name, value) -> controllerField(name).set(null, value) }
        enabled.value = priorEnabled
    }

    private fun probe(
        freshBeforeOldCompletes: Boolean,
        publishedStop: Boolean = false,
        overlappingStop: Boolean = false,
        supersedingStop: Boolean = false
    ) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val ctx = mock(Context::class.java)
        val pm = mock(PackageManager::class.java)
        val aware = mock(WifiAwareManager::class.java)
        val location = mock(LocationManager::class.java)
        `when`(ctx.applicationContext).thenReturn(ctx)
        `when`(ctx.packageManager).thenReturn(pm)
        `when`(pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)).thenReturn(true)
        `when`(ctx.getSystemService(WifiAwareManager::class.java)).thenReturn(aware)
        `when`(aware.isAvailable).thenReturn(true)
        `when`(ctx.getSystemService(Context.LOCATION_SERVICE)).thenReturn(location)
        `when`(location.isLocationEnabled).thenReturn(true)
        @Suppress("UNCHECKED_CAST")
        val enabled = controllerField("_enabled").get(null) as MutableStateFlow<Boolean>
        val priorEnabled = enabled.value
        val saved = saveControllerState()
        val scheduler = TestScope()
        var registeredService: WifiAwareMeshService? = null
        val manager = LiveVoiceManager.getInstance(app)
        var voicePanicGeneration = 0L
        var oldHandler: MessageHandler? = null
        var freshHandler: MessageHandler? = null
        try {
            enabled.value = false
            WifiAwareController.stop()
            resetControllerState(scheduler)
            controllerField("appContext").set(null, ctx)
            enabled.value = true
            mockConstruction(WifiAwareMeshService::class.java) { svc, _ ->
                val firstService = oldHandler == null
                doAnswer {
                    if (firstService && publishedStop) {
                        if (overlappingStop) {
                            // Outer stop owns cleanup; inner stop finishes before outer cleanup.
                            // A start requested afterward must still wait for the outer stop.
                            WifiAwareController.stop()
                            WifiAwareController.startIfPossible()
                            scheduler.runCurrent()
                            assertNull("An overlapping stop must not release startup before the outer cleanup", WifiAwareController.getService())
                            assertNull("No successor may be constructed while the outer cleanup is outstanding", freshHandler)
                        } else {
                            WifiAwareController.startIfPossible()
                            if (supersedingStop) {
                                // A newer stop arriving after a queued start must cancel that start.
                                WifiAwareController.stop()
                            }
                        }
                    }
                    registeredService = null
                    null
                }.`when`(svc).stopServices()
                if (firstService) {
                    oldHandler = MessageHandler("1111222233334444", app)
                    doAnswer {
                        registeredService = svc
                        if (!publishedStop) {
                            voicePanicGeneration = manager.suspendForPanic()
                            WifiAwareController.stop()
                            manager.resumeAfterPanic(voicePanicGeneration)
                            if (freshBeforeOldCompletes) {
                                WifiAwareController.startIfPossible()
                                if (supersedingStop) {
                                    // A newer stop after a queued replacement start must leave Aware stopped.
                                    WifiAwareController.stop()
                                }
                            }
                        }
                        null
                    }.`when`(svc).startServices()
                } else {
                    freshHandler = MessageHandler("1111222233334444", app)
                    doAnswer { registeredService = svc; null }.`when`(svc).startServices()
                }
                `when`(svc.isRunning()).thenReturn(true)
            }.use { construction ->
                WifiAwareController.startIfPossible()
                if (publishedStop) {
                    assertSame(construction.constructed().single(), WifiAwareController.getService())
                    voicePanicGeneration = manager.suspendForPanic()
                    WifiAwareController.stop()
                    manager.resumeAfterPanic(voicePanicGeneration)
                }
                assertEquals(1, construction.constructed().size)
                assertNull(WifiAwareController.getService())
                verify(construction.constructed().first()).stopServices()
                scheduler.runCurrent()
                if (supersedingStop) {
                    assertEquals("A newer stop must supersede an earlier queued start", 1, construction.constructed().size)
                    assertNull(WifiAwareController.getService())
                    assertFalse(WifiAwareController.running.value)
                    return@use
                }
                if (!freshBeforeOldCompletes && !publishedStop) {
                    assertEquals("Bare stop during startup must not auto-restart without a start request", 1, construction.constructed().size)
                    assertNull(WifiAwareController.getService())
                    assertFalse(WifiAwareController.running.value)
                    WifiAwareController.startIfPossible()
                    scheduler.runCurrent()
                }
                assertEquals(2, construction.constructed().size)
                assertSame(construction.constructed().last(), WifiAwareController.getService())
                assertTrue(WifiAwareController.running.value)
                assertSame(construction.constructed().last(), registeredService)
                val generation = MessageHandler::class.java.getDeclaredField("liveVoiceReceiverGeneration").apply { isAccessible = true }
                assertNotEquals(manager.currentReceiverGeneration(), generation.getLong(oldHandler))
                assertEquals(manager.currentReceiverGeneration(), generation.getLong(freshHandler))
            }
        } finally {
            oldHandler?.shutdown()
            freshHandler?.shutdown()
            manager.resumeAfterPanic(voicePanicGeneration)
            manager.reset()
            restoreControllerState(saved, scheduler, enabled, priorEnabled)
        }
    }

    @Test fun stoppedStartupCannotPublishAndFreshStartupUsesCurrentGeneration() = probe(false)
    @Test fun freshStartupWaitsForStaleRegistrationCleanup() = probe(true)
    @Test fun freshStartupWaitsForPublishedServiceCleanup() = probe(false, true)
    @Test fun freshStartupWaitsForBothOverlappingStops() = probe(false, true, true)
    @Test fun newerStopSupersedesQueuedStartDuringInFlightStart() = probe(true, false, false, true)
    @Test fun newerStopSupersedesQueuedStartDuringInFlightStop() = probe(false, true, false, true)

    private fun blockedStartCanRetry(reason: String) {
        val ctx = mock(Context::class.java)
        val pm = mock(PackageManager::class.java)
        val aware = mock(WifiAwareManager::class.java)
        val location = mock(LocationManager::class.java)
        `when`(ctx.applicationContext).thenReturn(ctx)
        `when`(ctx.packageManager).thenReturn(pm)
        `when`(ctx.getSystemService(WifiAwareManager::class.java)).thenReturn(aware)
        `when`(ctx.getSystemService(Context.LOCATION_SERVICE)).thenReturn(location)
        @Suppress("UNCHECKED_CAST")
        val enabled = controllerField("_enabled").get(null) as MutableStateFlow<Boolean>
        val priorEnabled = enabled.value
        val saved = saveControllerState()
        val scheduler = TestScope()
        fun allowStart() {
            controllerField("appContext").set(null, ctx)
            enabled.value = true
            `when`(pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)).thenReturn(true)
            `when`(aware.isAvailable).thenReturn(true)
            doReturn(true).`when`(location).isLocationEnabled
            `when`(ctx.checkPermission(anyString(), anyInt(), anyInt())).thenReturn(PackageManager.PERMISSION_GRANTED)
        }
        try {
            enabled.value = false
            WifiAwareController.stop()
            resetControllerState(scheduler)
            allowStart()
            when (reason) {
                "context" -> controllerField("appContext").set(null, null)
                "unsupported" -> `when`(pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)).thenReturn(false)
                "unavailable" -> `when`(aware.isAvailable).thenReturn(false)
                "location-exception" -> doThrow(IllegalStateException("synthetic location failure")).`when`(location).isLocationEnabled
                "location" -> doReturn(false).`when`(location).isLocationEnabled
                "permission" -> `when`(ctx.checkPermission(anyString(), anyInt(), anyInt())).thenReturn(PackageManager.PERMISSION_DENIED)
                "disabled" -> doAnswer { enabled.value = false; true }.`when`(location).isLocationEnabled
            }
            mockConstruction(WifiAwareMeshService::class.java) { svc, construction ->
                `when`(svc.isRunning()).thenReturn(true)
                if (reason == "exception" && construction.count == 1) {
                    doThrow(IllegalStateException("synthetic startup failure")).`when`(svc).startServices()
                }
            }.use { construction ->
                var caughtLocationException = false
                try {
                    WifiAwareController.startIfPossible()
                } catch (e: IllegalStateException) {
                    if (reason != "location-exception") throw e
                    caughtLocationException = true
                }
                if (reason == "location-exception") assertTrue("Location check exception must propagate", caughtLocationException)
                assertNull(WifiAwareController.getService())
                assertFalse(WifiAwareController.running.value)
                assertFalse("blocked startup must release ownership", controllerField("starting").getBoolean(null))
                assertEquals(if (reason == "exception") 1 else 0, construction.constructed().size)
                allowStart()
                WifiAwareController.startIfPossible()
                assertEquals(if (reason == "exception") 2 else 1, construction.constructed().size)
                assertSame(construction.constructed().last(), WifiAwareController.getService())
                assertTrue(WifiAwareController.running.value)
                verify(construction.constructed().last()).startServices()
            }
        } finally {
            restoreControllerState(saved, scheduler, enabled, priorEnabled)
        }
    }

    @Test fun throwingLocationCheckReleasesStartupForRetry() = blockedStartCanRetry("location-exception")
    @Test fun missingContextReleasesStartupForRetry() = blockedStartCanRetry("context")
    @Test fun unsupportedAwareReleasesStartupForRetry() = blockedStartCanRetry("unsupported")
    @Test fun unavailableAwareReleasesStartupForRetry() = blockedStartCanRetry("unavailable")
    @Test fun disabledLocationReleasesStartupForRetry() = blockedStartCanRetry("location")
    @Test @Config(sdk = [33])
    fun deniedNearbyPermissionReleasesStartupForRetry() = blockedStartCanRetry("permission")
    @Test fun disabledDuringReadinessCheckReleasesStartupForRetry() = blockedStartCanRetry("disabled")
    @Test fun throwingStartupReleasesStartupForRetry() = blockedStartCanRetry("exception")
}
