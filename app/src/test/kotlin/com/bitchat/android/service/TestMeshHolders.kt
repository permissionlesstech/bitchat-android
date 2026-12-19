package com.bitchat.android.service

import com.bitchat.android.identity.scope.IdentityHolder
import com.bitchat.android.identity.scope.IdentityTeardown
import com.bitchat.android.ui.debug.DebugPreferenceManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.panic.testPanicMarker
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.TestMeshStores
import com.bitchat.android.ui.debug.DebugSettingsManager
import com.bitchat.android.wifiaware.WifiAwareController
import com.bitchat.android.wifiaware.WifiAwareMeshService
import dagger.Lazy
import javax.inject.Provider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.mockito.kotlin.mock

/**
 * A fresh [MeshServiceHolder] per test, so no test sees another's mesh. It builds no mesh service:
 * a test that needs one attaches a mock with [MeshServiceHolder.attach].
 */
fun testMeshServiceHolder(
    teardown: IdentityTeardown = IdentityTeardown(),
    identityHolder: IdentityHolder = testIdentityHolder(),
    newBluetooth: () -> BluetoothMeshService = { error("tests attach their mesh instead") },
): MeshServiceHolder = MeshServiceHolder(
    newBluetooth = object : BluetoothMeshService.Factory {
        override fun create(): BluetoothMeshService = newBluetooth()
    },
    newUnified = object : UnifiedMeshService.Factory {
        override fun create(bluetooth: BluetoothMeshService): UnifiedMeshService =
            error("tests attach their mesh instead")
    },
    transportBridgeService = TransportBridgeService(),
    identityHolder = identityHolder,
    teardown = teardown,
)

/** An [IdentityHolder] for a test that builds no identity through it; only its ending flag is read. */
fun testIdentityHolder(): IdentityHolder =
    IdentityHolder({ error("no identity is built here") }, { emptyList() }, testPanicMarker())

/** A fresh [WifiAwareController] per test that builds a Wi-Fi Aware mesh only through [newMesh]. */
fun testWifiAwareController(
    meshServiceHolder: MeshServiceHolder = testMeshServiceHolder(),
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    appStateStore: AppStateStore = TestMeshStores(mock()).appStateStore,
    teardown: IdentityTeardown = IdentityTeardown(),
    newMesh: Provider<WifiAwareMeshService> = Provider { error("tests never start Wi-Fi Aware") },
): WifiAwareController = WifiAwareController(
    newMesh = newMesh,
    meshServiceHolder = meshServiceHolder,
    debugSettingsManager = Lazy(lazy { DebugSettingsManager(DebugPreferenceManager()) }::value),
    appStateStore = appStateStore,
    ioDispatcher = ioDispatcher,
    teardown = teardown,
)
