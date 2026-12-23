package app.vibecheck.session

import kotlin.math.sqrt

/**
 * Tells talking from a quiet room. Recognizing speech is what uses the battery, so it only runs
 * from the moment this hears something until it's quiet again. It learns how loud the room is, so
 * a fan or traffic doesn't count as talking for long.
 */
class SoundGate(private val frameMs: Int) {
    enum class Change { NONE, OPENED, CLOSED }

    var open = false
        private set
    private var room = START_LEVEL
    private var openMs = 0
    private var quietMs = 0
    /** Which of the last few frames were loud, newest in the lowest bit. */
    private var loudFrames = 0
    /** After talk that goes on and on, wait for a gap before listening again. */
    private var waitForGap = false

    fun next(samples: ShortArray, count: Int = samples.size): Change {
        val level = loudness(samples, count)
        val loud = level > maxOf(room * TIMES_ROOM, MIN_LEVEL)
        // Follows a quieter room quickly and a louder one slowly, so speech doesn't become "the room".
        room += (level - room) * if (level < room) 0.3 else frameMs / 12_000.0
        loudFrames = ((loudFrames shl 1) or (if (loud) 1 else 0)) and WINDOW
        quietMs = if (loud) 0 else quietMs + frameMs

        if (open) {
            openMs += frameMs
            val tooLong = openMs >= MAX_OPEN_MS
            if (quietMs < CLOSE_AFTER_MS && !tooLong) return Change.NONE
            open = false
            waitForGap = tooLong
            loudFrames = 0
            return Change.CLOSED
        }
        if (waitForGap) {
            if (quietMs < GAP_MS) return Change.NONE
            waitForGap = false
        }
        if (Integer.bitCount(loudFrames) < FRAMES_TO_OPEN) return Change.NONE
        open = true
        openMs = 0
        return Change.OPENED
    }

    private fun loudness(samples: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) sum += samples[i].toDouble() * samples[i]
        return sqrt(sum / count)
    }

    private companion object {
        const val START_LEVEL = 150.0
        /** Anything quieter than this is never talking, however quiet the room is. */
        const val MIN_LEVEL = 90.0
        const val TIMES_ROOM = 2.5
        /** Three loud frames out of the last five, so a single click or knock isn't enough. */
        const val WINDOW = 0b11111
        const val FRAMES_TO_OPEN = 3
        const val CLOSE_AFTER_MS = 700
        const val MAX_OPEN_MS = 6_000
        const val GAP_MS = 400
    }
}
