package com.hfreebuds.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test

class VoiceLanguagePolicyTest {
    @Test fun selectsAdvertisedEnglishLocale() {
        assertEquals("en-GB", chooseEnglishVoiceLanguage(listOf("zh-CN", "en-GB")))
        assertEquals("en-US", chooseEnglishVoiceLanguage(listOf("en-AU", "en-US")))
        assertEquals("en-AU", chooseEnglishVoiceLanguage(listOf("zh", " en-AU ")))
        assertEquals("EN", chooseEnglishVoiceLanguage(listOf("EN")))
    }

    @Test fun ignoresUnsupportedAndNonLanguagePrefixes() {
        assertNull(chooseEnglishVoiceLanguage(emptyList()))
        assertNull(chooseEnglishVoiceLanguage(listOf("zh-CN", "fr-FR")))
        assertNull(chooseEnglishVoiceLanguage(listOf("English", "enoch", "en-")))
    }

    @Test fun selectedLocaleIsEncodedInLanguageCommand() {
        val selected = chooseEnglishVoiceLanguage(listOf("zh-CN", "en-GB"))!!
        val command = HuaweiPacket.write(Cmd.LANGUAGE_WRITE, 1 to selected, 2 to 1)
        assertEquals("en-GB", command.params[1]!!.toString(Charsets.UTF_8))
        assertEquals(1, command.byte(2))
    }

    @Test fun doesNotSendOrSaveWhenConnectionChangesWhileQueued() = runBlocking {
        val target = Any()
        var current = target
        var sent = false
        var saved = false
        val sendQueued = suspend {
            sendAndSaveVoiceLanguage(
                stillCurrent = { current === target },
                send = { sent = true; true },
                save = { saved = true },
            )
        }
        current = Any()
        assertFalse(sendQueued())
        assertFalse(sent)
        assertFalse(saved)
    }

    @Test fun failedSendKeepsPreviousChoice() = runBlocking {
        var saved = "fr-FR"
        assertFalse(sendAndSaveVoiceLanguage({ true }, { false }) { saved = "en-GB" })
        assertEquals("fr-FR", saved)
    }

    @Test fun successfulSendIsRecordedAfterTheWrite() = runBlocking {
        val events = mutableListOf<String>()
        assertTrue(sendAndSaveVoiceLanguage({ true }, { events += "send"; true }) { events += "save" })
        assertEquals(listOf("send", "save"), events)
    }

    @Test fun queuedAutomaticEnglishCanBeSuppressedByManualChoice() = runBlocking {
        var saved: String? = null
        var sent = false
        val automatic = suspend {
            sendAndSaveVoiceLanguage({ saved == null }, { sent = true; true }) {}
        }
        saved = "fr-FR"
        assertFalse(automatic())
        assertFalse(sent)
        assertEquals("fr-FR", saved)
    }
}
