package com.bitchat.android.mesh

import android.content.Context
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.service.notifications.NotificationManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Verifies that disposing an inactive/never-started [BluetoothMeshService] releases its
 * resources, shuts down its [EncryptionService], and prevents reuse.
 *
 * Explicitly runs on SDK 34 so modern BLE APIs (e.g. ScanSettings.Builder.setMatchMode) are
 * present under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BluetoothMeshServiceDisposeTest {

    @Test
    fun `dispose on never-started mesh shuts down encryption service and marks service non-reusable`() {
        val context: Context = RuntimeEnvironment.getApplication()
        Mockito.mockConstruction(EncryptionService::class.java) { mockEnc, _ ->
            whenever(mockEnc.getIdentityFingerprint()).thenReturn("0123456789abcdef0123456789abcdef")
            whenever(mockEnc.getStaticPublicKey()).thenReturn(ByteArray(32))
            whenever(mockEnc.getSigningPublicKey()).thenReturn(ByteArray(32))
        }.use { encConstruction ->
            Mockito.mockConstruction(SecureIdentityStateManager::class.java).use {
                Mockito.mockConstruction(NotificationManager::class.java).use {
                    val mesh = BluetoothMeshService(context)
                    assertTrue(mesh.isReusable())

                    mesh.dispose()

                    assertFalse(mesh.isReusable())
                    verify(encConstruction.constructed().first()).shutdown()
                    // Subsequent dispose calls are idempotent.
                    mesh.dispose()
                    assertFalse(mesh.isReusable())
                }
            }
        }
    }
}
