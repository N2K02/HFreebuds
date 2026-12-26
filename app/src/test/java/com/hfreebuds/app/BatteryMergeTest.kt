package com.hfreebuds.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryMergeTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun fullPacketReplacesEverything() {
        assertEquals(
            Battery(left = 80, right = 70, case = 60, global = 75, leftCharging = true, caseCharging = true),
            mergeBattery(null, bytes(75), bytes(80, 70, 60), bytes(1, 0, 1), true),
        )
    }

    @Test fun levelsWithoutChargingFlagsKeepTheChargingState() {
        val before = Battery(left = 50, right = 50, case = 50, leftCharging = true, caseCharging = true)
        val after = mergeBattery(before, null, bytes(51, 50, 49), null, true)
        assertEquals(before.copy(left = 51, case = 49), after)
    }

    @Test fun zeroMeansNotReportedAndShortPacketsAreIgnored() {
        val before = Battery(left = 50, right = 40, case = 30, global = 45)
        assertEquals(before.copy(left = null), mergeBattery(before, null, bytes(0, 40, 30), null, true))
        assertEquals(before, mergeBattery(before, null, bytes(9, 9), null, true))
        assertEquals("Single-battery models ignore side levels", before, mergeBattery(before, null, bytes(1, 2, 3), null, false))
        assertEquals(before, mergeBattery(before, bytes(1, 2), null, null, true))
    }

    @Test fun lowBatteryWarnsOnlyWhenNotCharging() {
        assertTrue(batteryIsLow(20, false))
        assertFalse(batteryIsLow(21, false))
        assertFalse(batteryIsLow(5, true))
        assertFalse(batteryIsLow(null, false))
    }
}
