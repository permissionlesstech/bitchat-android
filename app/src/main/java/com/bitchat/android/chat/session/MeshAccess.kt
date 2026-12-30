package com.bitchat.android.chat.session

import android.content.Context
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.service.MeshServiceHolder
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/**
 * Provides access to the currently active mesh transport instances for the chat session.
 * Centralizes holder lookup and supports direct substitution in unit tests.
 */
@ActivityRetainedScoped
class MeshAccess private constructor(
    private val bluetoothProvider: () -> BluetoothMeshService,
    private val unifiedProvider: () -> MeshService
) {
    @Volatile
    private var overrideBluetooth: BluetoothMeshService? = null

    @Volatile
    private var overrideUnified: MeshService? = null

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        bluetoothProvider = { MeshServiceHolder.getOrCreate(context) },
        unifiedProvider = { MeshServiceHolder.getUnifiedOrCreate(context) }
    )

    val bluetooth: BluetoothMeshService
        get() = overrideBluetooth ?: bluetoothProvider()

    val unified: MeshService
        get() = overrideUnified ?: unifiedProvider()

    val myPeerID: String
        get() = unified.myPeerID

    fun replaceForPanic(
        freshBluetooth: BluetoothMeshService,
        freshUnified: MeshService
    ) {
        overrideBluetooth = freshBluetooth
        overrideUnified = freshUnified
    }

    companion object {
        fun forTest(
            bluetooth: BluetoothMeshService,
            unified: MeshService
        ): MeshAccess = MeshAccess(
            bluetoothProvider = { bluetooth },
            unifiedProvider = { unified }
        )
    }
}
