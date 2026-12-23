package app.vibecheck.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Commands have to work the way the speech engine really writes them, and talk has to do nothing. */
class VoiceWordsTest {
    private fun assertAsks(command: VoiceCommand, vararg texts: String) =
        texts.forEach { assertEquals(Heard.Asked(command), VoiceWords.hear(it), it) }

    private fun assertNothing(vararg texts: String) = texts.forEach { assertEquals(Heard.Nothing, VoiceWords.hear(it), it) }

    @Test fun commandsWrittenAsTheyShouldBe() {
        assertAsks(VoiceCommand.KEEP, "VIBE CHECK KEEP", "Okay, vibe check, keep this one please.")
        assertAsks(VoiceCommand.SKIP, "VIBE CHECK NEXT", "VIBE CHECK SKIP")
        assertAsks(VoiceCommand.PAUSE, "VIBE CHECK PAUSE")
        assertAsks(VoiceCommand.PLAY, "VIBE CHECK PLAY")
        assertAsks(VoiceCommand.UNDO, "VIBE CHECK UNDO")
    }

    // All of these came out of the engine for a computer voice saying the command.
    @Test fun commandsAsTheEngineWritesThem() {
        assertAsks(VoiceCommand.KEEP, "I'D CHECK KEEP", "OF CHECK KEEP", "I'BJECT KEEP", "I CHECK KEITH", "I CHEQUE", "OBJECUE")
        assertAsks(VoiceCommand.SKIP, "I'VE CHECKED NEXT", "I'M CHAT NEXT", "UG CHECK NEXT", "I'D CHECK SKIB", "LIBE CHECK SKIP")
        assertAsks(VoiceCommand.PAUSE, "ABJECT PAUSE", "I CHECK PASS")
        assertAsks(VoiceCommand.PLAY, "I'M CHECK PLAY", "OBJECTLY")
        assertAsks(VoiceCommand.UNDO, "I'D CHECK AND DO", "I'B CHECK UNDIEU")
    }

    @Test fun theCommandCanComeAfterABreath() {
        assertEquals(Heard.NameOnly, VoiceWords.hear("VIBE CHECK"))
        assertEquals(Heard.NameOnly, VoiceWords.hear("I'D CHECK"))
        assertEquals(Heard.Asked(VoiceCommand.KEEP), VoiceWords.hear("KEEP", nameJustSaid = true))
        assertEquals(Heard.Nothing, VoiceWords.hear("KEEP IT ON THE TABLE", nameJustSaid = true))
    }

    @Test fun withoutTheNameNothingHappens() = assertNothing(
        "", "KEEP", "SKIP IT", "NEXT", "PLEASE PAUSE", "LET'S SKIP THE MEETING", "WE SHOULD KEEP GOING UNTIL FIVE",
    )

    @Test fun ordinaryTalkDoesNothing() = assertNothing(
        "I'LL CHECK IT", "CAN YOU CHECK THIS", "I CHECK NEXT WEEK'S PLAN", "DID YOU CHECK THE KEYS ON THE DESK",
        "I'D CHECK WITH KEITH ABOUT THE BUDGET", "I OBJECT TO THAT PLAN", "UNCHECK THE BOX", "VIBE CHECK KEEPS CRASHING ON MY PHONE",
    )

    @Test fun onlyNearMissesAreNoted() {
        assertTrue(VoiceWords.soundsClose("I CHECK YOU"))
        assertFalse(VoiceWords.soundsClose("WHAT TIME IS LUNCH"))
        assertFalse(VoiceWords.soundsClose("I CHECKED THE NUMBERS AGAIN THIS MORNING AND THEY LOOK FINE"))
    }
}
