package com.bitchat.android.cashu

import kotlinx.coroutines.flow.MutableStateFlow

/** What the ADB hook (CashuDebugReceiver) reaches into the wallet with. The release build has an empty one. */
object CashuPreview {
    /** The sheet the wallet opens on, "receive" or "send", with the state the hook put into the engine. */
    val sheet = MutableStateFlow<String?>(null)

    @Volatile
    var payments: CashuPayments? = null

    fun end() { sheet.value = null }
}
