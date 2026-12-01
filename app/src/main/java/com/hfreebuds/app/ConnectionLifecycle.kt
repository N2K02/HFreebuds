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
