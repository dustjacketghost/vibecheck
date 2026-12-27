package app.vibecheck.session

/** What the car's own forward and back buttons do, such as the ones on the steering wheel. */
enum class CarButtons(val label: String, val explanation: String) {
    FORWARD_SKIPS("Forward skips, back keeps", "Back within 5 seconds of forward undoes that skip."),
    FORWARD_KEEPS("Forward keeps, back skips", "The other way around."),
    OFF("Off", "VibeCheck ignores them."),
    ;

    companion object {
        /** The setting saved as [name]. Until one is chosen, forward skips, as it does in other music apps. */
        fun fromName(name: String?): CarButtons = entries.firstOrNull { it.name == name } ?: FORWARD_SKIPS
    }
}

/** Turns presses of the car's forward and back buttons into keeps, skips and undos. */
internal class CarPresses(private val now: () -> Long = System::currentTimeMillis) {
    private var skippedAt = 0L

    /** What a press means while [ui] is on the screen, or null if it means nothing now. */
    fun commandFor(forward: Boolean, setting: CarButtons, ui: SessionUi): Command? {
        if (!ui.running || setting == CarButtons.OFF) return null
        val swapped = setting == CarButtons.FORWARD_KEEPS
        if (!forward && !swapped && canUndoSkip(ui)) {
            skippedAt = 0L
            return Command.Undo
        }
        // While Spotify changes songs, a press can't be about the new song, which nobody has heard yet.
        if (ui.track == null || ui.starting) return null
        if (forward == swapped) return if (ui.kept) null else Command.Keep
        if (!swapped) skippedAt = now()
        return Command.SkipNow
    }

    /**
     * True shortly after the forward button skipped a song, if that's still the last thing that
     * happened. Songs skipped when their time ran out don't count, because then nearly every song
     * would start with a few seconds in which back can't keep it.
     */
    private fun canUndoSkip(ui: SessionUi): Boolean {
        if (skippedAt == 0L || now() - skippedAt > UNDO_MS) return false
        val last = ui.recent.firstOrNull() ?: return false
        return ui.undoLabel != null && !last.kept && last.time >= skippedAt
    }

    private companion object {
        const val UNDO_MS = 5_000L
    }
}
