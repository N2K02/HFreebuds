package com.hfreebuds.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarbudSessionRegressionTest {
    @Test fun dropsQueuedWriteWhenThePairChangesOrDisconnects() = runBlocking {
        val original = Any()
        val other = Any()
        val sent = mutableListOf<Any>()
        var current: Any? = other
        suspend fun sendQueued() = sendToSession(original, { current }) {
            sent += it
            true
        }
        assertFalse(sendQueued())
        current = null
        assertFalse(sendQueued())
        current = original
        assertTrue(sendQueued())
        assertEquals(listOf(original), sent)
    }

    @Test fun successfulPacketReadsBackOnlyWhileTheSameSessionRemains() = runBlocking {
        val original = Any()
        var current = original
        var reads = 0
        writeThenRefresh({ true }, { current = Any() }, { current === original }) { reads++ }
        assertEquals(0, reads)
        current = original
        writeThenRefresh({ true }, {}, { current === original }) { reads++ }
        assertEquals(1, reads)
    }

    @Test fun failedPacketDoesNotScheduleAReadback() = runBlocking {
        var waited = false
        var read = false
        writeThenRefresh({ false }, { waited = true }, { true }) { read = true }
        assertFalse(waited)
        assertFalse(read)
    }

    @Test fun delayedCleanupCannotClearReplacementAndStopInvalidatesIt() {
        val tone = ToneOwnership()
        val left = tone.replace()
        val right = tone.replace()
        assertFalse(tone.owns(left))
        assertTrue(tone.owns(right))
        tone.invalidate()
        assertFalse(tone.owns(right))
    }

    @Test fun mediaRouteRequiresExactSelectedBluetoothPair() {
        val selected = "12:34:56:78:9a:bc"
        assertTrue(isSelectedAudioRoute(selected, selected.uppercase(), true))
        assertFalse(isSelectedAudioRoute(selected, selected, false))
        assertFalse(isSelectedAudioRoute(selected, "12:34:56:78:9A:BD", true))
        assertFalse(isSelectedAudioRoute(selected, null, true))
        assertFalse(isSelectedAudioRoute(selected, "", true))
    }

    @Test fun batteryEntriesArePerPairAndDoNotReadLegacyUnscopedValues() {
        val a = batteryCacheKey("12:34:56:78:9a:bc")
        val b = batteryCacheKey("12:34:56:78:9a:bd")
        assertNotEquals(a, b)
        val readings = mapOf(a to 78, "battLeft" to 20)
        assertEquals(78, readings[batteryCacheKey("12:34:56:78:9A:BC")])
        assertNull(readings[b])
        assertNull(batteryCacheKey("Unknown"))
    }
}
