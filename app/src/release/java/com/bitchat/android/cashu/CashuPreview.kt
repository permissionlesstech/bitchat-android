package com.bitchat.android.cashu

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The debug build's wallet hook; here nothing can set it. */
object CashuPreview {
    val sheet: StateFlow<String?> = MutableStateFlow(null)

    var payments: CashuPayments?
        get() = null
        set(_) = Unit

    fun end() = Unit
}
