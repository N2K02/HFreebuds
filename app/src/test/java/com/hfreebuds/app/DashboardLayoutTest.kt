package com.hfreebuds.app

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DashboardLayoutTest {
    private fun source(name: String): String {
        val path = "com/hfreebuds/app/$name"
        return listOf(File("src/main/java", path), File("app/src/main/java", path))
            .first { it.isFile }.readText()
    }

    @Test fun actualDashboardPreservesProductionStateAndNavigation() {
        val main = source("HFreebudsScreen.kt")
        assertTrue(source("Theme.kt").contains("N2K02Theme { N2K02DashboardTheme(content = content) }"))
        assertTrue(main.contains("N2K02DashboardPanel("))
        assertTrue(main.contains("tiles.chunked(1) else tiles.chunked(2)"))
        assertTrue(main.contains("battery?.left, battery?.leftCharging == true"))
        assertTrue(main.contains("battery?.right, battery?.rightCharging == true"))
        assertTrue(main.contains("battery?.case, battery?.caseCharging == true"))
        assertTrue(main.contains("Earbuds.refreshAll() }, modifier = Modifier.size(48.dp)"))
        assertFalse(main.substringAfter("private fun Hero").substringBefore("private fun ConnectedCard").contains("Choose earbuds"))
    }

    @Test fun batteryLabelsDistinguishUnknownChargingAndLow() {
        assertEquals("—", dashboardBatteryText(null, false))
        assertEquals("— · Charging", dashboardBatteryText(null, true))
        assertEquals("20% · Low", dashboardBatteryText(20, false))
        assertEquals("20% · Charging", dashboardBatteryText(20, true))
        assertEquals("21%", dashboardBatteryText(21, false))
        assertEquals("100%", dashboardBatteryText(100, false))
    }

    @Test fun compactWidthsAndLargeFontsStackWithoutTruncation() {
        assertTrue(useSingleDashboardColumn(359f, 1f))
        assertFalse(useSingleDashboardColumn(360f, 1f))
        assertFalse(useSingleDashboardColumn(600f, 1.29f))
        assertTrue(useSingleDashboardColumn(600f, 1.3f))
        assertTrue(useSingleDashboardColumn(600f, 2f))
    }
    @Test fun accessibilityGainMatchesExistingIntegerBounds() {
        assertEquals(-6, accessibleEqGain(-100f))
        assertEquals(6, accessibleEqGain(100f))
        assertEquals(3, accessibleEqGain(2.6f))
        assertEquals(-3, accessibleEqGain(-2.6f))
        assertNull(accessibleEqGain(Float.NaN))
        assertNull(accessibleEqGain(Float.POSITIVE_INFINITY))
    }
    @Test fun platformNightWindowUsesNeutralFallbackAndTileNavigationRemains() {
        val night = listOf(File("app/src/main/res/values-night/themes.xml"), File("src/main/res/values-night/themes.xml")).first { it.isFile }.readText()
        val day = listOf(File("app/src/main/res/values/themes.xml"), File("src/main/res/values/themes.xml")).first { it.isFile }.readText()
        assertTrue(night.contains("android:windowBackground\">@color/n2k02_window_background"))
        assertTrue(day.contains("android:Theme.Material.Light.NoActionBar"))
        assertTrue(day.contains("@color/n2k02_window_background"))
        assertTrue(night.contains("@color/n2k02_control_accent"))
        assertTrue(day.contains("@color/n2k02_control_accent"))
    }
}
