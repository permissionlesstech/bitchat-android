package com.bitchat.android.mesh

import com.bitchat.android.identity.scope.IdentityComponent
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn

/**
 * The identity's mesh as it stands: the one its holder has now, or null when it holds none.
 * Asking never builds a mesh and never starts one, so a lookup made in the background, or for an
 * identity that is ending, cannot bring one to life.
 */
fun interface LiveMesh {
    fun peek(): MeshService?
}

/** A client that has no mesh to look peers up in binds nothing, and lookups then find no live peer. */
@Module
@InstallIn(IdentityComponent::class)
interface LiveMeshModule {
    @BindsOptionalOf
    fun liveMesh(): LiveMesh
}
