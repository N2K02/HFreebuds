package com.hfreebuds.app

/** Check the pinned connection under the caller's write lock, and remember only a sent command. */
internal suspend fun sendAndSaveVoiceLanguage(
    stillCurrent: () -> Boolean,
    send: suspend () -> Boolean,
    save: () -> Unit,
): Boolean {
    if (!stillCurrent() || !send()) return false
    save()
    return true
}
