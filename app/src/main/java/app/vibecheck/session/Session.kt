package app.vibecheck.session

import app.vibecheck.spotify.Playlist
import app.vibecheck.spotify.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What the screen and the notification show during a listening session. */
data class SessionUi(
    val running: Boolean = false,
    val playlist: Playlist? = null,
    val listenSeconds: Int = 20,
    val status: String = "",
    val track: Track? = null,
    val secondsLeft: Int? = null,
    val paused: Boolean = false,
    val kept: Boolean = false,
    val liked: Boolean = false,
    val addedTo: List<String> = emptyList(),
    val heard: Int = 0,
    val keptCount: Int = 0,
    /** Shown once on the home screen after a session ends. */
    val finishedMessage: String? = null,
)

sealed interface Command {
    data object Keep : Command
    data object Like : Command
    data object SkipNow : Command
    data object Stop : Command
    data class AddTo(val playlist: Playlist) : Command
}

/** Shared between the screen, the notification buttons and the background service. */
object Session {
    private val state = MutableStateFlow(SessionUi())
    val ui: StateFlow<SessionUi> = state

    @Volatile
    internal var runner: SkipRunner? = null

    fun update(change: (SessionUi) -> SessionUi) = state.update(change)

    fun send(command: Command) {
        runner?.send(command)
    }
}
