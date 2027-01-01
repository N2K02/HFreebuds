package com.hfreebuds.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** HFreebuds is tile-based: New goes on Updates, not unrelated Earbud settings. */
class UpdateBadgeContractTest {
    private fun source(path: String) = listOf(File(path), File("../$path"))
        .firstOrNull { it.isFile }?.readText() ?: error("Missing $path")

    @Test fun publishedUpdaterPinIsCheckedOnEveryAndroidClasspath() {
        val build = source("app/build.gradle.kts")
        assertTrue(build.contains("dev.n2k02:updater:0.1.0-exp-118da9bb39a9"))
        assertTrue(build.contains("""check(shared == mapOf("theme" to "0.1.0-exp-bbf520932885", "updater" to "0.1.0-exp-118da9bb39a9"))"""))
        assertTrue(build.contains("""listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")"""))
        assertTrue(build.contains("configurations.getByName(name).incoming.resolutionResult.allComponents"))
        assertTrue(build.contains("dependsOn(verifyComposeMaterial3RuntimeAbi)"))
        assertTrue(build.contains("dependsOn(verifySharedUpdaterVersion)"))
    }

    @Test fun noSilentInstallUntilAllBluetoothSessionsHaveAProvenReservation() {
        val updater = source("app/src/main/java/com/hfreebuds/app/LiveUpdater.kt")
        assertFalse(updater.contains(".configureAutoInstall("))
        assertTrue(updater.contains("UpdateInstallGuard"))
    }

    @Test fun homeUpdateTileIsBadgedAndNoBottomMenuIsIntroduced() {
        val home = source("app/src/main/java/com/hfreebuds/app/HFreebudsScreen.kt")
        assertTrue(home.contains("target == Page.UPDATES"))
        assertFalse(home.contains("target == Page.UPDATES || target == Page.SETTINGS"))
        assertTrue(home.contains("Tile(\"About & updates\""))
        assertTrue(home.contains("updateStatus = updateStatus"))
        assertFalse(home.contains("NavigationBar {"))
        val tiles = source("app/src/main/java/com/hfreebuds/app/UiKit.kt")
        assertTrue(tiles.contains("N2K02UpdateBadge(it)"))
    }
}
