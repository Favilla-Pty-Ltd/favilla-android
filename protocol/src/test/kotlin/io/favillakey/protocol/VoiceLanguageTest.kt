package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceLanguageTest {
    private fun plan(phone: String, installed: List<String>, fetchable: List<String> = emptyList()) = VoiceLanguage.plan(phone, installed, fetchable)

    @Test fun thePhonesOwnLanguageFirst() {
        assertEquals(VoiceLanguage.Plan.Listen("en-AU"), plan("en-AU", listOf("en-US", "en-AU")))
        assertEquals(VoiceLanguage.Plan.Listen("en_AU"), plan("en-AU", listOf("en_AU")))
    }
    @Test fun thenEnUsAsOnIphone() {
        assertEquals(VoiceLanguage.Plan.Listen("en-US"), plan("en-AU", listOf("de-DE", "en-US")))
        assertEquals(VoiceLanguage.Plan.Listen("en-US"), plan("fr-FR", listOf("en-US"), listOf("fr-FR")))
    }
    @Test fun thenTheSameLanguageOfAnotherRegion() {
        assertEquals(VoiceLanguage.Plan.Listen("en-GB"), plan("en-AU", listOf("en-GB"), listOf("en-AU")))
    }
    @Test fun elseOfferToFetch() {
        assertEquals(VoiceLanguage.Plan.Fetch("en-AU"), plan("en-AU", emptyList(), listOf("en-US", "en-AU")))
        assertEquals(VoiceLanguage.Plan.Fetch("en-US"), plan("xx-XX", emptyList(), listOf("en-US")))
        assertEquals(VoiceLanguage.Plan.None, plan("en-AU", emptyList(), listOf("de-DE")))
    }
    @Test fun twelveAndThirteenInPlainWords() {
        assertEquals("The phone's speech recogniser doesn't have this language on the device.", VoiceLanguage.words(12))
        assertEquals("The voice model for this language isn't on the phone yet. If it is downloading, try again when it has finished.", VoiceLanguage.words(13))
        assertNull(VoiceLanguage.words(99))
    }
}
