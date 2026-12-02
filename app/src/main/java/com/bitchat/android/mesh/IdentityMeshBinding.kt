package com.bitchat.android.mesh

/**
 * The [MeshDelegateBinding] of whoever would stay if the identity changed, such as an Activity.
 * In the app the identity does not change within a process, since a panic ends it, so what
 * matters here is the first start-up; a device test that stands in for the next launch changes it.
 *
 * It keeps one mesh per identity, read when it is made and when the identity has changed: within
 * one identity the UI stays on the mesh it read, as [MeshDelegateBinding] always did. The next
 * [attach] after the identity changed leaves the old mesh and binds the new one. [detachIfAttached]
 * never reads anything new, so detaching with nothing attached builds nothing.
 *
 * [generation] is the identity whose start-up has finished, so nothing binds to a new identity's mesh
 * before that identity has restored what it stored.
 *
 * Confined to the main thread, like the lifecycle callbacks that call it.
 */
class IdentityMeshBinding(
    private val generation: () -> Int,
    private val mesh: () -> MeshService,
    private val delegate: () -> MeshDelegate,
) {
    // Read before the mesh: if the identity changed in between, the mesh looks older than it is and
    // the next attach reads it again. The other order would pin it to an ended identity.
    private var heldFor = generation()
    private var held = mesh()
    private var binding: MeshDelegateBinding? = null
    private var boundDelegate: MeshDelegate? = null

    fun attach() {
        val now = generation()
        if (now != heldFor) {
            binding?.detachIfAttached()
            binding = null
            boundDelegate = null
            // Noted only once the read worked, so a failed read is tried again at the next attach
            // rather than leaving the new identity's delegate on the old mesh.
            held = mesh()
            heldFor = now
        }
        // A delegate that changed within one identity must not stay on the mesh until the next
        // Activity.
        val wanted = delegate()
        var current = binding
        if (current != null && wanted !== boundDelegate) {
            current.detachIfAttached()
            current = null
        }
        if (current == null) {
            current = MeshDelegateBinding(held, wanted)
            binding = current
            boundDelegate = wanted
        }
        current.attach()
    }

    fun detachIfAttached() {
        binding?.detachIfAttached()
    }
}
