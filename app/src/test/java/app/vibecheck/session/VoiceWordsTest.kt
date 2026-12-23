package app.vibecheck.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Commands have to work the way the speech engine really writes them, and talk has to do nothing. */
class VoiceWordsTest {
    private fun assertAsks(command: VoiceCommand, vararg texts: String) =
        texts.forEach { assertEquals(command, VoiceWords.hear(it)?.command, it) }

    private fun assertNothing(vararg texts: String) = texts.forEach { assertNull(VoiceWords.hear(it), it) }

    @Test fun commandsWrittenAsTheyShouldBe() {
        assertAsks(VoiceCommand.KEEP, "NEXT", "LOVE IT", "KEEP", "Okay, keep this one please.")
        assertAsks(VoiceCommand.SKIP, "SKIP", "SKIP IT", "REMOVE", "REMOVE THIS SONG")
        assertAsks(VoiceCommand.PAUSE, "PAUSE", "HOLD ON", "PAUSE THE MUSIC")
        assertAsks(VoiceCommand.PLAY, "PLAY", "CONTINUE", "RESUME")
        assertAsks(VoiceCommand.UNDO, "UNDO", "GO BACK", "UNDO THAT")
        assertAsks(VoiceCommand.ADD_TIME, "MORE TIME", "A BIT MORE", "A LITTLE LONGER", "A little longer, please.")
        assertAsks(VoiceCommand.ADD_LONG_TIME, "MUCH MORE", "EVEN MORE", "EXTRA TIME")
    }

    // All of these came out of the engine for a computer voice saying the command.
    @Test fun commandsAsTheEngineWritesThem() {
        assertAsks(VoiceCommand.KEEP, "EXT", "VEXED", "HEAP", "HEAP IT", "LABIT")
        assertAsks(VoiceCommand.SKIP, "GIP", "GIB", "GIBBET", "GIP IT", "HE MOVED")
        assertAsks(VoiceCommand.PAUSE, "OZ", "HAWSE", "OLD ON")
        assertAsks(VoiceCommand.PLAY, "LAY", "CONTINUED", "PRESUME")
        assertAsks(VoiceCommand.UNDO, "AND DO", "AND DO THAT", "UNDIEU", "O'BACK", "WHO BACK")
        assertAsks(VoiceCommand.ADD_TIME, "WAR TIME", "BIT MORE", "LITTLE LONGER")
        assertAsks(VoiceCommand.ADD_LONG_TIME, "EXTRY TIME", "EVE MORE")
    }

    // These came from a real voice, in a debug log of 2026-12-23.
    @Test fun commandsAsTheEngineHeardThemOnThePhone() {
        assertAsks(VoiceCommand.KEEP, "LABE", "LABETH")
        assertAsks(VoiceCommand.SKIP, "SKIFF", "A SKIFF", "SKIRT", "ESCAP")
        assertAsks(VoiceCommand.UNDO, "UNDUE")
    }

    // The same log: what the engine made of the buzz when 5 seconds are left.
    @Test fun theBuzzBeforeASkipDoesNothing() = assertNothing(
        "PEE P", "PEEPY", "PEEPED", "HE PEEP", "PETE", "BEAD", "BED", "PED", "PITY", "MEET", "LEAVE", "LOVELY", "SIX", "MISS", "READ ME",
    )

    @Test fun theScreenCanShowWhatWasSaid() = assertEquals("next", VoiceWords.hear("EXT")?.words)

    @Test fun aCommandInsideOrdinaryTalkDoesNothing() = assertNothing(
        "", "LET'S SKIP LUNCH", "THE NEXT ONE IS FINE", "NEXT WEEK", "WE SHOULD KEEP GOING UNTIL FIVE", "KEEP GOING",
        "HOLD ON A SECOND", "LET'S GO BACK", "REMOVE THAT FILE", "PLAY IT AGAIN", "JUST SKIP IT FOR NOW", "I'M BACK", "I NEED MORE TIME", "ONE TIME", "MUCH BETTER",
    )

    @Test fun shortAnswersDoNothing() = assertNothing(
        "YES", "NO", "OKAY", "THANKS", "GOT IT", "GET IT", "AND YOU", "MOVE IT", "WAIT", "WAY", "PASS", "DO THAT", "IT", "PLEASE",
    )

    @Test fun onlyNearMissesAreNoted() {
        assertTrue(VoiceWords.soundsClose("SKIFFS"))
        assertFalse(VoiceWords.soundsClose("WHAT TIME IS LUNCH"))
        assertFalse(VoiceWords.soundsClose("TOMORROW MORNING"))
    }
}
