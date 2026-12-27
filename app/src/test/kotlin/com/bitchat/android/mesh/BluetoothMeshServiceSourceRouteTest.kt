package com.bitchat.android.mesh

import android.content.Context
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.service.TransportBridgeService
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.util.toHexString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BluetoothMeshServiceSourceRouteTest {

    @Before
    fun setUp() {
        MeshServiceHolder.clear()
        TransportBridgeService.unregister("BLE")
        MeshGraphService.resetForTesting()
    }

    @After
    fun tearDown() {
        MeshServiceHolder.clear()
        TransportBridgeService.unregister("BLE")
        MeshGraphService.resetForTesting()
    }

    @Test
    fun `applyRouteIfAvailable clears stale route on TTL 0 without copying unrouted REQUEST_SYNC and caps route to TTL and MESSAGE_TTL_HOPS`() {
        val chain = (0..9).map { "000000000000000$it" }
        val graph = MeshGraphService.getInstance()
        chain.forEachIndexed { idx, id ->
            val neighbors = buildList {
                if (idx > 0) add(chain[idx - 1])
                if (idx < chain.lastIndex) add(chain[idx + 1])
            }
            graph.updateFromAnnouncement(id, id, neighbors, 100uL)
        }

        val context: Context = RuntimeEnvironment.getApplication()
        Mockito.mockConstruction(EncryptionService::class.java) { mockEnc, _ ->
            whenever(mockEnc.getIdentityFingerprint()).thenReturn("00000000000000000000000000000000")
            whenever(mockEnc.getStaticPublicKey()).thenReturn(ByteArray(32))
            whenever(mockEnc.getSigningPublicKey()).thenReturn(ByteArray(32))
        }.use {
            Mockito.mockConstruction(SecureIdentityStateManager::class.java).use {
                Mockito.mockConstruction(NotificationManager::class.java).use {
                    val mesh = BluetoothMeshService(context)
                    try {
                        val unroutedSync = BitchatPacket(
                            version = 1u,
                            type = MessageType.REQUEST_SYNC.value,
                            senderID = MeshPacketUtils.hexStringToByteArray(chain[0]),
                            recipientID = MeshPacketUtils.hexStringToByteArray(chain[2]),
                            timestamp = 1_700_000_000_000uL,
                            payload = byteArrayOf(1, 2, 3),
                            ttl = 0u,
                            route = null
                        )
                        val syncResult = mesh.applyRouteIfAvailable(unroutedSync)
                        assertSame(unroutedSync, syncResult)

                        val staleRoutedSync = unroutedSync.copy(
                            version = 2u,
                            route = listOf(MeshPacketUtils.hexStringToByteArray(chain[1]))
                        )
                        val staleResult = mesh.applyRouteIfAvailable(staleRoutedSync)
                        assertEquals(2u.toUByte(), staleResult.version)
                        assertNull(staleResult.route)

                        val oneHop = unroutedSync.copy(type = MessageType.MESSAGE.value, ttl = 1u)
                        val oneHopResult = mesh.applyRouteIfAvailable(oneHop)
                        assertEquals(2u.toUByte(), oneHopResult.version)
                        assertEquals(listOf(chain[1]), oneHopResult.route?.map { it.toHexString() })
                        assertNull(
                            mesh.applyRouteIfAvailable(
                                oneHop.copy(recipientID = MeshPacketUtils.hexStringToByteArray(chain[3]))
                            ).route
                        )

                        val sevenHop = oneHop.copy(
                            recipientID = MeshPacketUtils.hexStringToByteArray(chain[8]),
                            ttl = 7u
                        )
                        val sevenHopResult = mesh.applyRouteIfAvailable(sevenHop)
                        assertEquals(2u.toUByte(), sevenHopResult.version)
                        assertEquals(chain.subList(1, 8), sevenHopResult.route?.map { it.toHexString() })
                        val cappedResult = mesh.applyRouteIfAvailable(sevenHop.copy(ttl = 10u))
                        assertEquals(2u.toUByte(), cappedResult.version)
                        assertEquals(chain.subList(1, 8), cappedResult.route?.map { it.toHexString() })

                        val eightHop = sevenHop.copy(
                            recipientID = MeshPacketUtils.hexStringToByteArray(chain[9]),
                            ttl = 10u
                        )
                        assertNull(mesh.applyRouteIfAvailable(eightHop).route)
                    } finally {
                        mesh.dispose()
                    }
                }
            }
        }
    }
}
