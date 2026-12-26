package com.morivia.tv.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Counts what happened on the account while the app is open (395): something this TV sent was taken, or the live channel
 * told of a change. Only that it happened, never what; Settings > Account reads its numbers again on it.
 */
object AccountChanges {
    private val counted = MutableStateFlow(0)
    val count: StateFlow<Int> get() = counted

    fun happened() = counted.update { it + 1 }

    /** Told when a call to the account failed, so what it carried is tried again ([SendAgain]). */
    @Volatile var callFailed: () -> Unit = {}
}
