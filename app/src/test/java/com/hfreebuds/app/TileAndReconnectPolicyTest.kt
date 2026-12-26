package com.hfreebuds.app

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TileAndReconnectPolicyTest {
    private fun source(name: String) = listOf(File("src/main/java/com/hfreebuds/app/$name"),
        File("app/src/main/java/com/hfreebuds/app/$name")).first { it.isFile }.readText()

    private fun run(vararg results: Link): Pair<List<Long>, Link?> = runBlocking {
        val waits = mutableListOf<Long>()
        val answers = results.iterator()
        val last = reconnectWithRetries(listOf(1L, 2L, 3L), { waits += it }, {}, { answers.next() })
        waits to last
    }

    @Test fun failedReconnectIsRetriedAndStopsOnceConnected() {
        assertEquals(listOf(1L) to Link.CONNECTED, run(Link.CONNECTED))
        assertEquals(listOf(1L, 2L) to Link.CONNECTED, run(Link.FAILED, Link.CONNECTED))
        assertEquals(listOf(1L, 2L, 3L) to Link.FAILED, run(Link.FAILED, Link.FAILED, Link.FAILED))
    }

    @Test fun disconnectOrQuitEndsTheRetries() {
        assertEquals(listOf(1L) to Link.DISCONNECTED, run(Link.DISCONNECTED))
    }

    @Test fun bluetoothLinkBroadcastReachesTheReceiver() {
        val activity = source("MainActivity.kt")
        assertTrue(activity.contains("registerReceiver(aclReceiver, filter, RECEIVER_EXPORTED)"))
        assertFalse(activity.contains("RECEIVER_NOT_EXPORTED"))
    }

    @Test fun tileReleasesOnlyItsOwnLink() {
        val mine = Any()
        val other = Any()
        assertTrue(mayReleaseTileLink(false, mine, mine, false))
        assertFalse("The app is using it", mayReleaseTileLink(true, mine, mine, false))
        assertFalse("Another session replaced it", mayReleaseTileLink(false, mine, other, false))
        assertFalse("Already gone", mayReleaseTileLink(false, mine, null, false))
    }

    @Test fun tileReleasesAnAttemptThatOutlivedItsTimeout() {
        assertTrue(mayReleaseTileLink(false, null, null, true))
        assertTrue(mayReleaseTileLink(false, null, Any(), false))
        assertFalse(mayReleaseTileLink(true, null, null, true))
    }

    @Test fun releaseHappensBeforeAndroidFreezesTheApp() {
        assertTrue(TILE_RELEASE_MS < 10_000L)
        for (tile in listOf("BatteryTileService.kt", "NoiseTileService.kt")) {
            val text = source(tile)
            assertTrue(tile, text.contains("Earbuds.holdForTile()"))
            assertTrue(tile, text.contains("Earbuds.releaseAfterTile(address)"))
        }
    }

    @Test fun tileSaysWhatIsMissingInsteadOfIgnoringTheTap() {
        assertEquals("Allow Nearby devices", tileBlocker(false, "a"))
        assertEquals("Allow Nearby devices", tileBlocker(false, null))
        assertEquals("Choose earbuds first", tileBlocker(true, null))
        assertNull(tileBlocker(true, "a"))
    }

    @Test fun gestureTabHighlightFollowsTheContentShown() {
        val page = source("Pages.kt").substringAfter("fun GesturesPage(").substringBefore("PageScaffold(\"Earbud settings\"")
        assertTrue(page.contains("tabs.getOrNull(shown)"))
        assertTrue(page.contains("val selected = shown == i"))
    }
}
