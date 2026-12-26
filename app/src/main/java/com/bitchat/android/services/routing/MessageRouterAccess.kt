package com.bitchat.android.services.routing

import android.content.Context
import com.bitchat.android.mesh.MeshService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gives injected classes the process-wide [MessageRouter]. The router itself is not injected,
 * because it must not be created before something has a mesh to bind it to.
 */
@Singleton
class MessageRouterAccess @Inject constructor(@ApplicationContext private val context: Context) {
    /** Null until something has bound the router. */
    val current: MessageRouter?
        get() = MessageRouter.tryGetInstance()

    /** Creates the router if needed, points it at [mesh] and makes sure that it retries its outbox. */
    fun bind(mesh: MeshService): MessageRouter = MessageRouter.getInstance(context, mesh)

    /** Wipes the outbox, even if there is no router. Returns whether it is confirmed to be gone. */
    fun panicClear(): Boolean = MessageRouter.panicClear(context)
}
