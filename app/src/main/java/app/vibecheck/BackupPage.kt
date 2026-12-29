package app.vibecheck

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vibecheck.data.BackupContents
import app.vibecheck.data.BackupFile
import app.vibecheck.data.BackupUnreadable
import app.vibecheck.data.DebugLog
import app.vibecheck.data.HeardSongs
import app.vibecheck.data.ListenStats
import app.vibecheck.data.Prefs
import app.vibecheck.data.SongHistory
import app.vibecheck.session.Session
import app.vibecheck.session.TidyQueue
import app.vibecheck.update.Updater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate

/**
 * Backups in Settings: saving History, Stats, the songs still to hear and the settings to a file
 * kept wherever you choose, and putting such a file back. The Spotify sign-in is never in the
 * file, and neither saving nor restoring changes anything in Spotify.
 * [say] shows a message on whatever page is open. [onRestored] runs once a backup is in place.
 */
class BackupPage internal constructor(
    private val app: Application,
    private val scope: CoroutineScope,
    private val prefs: Prefs,
    private val heardSongs: HeardSongs,
    private val say: (String) -> Unit,
    private val onRestored: () -> Unit,
) {
    /** True while a backup is being saved, read or restored. */
    var busy by mutableStateOf(false)
        private set
    /** When the last backup was saved from this phone (0 if never), and how big the file was. */
    var lastSavedAt by mutableLongStateOf(prefs.lastBackupAt)
        private set
    var lastSavedBytes by mutableLongStateOf(prefs.lastBackupBytes)
        private set
    /** A backup that has been read and is waiting for a yes before it replaces anything. */
    var waiting by mutableStateOf<BackupContents?>(null)
        private set

    /** The name offered for a new backup file. It can be changed where the file is saved. */
    fun fileName() = "VibeCheck backup ${LocalDate.now()}.vcbackup"

    /** Writes a backup to [file], the place picked in Android's file picker. */
    fun save(file: Uri) = work("Couldn't save the backup") {
        try {
            val contents = gather()
            val bytes = withContext(Dispatchers.IO) {
                val out = app.contentResolver.openOutputStream(file, "wt") ?: throw IOException("the file couldn't be opened")
                val counted = CountedStream(out)
                BackupFile.write(contents, counted)
                counted.bytes
            }
            val now = System.currentTimeMillis()
            prefs.lastBackupAt = now
            prefs.lastBackupBytes = bytes
            lastSavedAt = now
            lastSavedBytes = bytes
            DebugLog.i("Backup saved: ${contents.history.size} History songs, ${contents.listens.size} listens, $bytes bytes")
            say("Backup saved: %,d songs in History and %,d in Stats.".format(contents.history.size, contents.listens.size))
        } catch (e: Exception) {
            // The picker made the file before anything was written. Half a backup is worse than none.
            if (e !is CancellationException) withContext(Dispatchers.IO) {
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, file) }
            }
            throw e
        }
    }

    /** Reads [file], the backup picked in Android's file picker. Nothing changes until [restore]. */
    fun open(file: Uri) = work("Couldn't read that file") {
        waiting = withContext(Dispatchers.IO) {
            val input = app.contentResolver.openInputStream(file) ?: throw IOException("the file couldn't be opened")
            input.use { BackupFile.read(it) }
        }
    }

    fun cancelRestore() {
        waiting = null
    }

    /** Puts the backup that's [waiting] in place of what's on this phone. */
    fun restore() {
        val backup = waiting ?: return
        waiting = null
        // A session writes to History and Stats as it goes, and its last clean-up may still be finishing.
        if (Session.ui.value.running || TidyQueue.busy) return say("Stop listening first, then restore the backup.")
        work("The restore stopped part-way. Restore the backup again to finish it") {
            val cleanUpWas = backup.settings.switches["clean_up"] == true
            val unlikeWas = backup.settings.switches["unlike_skipped"] == true
            // Album art is loaded from these addresses, so only Spotify-style web addresses go in.
            val history = backup.history.map { item -> item.copy(imageUrl = item.imageUrl?.takeIf { it.startsWith("https://") }) }
            withContext(Dispatchers.IO) {
                SongHistory.replaceAll(history)
                ListenStats.replaceAll(backup.listens, backup.genres)
            }
            heardSongs.replaceAll(backup.heard)
            prefs.restoreSettings(backup.settings)
            DebugLog.i("Backup restored: ${history.size} History songs, ${backup.listens.size} listens, saved by version ${backup.appVersion}")
            onRestored()
            val staysOff = listOfNotNull(
                "Clean-up".takeIf { cleanUpWas && !prefs.cleanUp },
                "Unliking skipped songs".takeIf { unlikeWas && !prefs.unlikeSkipped },
            )
            say(
                "Restored %,d songs in History and %,d in Stats.".format(history.size, backup.listens.size) +
                    staysOff.joinToString("") { " $it stays off until you turn it on in Settings." }
            )
        }
    }

    private suspend fun gather(): BackupContents {
        val history = withContext(Dispatchers.IO) { SongHistory.all() }
        val (listens, genres) = withContext(Dispatchers.IO) { ListenStats.everything() }
        return BackupContents(
            savedAt = System.currentTimeMillis(),
            appVersion = Updater.versionName,
            history = history,
            listens = listens,
            genres = genres,
            heard = heardSongs.all(),
            settings = prefs.settingsForBackup(),
        )
    }

    /** Runs [block] with [busy] set. A failure is logged and shown, starting with [problem]. */
    private fun work(problem: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupUnreadable) {
                say(e.message ?: BackupFile.NOT_A_BACKUP)
            } catch (e: Exception) {
                DebugLog.e(problem, e)
                say("$problem: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busy = false
            }
        }
    }

    /** Counts the bytes that pass through, for the "Last saved" line. */
    private class CountedStream(out: OutputStream) : FilterOutputStream(out) {
        var bytes = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            bytes++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            bytes += len
        }
    }
}
