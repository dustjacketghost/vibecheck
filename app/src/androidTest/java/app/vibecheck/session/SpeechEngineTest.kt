package app.vibecheck.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Plays recordings of a computer voice to the speech engine that's packed into the app, on a real
 * Android. It shows that the engine and its model load and work there. It can't say how well they
 * hear a person across a desk.
 */
@RunWith(AndroidJUnit4::class)
class SpeechEngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = SpeechEngine(instrumentation.targetContext)

    @After fun putAway() = engine.release()

    /** The recordings are 16-bit, 16,000 samples a second, after a 44-byte header. */
    private fun heard(recording: String): Heard {
        val bytes = instrumentation.context.assets.open("$recording.wav").use { it.readBytes() }.drop(44)
        val samples = FloatArray(bytes.size / 2) { i ->
            ((bytes[i * 2].toInt() and 0xff) or (bytes[i * 2 + 1].toInt() shl 8)) / 32_768f
        }
        return VoiceWords.hear(engine.write(samples))
    }

    @Test fun commandsAreHeard() {
        assertEquals(Heard.Asked(VoiceCommand.KEEP), heard("voice_keep"))
        assertEquals(Heard.Asked(VoiceCommand.SKIP), heard("voice_next"))
        assertEquals(Heard.Asked(VoiceCommand.UNDO), heard("voice_undo"))
    }

    @Test fun talkWithSkipInItIsNot() = assertEquals(Heard.Nothing, heard("voice_talk"))
}
