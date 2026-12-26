package com.hfreebuds.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartNoiseTest {
    private fun file(path: String) = listOf(File(path), File("app/$path")).first { it.isFile }.readText()

    private fun days(vararg modes: Int) = modes.foldIndexed(NoiseHabit()) { day, habit, mode -> habit.learn(day, mode) }

    @Test fun needsThreeAgreeingDays() {
        assertNull(NoiseHabit().expected())
        assertNull(days(1).expected())
        assertNull(days(1, 1).expected())
        assertEquals(1, days(1, 1, 1).expected())
        assertEquals(0, days(0, 0, 0).expected())
    }

    @Test fun mixedDaysStayUndecidedAndNewHabitsReplaceOldOnes() {
        assertNull(days(1, 2, 1, 2, 1, 2).expected())
        val changed = days(1, 1, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2)
        assertEquals(2, changed.expected())
    }

    @Test fun cyclingThroughModesInOneDayCountsOnlyTheLastPick() {
        val cycled = days(2, 2).learn(2, 0).learn(2, 1).learn(2, 2)
        assertEquals(days(2, 2, 2), cycled)
        assertEquals(2, cycled.expected())
        assertNull(NoiseHabit().learn(0, 1).learn(0, 1).learn(0, 1).expected())
    }

    @Test fun habitSurvivesStorageAndBrokenTextStartsOver() {
        val habit = days(1, 0, 1)
        assertEquals(habit, NoiseHabit.decode(habit.encode()))
        for (bad in listOf(null, "", "x", "1,2", "1,a,0,0,0,0,0", "1,NaN,0,0,0,0,0", "1,-1,0,0,0,0,0"))
            assertEquals(NoiseHabit(), NoiseHabit.decode(bad))
        assertEquals(habit, habit.learn(9, 7))
    }

    @Test fun weekendsAndPartsOfTheDayAreSeparate() {
        assertEquals(NoiseHabit.slot(false, 8), NoiseHabit.slot(false, 11))
        assertNotEquals(NoiseHabit.slot(false, 8), NoiseHabit.slot(false, 12))
        assertNotEquals(NoiseHabit.slot(false, 8), NoiseHabit.slot(true, 8))
        assertEquals(12, (0..23).flatMap { listOf(NoiseHabit.slot(false, it), NoiseHabit.slot(true, it)) }.toSet().size)
    }

    @Test fun changesOnlyWhatIsKnownDifferentAndSupported() {
        assertEquals(1, smartNoiseChange(1, 0, false))
        assertNull(smartNoiseChange(1, 1, true))
        assertNull("Unknown current mode", smartNoiseChange(1, null, true))
        assertNull(smartNoiseChange(null, 0, true))
        assertNull("No awareness on this model", smartNoiseChange(2, 0, false))
        assertEquals(2, smartNoiseChange(2, 0, true))
    }

    @Test fun actsOnlyAfterOptInAndNeverLearnsFromItself() {
        val smart = file("src/main/java/com/hfreebuds/app/SmartNoise.kt")
        assertTrue(smart.contains("getBoolean(ENABLED, false)"))
        assertTrue(smart.indexOf("!SmartNoise.enabled(app)") < smart.indexOf("Earbuds.connect(address)"))
        assertTrue(smart.contains("pending.finish()"))
        val earbuds = file("src/main/java/com/hfreebuds/app/Earbuds.kt")
        val apply = earbuds.substringAfter("private suspend fun applySmartNoise(").substringBefore("fun refreshBattery(")
        assertFalse(apply.contains("setAnc("))
        assertFalse(apply.contains("SmartNoise.learn("))
        assertTrue(file("src/main/AndroidManifest.xml").contains("android.bluetooth.device.action.ACL_CONNECTED"))
    }
}
