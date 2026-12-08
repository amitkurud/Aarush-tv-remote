package com.indi3d.tvremote.ui

import com.indi3d.tvremote.protocol.Direction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object Backoff {
    /** Reconnect delay for the given attempt (0-based): 1 s, 2 s, 4 s, then 8 s. */
    fun delayMs(attempt: Int): Long = 1000L shl attempt.coerceIn(0, 3)
}

/**
 * Turns press/release of an on-screen key into remote key events: a tap is SHORT; holding past
 * [longPressMs] sends START_LONG and guarantees a matching END_LONG on release or [cancelAll].
 */
class HoldKeyController(
    private val scope: CoroutineScope,
    private val longPressMs: Long = 400,
    private val send: (Int, Direction) -> Unit,
) {
    private var pendingKey: Int? = null
    private var pendingJob: Job? = null
    private var longKey: Int? = null

    fun press(key: Int) {
        cancelAll()
        pendingKey = key
        pendingJob = scope.launch {
            delay(longPressMs)
            pendingKey = null
            pendingJob = null
            longKey = key
            send(key, Direction.START_LONG)
        }
    }

    fun release(key: Int) {
        if (pendingKey == key) {
            pendingJob?.cancel()
            pendingJob = null
            pendingKey = null
            send(key, Direction.SHORT)
        } else if (longKey == key) {
            longKey = null
            send(key, Direction.END_LONG)
        }
    }

    /** Abandons any press in progress, ending an active hold so the TV never sees a stuck key. */
    fun cancelAll() {
        pendingJob?.cancel()
        pendingJob = null
        pendingKey = null
        longKey?.let { longKey = null; send(it, Direction.END_LONG) }
    }
}
