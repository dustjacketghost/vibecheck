package app.vibecheck.session

import app.vibecheck.spotify.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the car's forward and back buttons do, and when back takes a skip back instead of keeping. */
class CarButtonsTest {
    private var clock = 100_000L
    private val presses = CarPresses { clock }
    private val song = Track("a", "spotify:track:a", "Song", "Artist", 200_000)
    private val playing = SessionUi(running = true, track = song, secondsLeft = 12)

    /** What the screen shows once the last song was kept or skipped at [time]. */
    private fun after(time: Long, kept: Boolean = false) =
        playing.copy(undoLabel = "Undo", recent = listOf(RecentChoice(time, song, kept)))

    private fun forward(ui: SessionUi, setting: CarButtons = CarButtons.FORWARD_SKIPS) = presses.commandFor(true, setting, ui)
    private fun back(ui: SessionUi, setting: CarButtons = CarButtons.FORWARD_SKIPS) = presses.commandFor(false, setting, ui)

    @Test fun forwardSkipsAndBackKeeps() {
        assertEquals(Command.SkipNow, forward(playing))
        clock += 60_000
        assertEquals(Command.Keep, back(playing))
    }

    @Test fun swapped() {
        assertEquals(Command.Keep, forward(playing, CarButtons.FORWARD_KEEPS))
        assertEquals(Command.SkipNow, back(playing, CarButtons.FORWARD_KEEPS))
        // Skipping with back must not make the next press of back an undo.
        clock += 1_000
        assertEquals(Command.SkipNow, back(after(clock - 900), CarButtons.FORWARD_KEEPS))
    }

    @Test fun offDoesNothing() {
        assertNull(forward(playing, CarButtons.OFF))
        assertNull(back(playing, CarButtons.OFF))
    }

    @Test fun backSoonAfterForwardUndoesTheSkip() {
        forward(playing)
        val ui = after(clock + 20)
        clock += 4_000
        assertEquals(Command.Undo, back(ui))
        // The next press is about the song that came back.
        assertEquals(Command.Keep, back(playing))
    }

    @Test fun undoWorksWhileTheNextSongIsStillStarting() {
        forward(playing)
        clock += 500
        assertEquals(Command.Undo, back(after(clock - 400).copy(starting = true)))
    }

    @Test fun backKeepsAgainAfterFiveSeconds() {
        forward(playing)
        val ui = after(clock + 20)
        clock += 5_001
        assertEquals(Command.Keep, back(ui))
    }

    @Test fun aSongThatRanOutOfTimeIsNotUndone() {
        val ui = after(clock)
        clock += 1_000
        assertEquals(Command.Keep, back(ui))
    }

    @Test fun aSecondPressOfForwardBetweenSongsDoesNothing() {
        forward(playing)
        val between = after(clock + 20).copy(starting = true)
        clock += 300
        assertNull(forward(between))
        assertEquals(Command.Undo, back(between))
    }

    @Test fun nothingHappensWithoutASession() {
        assertNull(forward(SessionUi()))
        assertNull(back(SessionUi(running = true)))
    }

    @Test fun forwardSkipsUntilSomethingElseIsChosen() {
        assertEquals(CarButtons.FORWARD_SKIPS, CarButtons.fromName(null))
        assertEquals(CarButtons.OFF, CarButtons.fromName("OFF"))
    }
}
