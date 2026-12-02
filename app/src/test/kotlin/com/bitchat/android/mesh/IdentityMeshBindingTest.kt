package com.bitchat.android.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock

class IdentityMeshBindingTest {

    /** A service whose `delegate` property keeps what was assigned, like the real one. */
    private fun fakeService(): MeshService {
        var held: MeshDelegate? = null
        return mock {
            on { delegate } doAnswer { held }
            on { delegate = anyOrNull() } doAnswer { held = it.getArgument(0); Unit }
        }
    }

    private val firstMesh = fakeService()
    private val secondMesh = fakeService()
    private var mesh = firstMesh
    private var meshReads = 0
    private val delegate: MeshDelegate = mock()
    private var delegateReads = 0

    private fun binding() = IdentityMeshBinding(
        mesh = {
            meshReads++
            mesh
        },
        delegate = {
            delegateReads++
            delegate
        },
    )

    @Test
    fun `the mesh is read when the binding is made and the delegate at the first attach`() {
        val binding = binding()

        assertEquals(1, meshReads)
        assertEquals(0, delegateReads)

        binding.attach()
        binding.attach()

        assertEquals(1, meshReads)
        assertEquals(1, delegateReads)
        assertSame(delegate, firstMesh.delegate)
    }

    @Test
    fun `detaching with nothing attached builds nothing`() {
        val binding = binding()

        binding.detachIfAttached()

        assertEquals(0, delegateReads)
        assertEquals(1, meshReads)
    }

    @Test
    fun `it keeps the mesh it read`() {
        val binding = binding()
        // The foreground service stopped and cleared the holder: another mesh.
        mesh = secondMesh

        binding.attach()

        assertSame(delegate, firstMesh.delegate)
        assertNull(secondMesh.delegate)
    }

    @Test
    fun `pausing and resuming detaches and attaches the same delegate`() {
        val binding = binding()
        binding.attach()

        binding.detachIfAttached()
        assertNull(firstMesh.delegate)

        binding.attach()
        assertSame(delegate, firstMesh.delegate)
        assertEquals(1, delegateReads)
    }
}
