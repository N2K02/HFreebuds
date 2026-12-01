package com.hfreebuds.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HFreebudsIntegrationPolicyTest {
    @Test fun replacementPairWinsEvenWhenOriginalConnectFinishesLate() {
        val selection = LatestConnection()
        val a = selection.start("A")
        assertTrue(selection.owns(a))
        val b = selection.start("B")
        assertEquals("B", selection.pendingAddress)
        assertFalse(selection.finish(a))
        assertEquals("B", selection.pendingAddress)
        assertTrue(selection.finish(b))
        assertNull(selection.pendingAddress)
        assertFalse(selection.finish(a))
    }

    @Test fun quitInvalidatesThePendingAttemptAndSamePairReconnectHasNewIdentity() {
        val selection = LatestConnection()
        val a = selection.start("A")
        selection.cancel()
        assertFalse(selection.finish(a))
        val reconnect = selection.start("A")
        assertFalse(selection.owns(a))
        assertTrue(selection.finish(reconnect))
    }

    @Test fun lateReplyFromOldSocketCannotCompleteNewRequestWithSameCommand() = runBlocking {
        val mailbox = SessionReplies<Any, String>()
        val a = Any()
        val b = Any()
        val old = mailbox.begin(a, Cmd.BATTERY_READ)!!
        assertNull(mailbox.begin(a, Cmd.BATTERY_READ))
        mailbox.cancelSession(a)
        assertTrue(old.isCancelled)
        val next = mailbox.begin(b, Cmd.BATTERY_READ)!!
        mailbox.complete(a, Cmd.BATTERY_READ, "old battery")
        assertFalse(next.isCompleted)
        mailbox.complete(b, Cmd.BATTERY_READ, "new battery")
        assertEquals("new battery", next.await())
    }

    @Test fun staleCleanupCannotRemoveReplacementWaiter() = runBlocking {
        val mailbox = SessionReplies<Any, String>()
        val session = Any()
        val old = mailbox.begin(session, Cmd.ANC_READ)!!
        mailbox.complete(session, Cmd.ANC_READ, "old")
        val replacement = mailbox.begin(session, Cmd.ANC_READ)!!
        mailbox.remove(session, Cmd.ANC_READ, old)
        mailbox.complete(session, Cmd.ANC_READ, "new")
        assertEquals("new", replacement.await())
    }

    @Test fun pro4AncReportsSelectCorrectModeAndLevelAndRejectMalformedPackets() {
        val profile = DeviceProfile.forName("HUAWEI FreeBuds Pro 4")
        // Synthetic incoming reports are level then mode; outgoing writes are tested separately.
        val expected = listOf(3 to "Dynamic", 1 to "Cozy", 0 to "General", 2 to "Ultra")
        for ((level, name) in expected) {
            val report = parseAncReport(roundTrip(Cmd.ANC_READ, 1 to byteArrayOf(level.toByte(), 1)))!!
            assertEquals(1, report.mode)
            assertEquals(name, profile.cancelLevels.single { it.value == report.level }.label)
        }
        assertNull(parseAncReport(roundTrip(Cmd.ANC_READ, 1 to byteArrayOf(1))))
        assertNull(parseAncReport(roundTrip(Cmd.ANC_WRITE, 1 to byteArrayOf(3, 1))))
    }

    @Test fun pro4GestureReportsKeepLeftRightInCallAndAdvertisedOptionsSeparate() {
        for (command in listOf(Cmd.DOUBLE_TAP_READ, Cmd.TRIPLE_TAP_READ)) {
            val report = parseTapReport(roundTrip(command, 1 to 2, 2 to 3, 3 to byteArrayOf(2, 3, -1), 4 to 5))!!
            assertEquals(Gesture(2, 3, 5), report.gesture)
            assertEquals(listOf(2, 3, -1), report.options)
        }
        assertNull(parseTapReport(roundTrip(Cmd.TRIPLE_TAP_READ, 1 to byteArrayOf(2, 3))))
        assertNull(parseTapReport(roundTrip(Cmd.SWIPE_READ, 1 to 2)))
    }

    @Test fun actualBatteryCacheFieldsRoundTripAndSelectedTileNeverShowsOtherPair() {
        val a = "12:34:56:78:9A:BC"
        val b = "12:34:56:78:9A:BD"
        val store = mutableMapOf<String, Number>("battLeft" to 99, "battAt" to 1L)
        fun load(address: String) =
            decodeBatteryReading(address, { store[it]?.toInt() ?: -1 }, { store[it]?.toLong() ?: 0L })
        val original = Battery(left = 50, right = 0, case = 60)
        store.putAll(encodeBatteryReading(a, original, 2L)!!)
        assertEquals(original to 2L, load(a.lowercase()))
        assertEquals(BatteryTileDisplay("L 50% · R 0% · Case 60%", 2L), batteryTileDisplay(a, load = ::load))
        assertEquals(BatteryTileDisplay("Tap to check", null), batteryTileDisplay(b, load = ::load))
        store.putAll(encodeBatteryReading(b, Battery(global = 34), 3L)!!)
        assertEquals(BatteryTileDisplay("34%", 3L), batteryTileDisplay(b, load = ::load))
        assertEquals(BatteryTileDisplay("L 50% · R 0% · Case 60%", 2L), batteryTileDisplay(a, load = ::load))
        assertNull(encodeBatteryReading(a, Battery(), 4L))
    }

    @Test fun oldAndroidCannotAdvertiseVerifiedToneAndPlaybackStopsOnRouteLossOrBack() {
        assertFalse(supportsVerifiedAudioRoute(26))
        assertFalse(supportsVerifiedAudioRoute(27))
        assertTrue(supportsVerifiedAudioRoute(28))
        assertEquals(ToneStep.PRIME_SILENTLY, toneStep(true, false, true))
        assertEquals(ToneStep.PLAY, toneStep(true, true, false))
        assertEquals(ToneStep.STOP, toneStep(true, false, false))
        assertEquals(ToneStep.STOP, toneStep(false, true, false))
    }

    private fun roundTrip(command: Int, vararg fields: Pair<Int, Any>) =
        HuaweiPacket.parse(HuaweiPacket.write(command, *fields).toBytes())!!
}
