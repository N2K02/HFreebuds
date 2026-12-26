package com.hfreebuds.app

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/** Called under the Bluetooth lifecycle lock. A late attempt must never publish a link. */
internal class LatestConnection {
    private var generation = 0L
    var pendingAddress: String? = null
        private set

    fun start(address: String): Long {
        pendingAddress = address
        return ++generation
    }

    fun owns(token: Long) = token == generation && pendingAddress != null

    fun finish(token: Long): Boolean {
        if (!owns(token)) return false
        pendingAddress = null
        return true
    }

    fun cancel() {
        generation++
        pendingAddress = null
    }
}

/** Match replies by connection and command rather than by command alone. */
internal class SessionReplies<S : Any, R : Any> {
    private val pending = ConcurrentHashMap<Pair<S, Int>, CompletableDeferred<R>>()

    fun begin(session: S, command: Int): CompletableDeferred<R>? {
        val result = CompletableDeferred<R>()
        return result.takeIf { pending.putIfAbsent(session to command, it) == null }
    }

    fun complete(session: S, command: Int, reply: R) {
        pending.remove(session to command)?.complete(reply)
    }

    fun remove(session: S, command: Int, result: CompletableDeferred<R>) {
        pending.remove(session to command, result)
    }

    fun cancelSession(session: S) {
        pending.entries.forEach { (key, result) ->
            if (key.first === session && pending.remove(key, result)) result.cancel()
        }
    }

    fun cancelAll() {
        pending.values.forEach { it.cancel() }
        pending.clear()
    }
}

/** The serial service comes up a moment after the Bluetooth link, sometimes a few seconds. */
internal val RECONNECT_DELAYS_MS = listOf(1_500L, 3_000L, 6_000L)

/** Retries only a failed attempt: a connected pair, a disconnect or a new choice ends it. */
internal suspend fun reconnectWithRetries(
    delays: List<Long> = RECONNECT_DELAYS_MS,
    wait: suspend (Long) -> Unit, connect: () -> Unit, result: suspend () -> Link,
): Link? {
    var last: Link? = null
    for (pause in delays) {
        wait(pause)
        connect()
        last = result()
        if (last != Link.FAILED) return last
    }
    return last
}

/**
 * Android freezes a background app about ten seconds after its last tile closes, and a frozen
 * app cannot close its Bluetooth link. Letting go sooner keeps the earbuds free for other apps.
 */
internal const val TILE_RELEASE_MS = 6_000L

/** A tile may close only the link it used, or the attempt it started, and never under the open app. */
internal fun mayReleaseTileLink(
    screenOpen: Boolean, used: Any?, current: Any?, stillConnecting: Boolean,
): Boolean = !screenOpen && (stillConnecting || current != null && (used == null || used === current))

/** What stops a tile before it touches Bluetooth, in words that fit under its name. */
internal fun tileBlocker(hasPermission: Boolean, address: String?): String? = when {
    !hasPermission -> "Allow Nearby devices"
    address == null -> "Choose earbuds first"
    else -> null
}
