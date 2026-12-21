package app.vibecheck.session

import app.vibecheck.data.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Playlist clean-up that runs in the background, so the next song doesn't have to wait for it.
 *
 * Jobs run one at a time, in the order they were added. That keeps an Undo behind the clean-up it
 * takes back. The queue belongs to the app rather than to a session, so stopping a session
 * doesn't cut a job off halfway.
 */
internal object TidyQueue {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var last: Job? = null

    val busy: Boolean get() = last?.isActive == true

    /** Call from the main thread. */
    fun add(work: suspend () -> Unit) {
        val before = last
        last = scope.launch {
            before?.join()
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("Background clean-up failed", e)
            }
        }
    }

    /** Waits until every job so far is done, but no longer than [timeoutMs]. */
    suspend fun waitUntilDone(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { last?.join() }
    }
}
