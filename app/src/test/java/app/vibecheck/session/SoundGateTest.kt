package app.vibecheck.session

import app.vibecheck.session.SoundGate.Change
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The recognizer should run while someone talks, and only then. */
class SoundGateTest {
    private val random = Random(1)
    private val gate = SoundGate(50)

    /** Plays noise this loud for [ms], and lists what the gate did with the time it happened. */
    private fun sound(level: Int, ms: Int): List<Pair<Change, Int>> =
        (0 until ms step 50).mapNotNull { at ->
            val frame = ShortArray(800) { random.nextInt(-level, level + 1).toShort() }
            gate.next(frame).takeIf { it != Change.NONE }?.let { it to at }
        }

    @Test fun aQuietRoomNeverOpensIt() = assertEquals(emptyList(), sound(60, 60_000))

    @Test fun aCommandOpensItAtOnceAndQuietClosesIt() {
        sound(60, 3_000)
        val (opened, at) = sound(2_000, 1_200).single()
        assertEquals(Change.OPENED, opened)
        assertTrue(at <= 150, "opened after $at ms")
        val (closed, after) = sound(60, 2_000).single()
        assertEquals(Change.CLOSED, closed)
        assertTrue(after in 600..800, "closed after $after ms")
    }

    @Test fun aShortPauseAfterTheNameKeepsItOpen() {
        sound(60, 3_000)
        sound(2_000, 600)
        assertEquals(emptyList(), sound(60, 500) + sound(2_000, 400))
        assertTrue(gate.open)
    }

    @Test fun oneClickIsNotTalking() {
        sound(60, 3_000)
        assertEquals(emptyList(), sound(8_000, 50) + sound(60, 1_000))
    }

    @Test fun aNoiseThatStaysBecomesTheRoom() {
        sound(60, 3_000)
        sound(700, 40_000)
        assertEquals(emptyList(), sound(700, 30_000))
    }

    @Test fun talkThatNeverStopsIsCutOff() {
        sound(60, 3_000)
        val changes = sound(6_000, 8_000)
        assertEquals(listOf(Change.OPENED, Change.CLOSED), changes.map { it.first })
    }
}
