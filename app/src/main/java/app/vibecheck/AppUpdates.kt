package app.vibecheck

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vibecheck.data.DebugLog
import app.vibecheck.data.Prefs
import app.vibecheck.update.UpdateInfo
import app.vibecheck.update.Updater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What Settings shows after checking for updates by hand. */
enum class UpdateCheck { NONE, UP_TO_DATE, FAILED }

private const val UPDATE_CHECK_EVERY_MS = 60 * 60 * 1000L

/** Finding a newer VibeCheck on GitHub and installing it, for the bar on Home and the row in Settings. */
class AppUpdates internal constructor(
    private val scope: CoroutineScope,
    private val prefs: Prefs,
) {
    // An update found earlier shows again at once. It's dropped once this build has caught up with it.
    var update by mutableStateOf(prefs.savedUpdate?.let { UpdateInfo.fromSavedText(it) })
        private set
    /** Download progress from 0 to 1 while an update downloads, otherwise null. */
    var updateProgress by mutableStateOf<Float?>(null)
        private set
    /** Why the last download didn't finish, shown where the Update button is. */
    var updateProblem by mutableStateOf<String?>(null)
        private set
    var checkingForUpdate by mutableStateOf(false)
        private set
    /** The answer to the last tap on Check for updates in Settings. */
    var updateCheck by mutableStateOf(UpdateCheck.NONE)
        private set
    var updateCheckProblem by mutableStateOf("")
        private set

    fun clearUpdateCheck() {
        updateCheck = UpdateCheck.NONE
    }

    /**
     * Looks for an update when the app opens, at most once an hour. The answer is remembered, so
     * an update found earlier keeps showing in between. [force] (the Check for updates button)
     * always checks.
     */
    fun checkForUpdate(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val sinceLast = now - prefs.lastUpdateCheck
        // A clock set back would otherwise put the next check far off.
        val checkedLately = sinceLast in 0 until UPDATE_CHECK_EVERY_MS
        if (checkingForUpdate || updateProgress != null || (!force && checkedLately)) return
        scope.launch {
            checkingForUpdate = true
            try {
                val found = Updater.check()
                update = found
                prefs.savedUpdate = found?.toSavedText()
                updateProblem = null
                prefs.lastUpdateCheck = now
                updateCheck = if (force && update == null) UpdateCheck.UP_TO_DATE else UpdateCheck.NONE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.i("Checking for updates failed: ${e.javaClass.simpleName}")
                if (force) {
                    updateCheckProblem = updateProblemText(e)
                    updateCheck = UpdateCheck.FAILED
                }
            } finally {
                checkingForUpdate = false
            }
        }
    }

    fun installUpdate(context: Context) {
        val info = update ?: return
        if (updateProgress != null) return
        scope.launch {
            updateProgress = 0f
            updateProblem = null
            try {
                val apk = Updater.download(context, info) { updateProgress = it }
                Updater.install(context, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.i("The update to build ${info.build} failed: ${e.javaClass.simpleName}")
                updateProblem = updateProblemText(e)
            } finally {
                updateProgress = null
            }
        }
    }

    /** The updater's own messages are written to be read; anything else is almost always the connection. */
    private fun updateProblemText(e: Exception): String =
        (e as? IllegalStateException)?.message ?: "Check your connection."
}
