package com.bitchat.android.mesh

/**
 * The Activity's [MeshDelegateBinding] to its identity's mesh, made before the session's delegate
 * exists.
 *
 * The mesh is read once, when this is made: the UI stays on the mesh it read, as
 * [MeshDelegateBinding] always did. The delegate is read at the first [attach].
 * [detachIfAttached] never reads anything, so detaching with nothing attached builds nothing.
 *
 * Confined to the main thread, like the lifecycle callbacks that call it.
 */
class IdentityMeshBinding(
    mesh: () -> MeshService,
    private val delegate: () -> MeshDelegate,
) {
    private val held = mesh()
    private var binding: MeshDelegateBinding? = null

    fun attach() {
        val current = binding ?: MeshDelegateBinding(held, delegate()).also { binding = it }
        current.attach()
    }

    fun detachIfAttached() {
        binding?.detachIfAttached()
    }
}
