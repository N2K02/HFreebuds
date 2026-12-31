package com.hfreebuds.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * Smart noise control may set the mode once per connection, and only until the person picks one:
 * in the app, on the tile or on the earbuds. A pick always wins, also one made just before the
 * earbuds were reached, such as the tile tap that starts the connection.
 */
internal class SmartNoiseTurn(private val now: () -> Long) {
    /** [seen] is the mode the earbuds reported first; [claimed] means the automatic mode is being sent. */
    private data class Turn(val address: String, val until: Long, val seen: Int?, val claimed: Boolean = false)

    private val turn = MutableStateFlow<Turn?>(null)
    private var chosenFor: String? = null
    private var chosenAt = 0L

    /** The earbuds have just connected. [currentMode] is their mode when it is already known. */
    @Synchronized
    fun expect(address: String, currentMode: Int? = null) {
        val justChosen = chosenFor.equals(address, ignoreCase = true) && now() - chosenAt in 0..CHOICE_HOLDS_MS
        turn.value = if (justChosen) null else Turn(address, now() + VALID_MS, currentMode)
    }

    @Synchronized
    fun personChose(address: String) {
        chosenFor = address
        chosenAt = now()
        if (turn.value?.address.equals(address, ignoreCase = true)) turn.value = null
    }

    /** A mode that differs from the first one seen was changed on the earbuds themselves. */
    @Synchronized
    fun reported(address: String, mode: Int) {
        val current = turn.value?.takeIf { !it.claimed && it.address.equals(address, ignoreCase = true) } ?: return
        if (current.seen == null) turn.value = current.copy(seen = mode)
        else if (current.seen != mode) personChose(address)
    }

    @Synchronized
    fun isOpen(address: String): Boolean = turn.value?.let {
        !it.claimed && it.address.equals(address, ignoreCase = true) && now() <= it.until
    } == true

    /** Asked at the moment of sending: true once, and never after the person's own pick. */
    @Synchronized
    fun claim(address: String, enabled: () -> Boolean = { true }): Boolean {
        // Recheck consent inside the one-time claim; a pending automatic turn
        // is discarded when consent was revoked, even if it began earlier.
        if (!enabled()) { turn.value = null; return false }
        if (!isOpen(address)) return false
        turn.value = turn.value?.copy(claimed = true)
        return true
    }

    /** False when the person picked a mode while the automatic one was on its way. */
    @Synchronized
    fun stillClaimed(address: String): Boolean =
        turn.value?.let { it.claimed && it.address.equals(address, ignoreCase = true) } == true

    @Synchronized
    fun end() { turn.value = null }

    suspend fun awaitEnd() { turn.first { it == null } }

    companion object {
        /** Connecting can take three tries. After that the moment has passed. */
        const val VALID_MS = 60_000L
        const val CHOICE_HOLDS_MS = 30_000L
    }
}

/** The receiver closes only a link it opened itself, and never one the app or a tile is using. */
internal fun mayCloseAfterSmartNoise(openedHere: Boolean, screenOpen: Boolean, tileHolds: Boolean): Boolean =
    openedHere && !screenOpen && !tileHolds
