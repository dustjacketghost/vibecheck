package app.vibecheck.session

enum class VoiceCommand { KEEP, SKIP, PAUSE, PLAY, UNDO, ADD_TIME, ADD_LONG_TIME }

/** Something that can be said, and how else the speech engine writes it down. */
class VoicePhrase(val command: VoiceCommand, val words: String, misheard: String = "") {
    /** All the ways to write it, each without its spaces. */
    internal val spellings: Set<String> =
        (misheard.split(',').map { it.filter(Char::isLetter) } + words.filter(Char::isLetter)).filter { it.isNotEmpty() }.toSet()
}

/**
 * Finds commands in what the speech engine wrote down.
 *
 * A command only counts when it's all that was said, so "skip" does something and "let's skip
 * lunch" doesn't. The engine is unsure of short words by themselves and often writes "gip" for
 * "skip" or "and do" for "undo", so those count too, unless people really say them on their own.
 *
 * The spellings come from what the engine made of 25 computer voices, and were then tried on 39
 * others. A few more come from debug logs, which show what it makes of a real voice.
 *
 * "Peep" is left out on purpose: it's what the engine writes for the phone's own vibration.
 */
object VoiceWords {
    private val phrases = listOf(
        VoicePhrase(VoiceCommand.KEEP, "next", "ext, vexed, fixed, nexed, necks, nex, nets, ex, vex"),
        VoicePhrase(VoiceCommand.KEEP, "love it", "labit, loved it, lovet, lover, levin, labe, labeth"),
        VoicePhrase(VoiceCommand.KEEP, "keep", "keeps, kept, heap, heaps, keap, yeap, eap, keith, he bit, heapit"),
        VoicePhrase(VoiceCommand.SKIP, "skip", "skips, skipped, skib, skiff, skit, skirt, a skip, a skiff, escap, gip, gib, ghip, give, gibbet, gipbet, gibbeth, tippet, tipid, gippet"),
        VoicePhrase(VoiceCommand.SKIP, "remove", "removed, removing, he move, he moved, i move, i moved, it moved, the move"),
        VoicePhrase(VoiceCommand.PAUSE, "hold on", "old on, all on, hold in, holding on"),
        VoicePhrase(VoiceCommand.PAUSE, "pause", "paused, paws, pas, oz, hawse, hawes, haws, puss, bos"),
        VoicePhrase(VoiceCommand.PLAY, "continue", "continued, antinue, intinue"),
        VoicePhrase(VoiceCommand.PLAY, "resume", "reseum, presume"),
        VoicePhrase(VoiceCommand.PLAY, "play", "plays, plate, lay, blay, blake, blade, lake"),
        VoicePhrase(VoiceCommand.UNDO, "go back", "go bag, oh back, who back, so back, row back, oback, obac, rebec"),
        VoicePhrase(VoiceCommand.UNDO, "undo", "and do, and dieu, undieu, undue, undou, undu, ondo"),
        VoicePhrase(VoiceCommand.ADD_TIME, "more time", "war time, wor time, or time, four time"),
        VoicePhrase(VoiceCommand.ADD_TIME, "a bit more", "bit more"),
        VoicePhrase(VoiceCommand.ADD_TIME, "a little longer", "little longer"),
        VoicePhrase(VoiceCommand.ADD_LONG_TIME, "much more"),
        VoicePhrase(VoiceCommand.ADD_LONG_TIME, "even more"),
        VoicePhrase(VoiceCommand.ADD_LONG_TIME, "extra time", "extry time"),
    )

    /** What can be said for each command, clearest first, for the list in Settings. */
    val sayable: Map<VoiceCommand, List<String>> = phrases.groupBy({ it.command }, { it.words })

    /** Words that may come before a command. */
    private val openers = setOf("hey", "okay", "ok", "so", "um", "uh", "oh", "please")

    /** Words that may follow a command without changing it, as in "skip this one, please". */
    private val extras = setOf("it", "this", "that", "one", "the", "song", "track", "music", "please", "now")

    /** The command that was said, or null if it wasn't one. */
    fun hear(text: String): VoicePhrase? {
        val words = words(text)
        // As it is first, because "love it" and "oh back" need words that are left out below.
        return find(words) ?: find(words.dropWhile { it in openers }.dropLastWhile { it in extras })
    }

    /**
     * True for a word or two that could be a misheard command. Only these are noted in the debug
     * log, so that spellings can be added without writing down what else is said in the room.
     */
    fun soundsClose(text: String): Boolean {
        val words = words(text)
        val said = words.joinToString("")
        return words.size <= 3 && said.length >= 3 && phrases.any { phrase -> phrase.spellings.any { distance(said, it) <= 2 } }
    }

    private fun find(words: List<String>): VoicePhrase? {
        if (words.isEmpty() || words.size > MAX_WORDS) return null
        val said = words.joinToString("")
        return phrases.firstOrNull { said in it.spellings }
            // Long ones are hard to mix up, so one wrong letter is fine.
            ?: phrases.firstOrNull { phrase ->
                val right = phrase.words.filter(Char::isLetter)
                right.length >= LONG && distance(said, right) <= 1
            }
    }

    private fun words(text: String): List<String> =
        text.lowercase().replace("'", "").replace("’", "").split(notLetters).filter { it.isNotEmpty() }

    /** How many letters have to be added, left out or swapped to get from [a] to [b]. */
    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1)
            next[0] = i + 1
            for (j in b.indices) {
                next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            }
            row = next
        }
        return row[b.length]
    }

    private val notLetters = Regex("[^a-z]+")
    private const val MAX_WORDS = 3
    private const val LONG = 8
}
