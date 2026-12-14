package com.wareejiye.system.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The app is locked while a transfer is being dialled (bundle USSD or ZAAD refund),
 * so nobody taps the screen in the middle of it. It unlocks by itself when the dial ends.
 */
object DialLock {
    data class State(val title: String, val detail: String)

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state

    /** Shows the lock for the duration of [block], and always removes it afterwards. */
    suspend fun <T> during(title: String, detail: String, block: suspend () -> T): T {
        _state.value = State(title, detail)
        return try { block() } finally { _state.value = null }
    }
}
