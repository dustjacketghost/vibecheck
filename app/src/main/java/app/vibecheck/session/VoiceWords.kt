package app.vibecheck.session

/** What can be asked for by voice, after saying "VibeCheck". */
enum class VoiceCommand(val word: String) { KEEP("keep"), SKIP("next"), PAUSE("pause"), PLAY("play"), UNDO("undo") }

/** What the speech engine's answer means to VibeCheck. */
sealed interface Heard {
    data class Asked(val command: VoiceCommand) : Heard
    /** Just "VibeCheck". The command may come after a breath. */
    data object NameOnly : Heard
    /** Not meant for VibeCheck. */
    data object Nothing : Heard
}

/**
 * Finds "VibeCheck, keep" and the like in what the speech engine wrote down.
 *
 * The engine has never met the name. It writes "I'd check next", "object keep" or "up check play",
 * so this goes by how close the letters are. To keep ordinary talk from counting, the name has to
 * come first, the command right after it, and nothing after that.
 *
 * The spellings come from what the engine made of 24 computer voices, and were then tried on 80
 * others. The debug log shows what it makes of a real voice, for adding more.
 */
object VoiceWords {
    private val names: List<String> = buildList {
        for (vibe in listOf("vibe", "ive", "id", "im", "i", "ibe", "up", "live", "bib")) {
            for (check in listOf("check", "checked", "chat", "jack", "shack")) add(vibe + check)
        }
        addAll(listOf("object", "abject", "iobject"))
    }

    /** How the engine writes each command, with a second word joined on, as in "and do" for undo. */
    private val spellings: Map<String, VoiceCommand> = buildMap {
        fun spelled(command: VoiceCommand, words: String) = words.split(' ').forEach { put(it, command) }
        spelled(VoiceCommand.KEEP, "keep keeps kept keeper heap kep kip keith key keip kei he")
        spelled(VoiceCommand.SKIP, "next nuts necks nex niks kniks nets skip skips skipped skit skid skib scap")
        spelled(VoiceCommand.PAUSE, "pause paused paws pours pass pas")
        spelled(VoiceCommand.PLAY, "play plays plate place resume continue unpause")
        spelled(VoiceCommand.UNDO, "undo undue undieu undu ondo ondu anddo andue onyou andyou undone")
    }

    /** The commands as they should be. Hearing one of these exactly leaves more room for a misheard name. */
    private val exact = mapOf(
        "keep" to VoiceCommand.KEEP, "next" to VoiceCommand.SKIP, "skip" to VoiceCommand.SKIP,
        "pause" to VoiceCommand.PAUSE, "play" to VoiceCommand.PLAY, "undo" to VoiceCommand.UNDO,
    )

    /** Name and command run together into one word, as in "I cheque" for "VibeCheck, keep". */
    private val runTogether = listOf(
        Regex("(ah|a|i|id|im|ive|ib|my|by|vibe|ibe)?(che(que|ki|ky|cky|ckey|eke|kip)|jac?ki(p)?|chacky|shakhip|jakip)") to VoiceCommand.KEEP,
        Regex("(i|a)?[aoi]?bje(cue|kip|cky)") to VoiceCommand.KEEP,
        Regex("(i|a)?[aoi]?bjectly") to VoiceCommand.PLAY,
    )

    /** Words that may come before the name. */
    private val openers = setOf("hey", "okay", "ok", "so", "um", "uh", "oh")

    /** Words that may follow a command without changing it, as in "keep this one, please". */
    private val extras = setOf("it", "this", "that", "one", "the", "song", "track", "music", "please", "now")

    /** With [nameJustSaid], a command by itself counts too, because "VibeCheck" came a moment before. */
    fun hear(text: String, nameJustSaid: Boolean = false): Heard {
        val words = words(text).dropWhile { it in openers }
        if (words.isEmpty()) return Heard.Nothing
        val meant = words.dropLastWhile { it in extras }
        val command = afterName(meant.ifEmpty { words.take(1) })
            ?: if (nameJustSaid) command(meant.joinToString("")) else null
        return when {
            command != null -> Heard.Asked(command)
            words.joinToString("") in names -> Heard.NameOnly
            else -> Heard.Nothing
        }
    }

    /**
     * True for a few words that could be a misheard "VibeCheck". Only these are noted in the debug
     * log, so that spellings can be added without writing down what else is said in the room.
     */
    fun soundsClose(text: String): Boolean {
        val words = words(text)
        return words.size in 1..5 && words.take(3).any { it.startsWith("che") || it.startsWith("cha") || it.startsWith("ja") || "bje" in it }
    }

    private fun afterName(words: List<String>): VoiceCommand? {
        val together = words.joinToString("")
        runTogether.firstOrNull { (spelling, _) -> spelling.matches(together) }?.let { return it.second }
        if (words.size !in 2..MAX_WORDS) return null
        for (length in 1..2) {
            val name = words.dropLast(length).joinToString("")
            val last = words.takeLast(length).joinToString("")
            val command = command(last) ?: continue
            val room = if (length == 1 && last in exact) 2 else 1
            if (name.length >= 5 && names.any { distance(name, it) <= room }) return command
        }
        return null
    }

    private fun command(word: String): VoiceCommand? {
        spellings[word]?.let { return it }
        if (word.length < 4) return null
        return exact.filterKeys { it[0] == word[0] && distance(word, it) <= 1 }.values.distinct().singleOrNull()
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
    private const val MAX_WORDS = 6
}
