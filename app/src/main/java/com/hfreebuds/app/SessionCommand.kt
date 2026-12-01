package com.hfreebuds.app

/** Never run a readback for an unsent command or after the connection has changed. */
internal suspend fun writeThenRefresh(
    send: suspend () -> Boolean,
    wait: suspend () -> Unit,
    stillCurrent: () -> Boolean,
    refresh: suspend () -> Unit,
) {
    if (!send()) return
    wait()
    if (stillCurrent()) refresh()
}

/** Called within the writer lock. Never reacquire the active target after the identity check. */
internal suspend fun <T : Any> sendToSession(target: T, current: () -> T?, send: suspend (T) -> Boolean): Boolean =
    current() === target && send(target)
