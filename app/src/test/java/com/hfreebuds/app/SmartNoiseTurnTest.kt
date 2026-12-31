package com.hfreebuds.app

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartNoiseTurnTest {
    private val buds = "AA:BB:CC:DD:EE:FF"
    private var time = 1_000_000L
    private val turn = SmartNoiseTurn { time }

    @Test fun setsTheUsualModeOncePerConnection() {
        assertFalse("Nothing connected yet", turn.claim(buds))
        turn.expect(buds)
        assertTrue(turn.isOpen(buds))
        assertTrue(turn.claim(buds))
        assertTrue(turn.stillClaimed(buds))
        assertFalse("Only once", turn.claim(buds))
        turn.end()
        assertFalse(turn.isOpen(buds))
        turn.expect(buds)
        assertTrue("The next connection counts again", turn.claim(buds))
    }

    @Test fun aPickWhileTheSettingsAreReadStays() {
        turn.expect(buds)
        turn.reported(buds, 0)
        turn.personChose(buds)
        assertFalse(turn.claim(buds))
    }

    @Test fun aPickAtTheMomentOfSendingIsNoticed() {
        turn.expect(buds)
        assertTrue(turn.claim(buds))
        turn.personChose(buds)
        assertFalse(turn.stillClaimed(buds))
    }

    @Test fun aTileTapThatStartsTheConnectionAlsoWins() {
        // The tap comes first, then Android says that the earbuds have connected.
        turn.personChose(buds)
        time += 4_000
        turn.expect(buds)
        assertFalse(turn.claim(buds))
        // Much later, a new connection is a new situation.
        time += SmartNoiseTurn.CHOICE_HOLDS_MS
        turn.expect(buds)
        assertTrue(turn.claim(buds))
    }

    @Test fun aChangeOnTheEarbudsEndsTheTurn() {
        turn.expect(buds)
        turn.reported(buds, 0)
        turn.reported(buds, 0)
        assertTrue("Reading the same mode twice changes nothing", turn.isOpen(buds))
        turn.reported(buds, 2)
        assertFalse(turn.claim(buds))
    }

    @Test fun aChangeIsSeenWhenTheModeWasKnownBefore() {
        turn.expect(buds, currentMode = 1)
        turn.reported(buds, 0)
        assertFalse(turn.claim(buds))
    }

    @Test fun theAutomaticModeItselfIsNoPick() {
        turn.expect(buds, currentMode = 0)
        assertTrue(turn.claim(buds))
        turn.reported(buds, 1)
        assertTrue(turn.stillClaimed(buds))
        turn.end()
        turn.expect(buds)
        assertTrue(turn.claim(buds))
    }

    @Test fun anUnusedTurnRunsOut() {
        turn.expect(buds)
        time += SmartNoiseTurn.VALID_MS + 1
        assertFalse("A refresh minutes later must not change the mode", turn.claim(buds))
    }

    @Test fun otherEarbudsAreNotAffected() {
        val other = "11:22:33:44:55:66"
        turn.personChose(other)
        turn.expect(buds)
        turn.personChose(other)
        turn.reported(other, 1)
        assertFalse(turn.claim(other))
        assertTrue("Addresses match in any case", turn.claim(buds.lowercase()))
    }

    @Test fun theReceiverWaitsUntilTheModeIsSentAndNoLonger() = runBlocking {
        turn.expect(buds)
        turn.claim(buds)
        assertNull("Closing now would lose the mode", withTimeoutOrNull(50) { turn.awaitEnd() })
        turn.end()
        withTimeout(1_000) { turn.awaitEnd() }
    }

    @Test fun theReceiverNeverClosesALinkInUse() {
        assertTrue(mayCloseAfterSmartNoise(openedHere = true, screenOpen = false, tileHolds = false))
        assertFalse(mayCloseAfterSmartNoise(openedHere = false, screenOpen = false, tileHolds = false))
        assertFalse(mayCloseAfterSmartNoise(openedHere = true, screenOpen = true, tileHolds = false))
        assertFalse("The tile's pick would be lost", mayCloseAfterSmartNoise(openedHere = true, screenOpen = false, tileHolds = true))
    }

    /** The order that the fault was in: a pick queued before the automatic mode is written. */
    @Test fun aQueuedPickIsNotOverwritten() = runBlocking {
        val link = Any()
        val written = mutableListOf<Int>()
        suspend fun automatic(mode: Int) = sendToSession(link, { link.takeIf { turn.claim(buds) } }) { written += mode; true }
        suspend fun pick(mode: Int) { turn.personChose(buds); sendToSession(link, { link }) { written += mode; true } }
        turn.expect(buds)
        pick(2)
        assertFalse(automatic(1))
        assertEquals(listOf(2), written)
    }

    @Test fun everyWayToPickIsConnected() {
        fun source(name: String) = listOf(File("src/main/java/com/hfreebuds/app/$name"),
            File("app/src/main/java/com/hfreebuds/app/$name")).first { it.isFile }.readText()
        val earbuds = source("Earbuds.kt")
        val setAnc = earbuds.substringAfter("fun setAnc(").substringBefore("private fun ancPacket(")
        assertTrue(setAnc.contains("personChose") && setAnc.indexOf("personChose") < setAnc.indexOf("sessionTarget("))
        assertTrue(earbuds.contains("smartNoise.reported(it, report.mode)"))
        val tile = source("NoiseTileService.kt")
        assertTrue(tile.indexOf("Earbuds.holdSmartNoise(address)") in 1 until tile.indexOf("Earbuds.connect(address)"))
        val apply = earbuds.substringAfter("private suspend fun applySmartNoise(").substringBefore("fun refreshBattery(")
        assertTrue("Decided under the writer lock", apply.indexOf("writeLock.withLock") < apply.indexOf("smartNoise.claim(address)"))
        assertTrue(source("SmartNoise.kt").contains("Earbuds.releaseAfterSmartNoise("))
    }
    @Test fun revokingOptInWhileWriteQueuedCancelsAutomaticButNotManual() = runBlocking {
        val link=Any()
        val written=mutableListOf<Int>()
        var enabled=true
        turn.expect(buds)
        assertTrue(turn.isOpen(buds))
        enabled=false
        assertFalse(sendToSession(link,{link.takeIf { turn.claim(buds) { enabled } }}){written+=1;true})
        assertFalse(turn.isOpen(buds))
        enabled=true // re-enabling does not resurrect a canceled connection turn
        assertFalse(turn.claim(buds){enabled})
        turn.personChose(buds)
        assertTrue(sendToSession(link,{link}){written+=2;true})
        assertEquals(listOf(2),written)
        withTimeout(1000){turn.awaitEnd()}
    }

}
